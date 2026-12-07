@file:OptIn(ExperimentalMaterial3Api::class)
package com.freshstock

import android.Manifest
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.room.withTransaction
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

val Green = Color(0xFF2E7D32)
val Red = Color(0xFFC62828)
val Amber = Color(0xFFF57C00)
fun t(a: String, e: String) = if (Locale.getDefault().language == "ar") a else e
fun today() = LocalDate.now().toEpochDay()
fun d2s(d: Long?) = d?.let { LocalDate.ofEpochDay(it).toString() } ?: "—"
fun hash(p: String) = MessageDigest.getInstance("SHA-256").digest("fs$p".toByteArray()).joinToString("") { "%02x".format(it) }
fun fmt(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

data class PRow(val p: Product, val bs: List<Batch>) {
    val live = bs.filter { it.qty > 0 }
    val qty = live.sumOf { it.qty }
    val exp = live.minOfOrNull { it.expiry }
    val value = live.sumOf { it.qty * it.price }
    fun st(td: Long) = when { exp == null -> 0; exp < td -> 2; exp - td <= 30 -> 1; else -> 0 }
}

class VM(app: Application) : AndroidViewModel(app) {
    private val db = DB.get(app)
    private val dao = db.dao()
    private fun <T> Flow<T>.keep(init: T) = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), init)
    val rows = combine(dao.products(), dao.batches()) { ps, bs -> ps.map { p -> PRow(p, bs.filter { it.productId == p.id }) } }.keep(emptyList())
    val notifs = dao.notifs().keep(emptyList())
    val moves = dao.moves().keep(emptyList())
    fun add(p: Product, b: Batch) = viewModelScope.launch {
        db.withTransaction {
            val id = dao.addP(p)
            val bid = dao.addB(b.copy(productId = id))
            dao.addM(Move(productId = id, batchId = bid, type = "IN", qty = b.qty, time = System.currentTimeMillis()))
        }
    }
    fun addBatch(pid: Long, b: Batch) = viewModelScope.launch {
        db.withTransaction {
            val bid = dao.addB(b.copy(productId = pid))
            dao.addM(Move(productId = pid, batchId = bid, type = "IN", qty = b.qty, time = System.currentTimeMillis()))
        }
    }
    fun out(pid: Long, type: String, qty: Int, note: String, done: (Boolean) -> Unit) = viewModelScope.launch {
        val ok = db.withTransaction {
            val bs = dao.fefo(pid)
            if (bs.sumOf { it.qty } < qty) false else {
                var left = qty
                for (b in bs) {
                    if (left == 0) break
                    val x = minOf(left, b.qty)
                    dao.upB(b.copy(qty = b.qty - x))
                    dao.addM(Move(productId = pid, batchId = b.id, type = type, qty = x, time = System.currentTimeMillis(), note = note))
                    left -= x
                }
                true
            }
        }
        done(ok)
    }
    fun delete(p: Product) = viewModelScope.launch { dao.delP(p) }
    fun read(id: Long) = viewModelScope.launch { dao.read(id) }
    fun readAll() = viewModelScope.launch { dao.readAll() }
    fun clearN() = viewModelScope.launch { dao.clearN() }
    fun delN(id: Long) = viewModelScope.launch { dao.delN(id) }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (getSharedPreferences("s", 0).getString("pin", null) != null)
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33)
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { App() }
    }
}

@Composable fun FSTheme(c: @Composable () -> Unit) {
    val scheme = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xFFFFB74D), secondary = Color(0xFF90CAF9))
    else lightColorScheme(primary = Color(0xFFF57C00), secondary = Color(0xFF1976D2))
    MaterialTheme(colorScheme = scheme, content = c)
}

@Composable fun App(vm: VM = viewModel()) {
    val sp = LocalContext.current.getSharedPreferences("s", 0)
    var pinHash by remember { mutableStateOf(sp.getString("pin", null)) }
    var unlocked by rememberSaveable { mutableStateOf(false) }
    val setPin: (String?) -> Unit = { p ->
        if (p == null) sp.edit().remove("pin").apply() else sp.edit().putString("pin", hash(p)).apply()
        pinHash = p?.let { hash(it) }
    }
    FSTheme {
        Surface(Modifier.fillMaxSize()) {
            val h = pinHash
            if (h != null && !unlocked) Lock(h) { unlocked = true } else Main(vm, h != null, setPin)
        }
    }
}

@Composable fun Lock(h: String, ok: () -> Unit) {
    var p by remember { mutableStateOf("") }
    var err by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text("FreshStock", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(p, { p = it.filter(Char::isDigit).take(6); err = false },
            label = { Text(t("رمز PIN", "PIN")) }, singleLine = true, isError = err,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            supportingText = { if (err) Text(t("رمز خاطئ", "Wrong PIN")) })
        Button({ if (hash(p) == h) ok() else err = true }, Modifier.padding(top = 16.dp)) { Text(t("فتح", "Unlock")) }
    }
}

@Composable fun Main(vm: VM, hasPin: Boolean, setPin: (String?) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var sel by rememberSaveable { mutableStateOf<Long?>(null) }
    val rows by vm.rows.collectAsState()
    val notifs by vm.notifs.collectAsState()
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val msg: (String) -> Unit = { s -> scope.launch { snack.showSnackbar(s) } }
    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            NavigationBar {
                listOf(Icons.Default.Home to t("الرئيسية", "Home"), Icons.Default.ShoppingCart to t("المنتجات", "Products"),
                    Icons.Default.Notifications to t("التنبيهات", "Alerts"), Icons.Default.Settings to t("الإعدادات", "Settings"))
                    .forEachIndexed { i, (ic, l) -> NavigationBarItem(tab == i, { tab = i }, { Icon(ic, l) }, label = { Text(l) }) }
            }
        },
        floatingActionButton = { if (tab < 2) FloatingActionButton({ adding = true }) { Icon(Icons.Default.Add, t("إضافة", "Add")) } }
    ) { pad ->
        Box(Modifier.padding(pad)) {
            when (tab) {
                0 -> Dash(rows) { sel = it }
                1 -> Prods(rows) { sel = it }
                2 -> Alerts(vm, notifs) { sel = it }
                else -> Settings(hasPin, setPin)
            }
        }
    }
    if (adding) ProductDialog(true, { adding = false }) { p, b -> vm.add(p!!, b); adding = false; msg(t("تمت الإضافة ✅", "Added ✅")) }
    rows.find { it.p.id == sel }?.let { Detail(vm, it, { sel = null }, msg) }
}

@Composable fun Empty() = Text(t("لا توجد بيانات", "Nothing here yet"), Modifier.padding(24.dp))

@Composable fun PCard(r: PRow, td: Long, onClick: () -> Unit) {
    val st = r.st(td)
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(r.p.name, fontWeight = FontWeight.Bold)
                Text("${t("الكمية", "Qty")}: ${r.qty}  •  ${d2s(r.exp)}", style = MaterialTheme.typography.bodySmall)
            }
            Text(listOf(t("صالح", "Valid"), t("قريب", "Near"), t("منتهي", "Expired"))[st],
                color = listOf(Green, Amber, Red)[st], fontWeight = FontWeight.Bold)
        }
    }
}

@Composable fun Dash(rows: List<PRow>, open: (Long) -> Unit) {
    val td = today()
    val stats = listOf(
        t("المنتجات", "Products") to "${rows.size}",
        t("صالحة", "Valid") to "${rows.count { it.qty > 0 && it.st(td) == 0 }}",
        t("قريبة الانتهاء", "Near expiry") to "${rows.count { it.qty > 0 && it.st(td) == 1 }}",
        t("منتهية", "Expired") to "${rows.count { it.qty > 0 && it.st(td) == 2 }}",
        t("مخزون منخفض", "Low stock") to "${rows.count { it.p.minStock > 0 && it.qty <= it.p.minStock }}",
        t("قيمة المخزون", "Stock value") to "%.2f".format(rows.sumOf { it.value })
    )
    LazyColumn(contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 88.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(stats.chunked(2)) { r ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                r.forEach { (l, v) ->
                    Card(Modifier.weight(1f)) {
                        Column(Modifier.padding(16.dp)) {
                            Text(v, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            Text(l)
                        }
                    }
                }
            }
        }
        item { Text(t("أحدث المنتجات", "Latest products"), style = MaterialTheme.typography.titleMedium) }
        items(rows.sortedByDescending { it.p.id }.take(10)) { PCard(it, td) { open(it.p.id) } }
        if (rows.isEmpty()) item { Empty() }
    }
}

@Composable fun Prods(rows: List<PRow>, open: (Long) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    var f by rememberSaveable { mutableIntStateOf(-1) }
    val td = today()
    val list = rows.filter { (f < 0 || it.st(td) == f) && (q.isBlank() || it.p.name.contains(q, true) || it.p.barcode.contains(q)) }
    Column {
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(12.dp), singleLine = true,
            placeholder = { Text(t("بحث بالاسم أو الباركود", "Search name or barcode")) },
            leadingIcon = { Icon(Icons.Default.Search, null) })
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(-1 to t("الكل", "All"), 0 to t("صالح", "Valid"), 1 to t("قريب", "Near"), 2 to t("منتهي", "Expired"))
                .forEach { (k, l) -> FilterChip(f == k, { f = k }, { Text(l) }) }
        }
        LazyColumn(contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 88.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.p.id }) { PCard(it, td) { open(it.p.id) } }
            if (list.isEmpty()) item { Empty() }
        }
    }
}

@Composable fun Alerts(vm: VM, ns: List<Notif>, open: (Long) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ vm.readAll() }) { Text(t("قراءة الكل", "Mark all read")) }
            TextButton({ vm.clearN() }) { Text(t("حذف الكل", "Delete all")) }
        }
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ns, key = { it.id }) { n ->
                Card(Modifier.fillMaxWidth().clickable { vm.read(n.id); open(n.productId) }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(n.text, fontWeight = if (n.seen) FontWeight.Normal else FontWeight.Bold)
                            Text(fmt(n.time), style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton({ vm.delN(n.id) }) { Icon(Icons.Default.Delete, t("حذف", "Delete")) }
                    }
                }
            }
            if (ns.isEmpty()) item { Empty() }
        }
    }
}

@Composable fun Detail(vm: VM, r: PRow, close: () -> Unit, msg: (String) -> Unit) {
    var mode by remember { mutableIntStateOf(0) }
    val mv by vm.moves.collectAsState()
    AlertDialog(onDismissRequest = close, title = { Text(r.p.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${t("الكمية الإجمالية", "Total qty")}: ${r.qty}")
                Text("${t("القيمة", "Value")}: ${"%.2f".format(r.value)}")
                Text(t("الدفعات (الأقرب انتهاءً أولاً)", "Batches (FEFO)"), fontWeight = FontWeight.Bold)
                r.live.sortedBy { it.expiry }.forEach { b -> Text("• ${b.batchNo.ifBlank { "#" + b.id }} — ${b.qty} — ${d2s(b.expiry)} — ${b.price}") }
                Text(t("آخر الحركات", "Recent moves"), fontWeight = FontWeight.Bold)
                mv.filter { it.productId == r.p.id }.take(5).forEach { Text("• ${it.type} ${it.qty} — ${fmt(it.time)}") }
                Row {
                    TextButton({ mode = 2 }) { Text(t("+ دفعة", "+ Batch")) }
                    TextButton({ mode = 3 }) { Text(t("حذف", "Delete"), color = Red) }
                }
            }
        },
        confirmButton = { TextButton({ mode = 1 }) { Text(t("صرف", "Stock out")) } },
        dismissButton = { TextButton(close) { Text(t("إغلاق", "Close")) } })
    when (mode) {
        1 -> OutDialog(r, { mode = 0 }) { ty, n, nt ->
            vm.out(r.p.id, ty, n, nt) { ok -> msg(if (ok) t("تم الصرف ✅", "Done ✅") else t("الكمية غير كافية", "Not enough stock")) }
            mode = 0
        }
        2 -> ProductDialog(false, { mode = 0 }) { _, b -> vm.addBatch(r.p.id, b); mode = 0; msg(t("تمت إضافة الدفعة ✅", "Batch added ✅")) }
        3 -> AlertDialog(onDismissRequest = { mode = 0 }, title = { Text(t("حذف المنتج؟", "Delete product?")) },
            text = { Text(t("سيتم حذف المنتج وكل دفعاته.", "The product and all its batches will be deleted.")) },
            confirmButton = { TextButton({ vm.delete(r.p); close(); msg(t("تم الحذف", "Deleted")) }) { Text(t("حذف", "Delete"), color = Red) } },
            dismissButton = { TextButton({ mode = 0 }) { Text(t("إلغاء", "Cancel")) } })
    }
}

@Composable fun OutDialog(r: PRow, dismiss: () -> Unit, go: (String, Int, String) -> Unit) {
    var type by remember { mutableStateOf("SALE") }
    var q by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val n = q.toIntOrNull()
    val bad = n == null || n <= 0 || n > r.qty
    AlertDialog(onDismissRequest = dismiss, title = { Text(t("صرف (الأقرب انتهاءً أولاً)", "Stock out (FEFO)")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("SALE" to t("بيع", "Sale"), "CONSUME" to t("استهلاك", "Use"), "DAMAGED" to t("تالف", "Damaged"))
                        .forEach { (k, l) -> FilterChip(type == k, { type = k }, { Text(l) }) }
                }
                OutlinedTextField(q, { q = it.filter(Char::isDigit) }, label = { Text("${t("الكمية", "Qty")} (≤ ${r.qty})") },
                    singleLine = true, isError = q.isNotEmpty() && bad,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(note, { note = it }, label = { Text(t("ملاحظات", "Notes")) })
            }
        },
        confirmButton = { TextButton({ go(type, n!!, note) }, enabled = !bad) { Text(t("تأكيد", "Confirm")) } },
        dismissButton = { TextButton(dismiss) { Text(t("إلغاء", "Cancel")) } })
}

@Composable fun TF(v: String, l: String, kt: KeyboardType = KeyboardType.Text, on: (String) -> Unit) =
    OutlinedTextField(v, on, Modifier.fillMaxWidth(), label = { Text(l) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = kt))

@Composable fun DateField(label: String, v: Long?, on: (Long) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton({ open = true }, Modifier.fillMaxWidth()) { Text("$label: ${d2s(v)}") }
    if (open) {
        val st = rememberDatePickerState(initialSelectedDateMillis = (v ?: today()) * 86400000L)
        DatePickerDialog(onDismissRequest = { open = false }, confirmButton = {
            TextButton({ st.selectedDateMillis?.let { on(Math.floorDiv(it, 86400000L)) }; open = false }) { Text("OK") }
        }) { DatePicker(st) }
    }
}

@Composable fun ProductDialog(full: Boolean, dismiss: () -> Unit, save: (Product?, Batch) -> Unit) {
    var name by remember { mutableStateOf("") }
    var bc by remember { mutableStateOf("") }
    var cat by remember { mutableStateOf("") }
    var min by remember { mutableStateOf("") }
    var sup by remember { mutableStateOf("") }
    var loc by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var bno by remember { mutableStateOf("") }
    var qty by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var pr by remember { mutableStateOf<Long?>(null) }
    var ex by remember { mutableStateOf<Long?>(null) }
    val qn = qty.toIntOrNull()
    val pn = price.replace(',', '.').toDoubleOrNull()
    val p0 = pr
    val e0 = ex
    val err = when {
        full && name.isBlank() -> t("أدخل اسم المنتج", "Enter product name")
        qn == null || qn <= 0 -> t("أدخل كمية صحيحة", "Enter a valid quantity")
        pn == null || pn < 0 -> t("أدخل سعراً صحيحاً", "Enter a valid price")
        e0 == null -> t("اختر تاريخ الانتهاء", "Pick expiry date")
        p0 != null && p0 > e0 -> t("تاريخ الانتهاء قبل الإنتاج", "Expiry is before production")
        else -> null
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (full) t("منتج جديد", "New product") else t("دفعة جديدة", "New batch")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (full) {
                    TF(name, t("اسم المنتج", "Name")) { name = it }
                    TF(bc, t("الباركود", "Barcode")) { bc = it }
                    TF(cat, t("التصنيف", "Category")) { cat = it }
                    TF(min, t("الحد الأدنى للمخزون", "Min stock"), KeyboardType.Number) { min = it.filter(Char::isDigit) }
                    TF(sup, t("المورد", "Supplier")) { sup = it }
                    TF(loc, t("مكان التخزين", "Location")) { loc = it }
                    TF(notes, t("ملاحظات", "Notes")) { notes = it }
                }
                TF(bno, t("رقم الدفعة", "Batch no.")) { bno = it }
                TF(qty, t("الكمية", "Quantity"), KeyboardType.Number) { qty = it.filter(Char::isDigit) }
                TF(price, t("سعر البيع", "Sale price"), KeyboardType.Decimal) { price = it }
                DateField(t("تاريخ الإنتاج", "Production"), pr) { pr = it }
                DateField(t("تاريخ الانتهاء", "Expiry"), ex) { ex = it }
                err?.let { Text(it, color = Red, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton({
                val b = Batch(batchNo = bno, qty = qn!!, price = pn!!, produced = pr, expiry = ex!!)
                save(if (full) Product(name = name.trim(), barcode = bc, category = cat, minStock = min.toIntOrNull() ?: 0,
                    supplier = sup, location = loc, notes = notes) else null, b)
            }, enabled = err == null) { Text(t("حفظ", "Save")) }
        },
        dismissButton = { TextButton(dismiss) { Text(t("إلغاء", "Cancel")) } })
}

@Composable fun Settings(hasPin: Boolean, setPin: (String?) -> Unit) {
    var dlg by remember { mutableStateOf(false) }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(t("الإعدادات", "Settings"), style = MaterialTheme.typography.headlineSmall)
        Text(t("التنبيهات تعمل تلقائياً في الخلفية: قبل 30 و15 و7 و3 أيام ويوم الانتهاء وبعده.",
            "Background alerts: 30, 15, 7, 3 days before expiry, on the day, and after."))
        Button({ dlg = true }) { Text(if (hasPin) t("تغيير PIN", "Change PIN") else t("تفعيل PIN", "Enable PIN")) }
        if (hasPin) OutlinedButton({ setPin(null) }) { Text(t("إلغاء PIN", "Remove PIN")) }
        Text("FreshStock v1.0")
    }
    if (dlg) {
        var p by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { dlg = false }, title = { Text(t("PIN من 4 إلى 6 أرقام", "PIN (4–6 digits)")) },
            text = {
                OutlinedTextField(p, { p = it.filter(Char::isDigit).take(6) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
            },
            confirmButton = { TextButton({ setPin(p); dlg = false }, enabled = p.length in 4..6) { Text(t("حفظ", "Save")) } },
            dismissButton = { TextButton({ dlg = false }) { Text(t("إلغاء", "Cancel")) } })
    }
}
