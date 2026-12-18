package com.openbooktrack

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import java.util.UUID
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        val store = Repo.get(this)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF6B4423), secondary = Color(0xFF2F5D62), background = Color(0xFFFAF5EC), surface = Color(0xFFFAF5EC))) {
                Surface(Modifier.fillMaxSize()) { App(store) }
            }
        }
    }
}

/** Key typed in the app wins; otherwise the one baked in at build time from local.properties. */
fun googleKey(prefs: android.content.SharedPreferences) = prefs.getString("gkey", "").orEmpty().ifBlank { BuildConfig.GOOGLE_BOOKS_API_KEY }

private val wood = Brush.verticalGradient(listOf(Color(0xFF8A5A32), Color(0xFF5C3A1E)))
private val backPanel = Color(0xFF3B2818)

@Composable
fun App(store: Store) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    val active = store.books.find { it.id == store.activeBookId }
    val detail = store.books.find { it.id == detailId }
    BackHandler(enabled = detail != null && active == null) { detailId = null }
    val ctx = LocalContext.current
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) TimerNotification.update(ctx, store) }
    LaunchedEffect(active != null) {
        if (active != null && android.os.Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    Scaffold(bottomBar = {
        if (detail == null && active == null) NavigationBar {
            NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Default.Home, null) }, label = { Text("Полка") })
            NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Default.Menu, null) }, label = { Text("Порядок") })
            NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Default.DateRange, null) }, label = { Text("Календарь") })
            NavigationBarItem(tab == 3, { tab = 3 }, { Icon(Icons.AutoMirrored.Filled.List, null) }, label = { Text("Статистика") })
            NavigationBarItem(tab == 4, { tab = 4 }, { Icon(Icons.Default.Star, null) }, label = { Text("Цели") })
        }
    }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                active != null -> TimerScreen(store, active)
                detail != null -> DetailScreen(store, detail, back = { detailId = null })
                tab == 0 -> ShelfScreen(store, open = { detailId = it })
                tab == 1 -> OrderScreen(store)
                tab == 2 -> CalendarScreen(store, open = { detailId = it })
                tab == 3 -> StatsScreen(store)
                else -> GoalsScreen(store)
            }
        }
    }
}

// ---------- Shelf ----------

private fun spineW(b: Book) = (b.pages / 12).coerceIn(28, 56).dp
private fun spineH(b: Book) = (130 + b.pages / 10).coerceIn(130, 190).dp

@Composable
fun ShelfScreen(store: Store, open: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    // View settings live in prefs: rememberSaveable is lost when switching tabs, because the screen leaves composition.
    val prefs = LocalContext.current.getSharedPreferences("app", 0)
    var spines by remember { mutableStateOf(prefs.getBoolean("spines", true)) }
    var adding by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var status by remember { mutableIntStateOf(prefs.getInt("status", 0)) } // 0 all, 1 reading, 2 planned, 3 finished
    var sort by remember { mutableIntStateOf(prefs.getInt("sort", 0)) }
    var sortMenu by remember { mutableStateOf(false) }
    val sortNames = listOf("Мой порядок", "Название", "Автор", "Дата прочтения")
    val q = query.trim()
    val digits = q.filter { it.isDigit() }
    val started = store.sessions.map { it.bookId }.toSet()
    fun statusOf(b: Book) = when {
        b.finishedDay != null -> 3
        b.currentPage > 0 || b.id in started || b.id == store.activeBookId -> 1
        else -> 2
    }
    val shown = store.books.filter {
        (status == 0 || statusOf(it) == status) && (q.isEmpty() || it.title.contains(q, true) || it.author.contains(q, true) ||
            (digits.length >= 3 && it.isbn.filter { c -> c.isDigit() }.contains(digits)))
    }.let { list ->
        when (sort) {
            1 -> list.sortedBy { it.title.lowercase() }
            2 -> list.sortedBy { it.author.lowercase() }
            3 -> list.sortedByDescending { it.finishedDay ?: Long.MIN_VALUE }
            else -> list
        }
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(12.dp, 8.dp), singleLine = true,
            placeholder = { Text("Название, автор или ISBN") },
        )
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button({ adding = true }) { Text("+ Книга") }
            FilledTonalButton({ picking = true }, enabled = store.books.any { it.finishedDay == null }) { Text("Читать") }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(spines, { spines = true; prefs.edit().putBoolean("spines", true).apply() }, { Text("Корешки") })
            FilterChip(!spines, { spines = false; prefs.edit().putBoolean("spines", false).apply() }, { Text("Обложки") })
            Spacer(Modifier.weight(1f))
            Box {
                TextButton({ sortMenu = true }) { Text(sortNames[sort] + " ▾") }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    sortNames.forEachIndexed { i, n -> DropdownMenuItem({ Text(n) }, { sort = i; sortMenu = false; prefs.edit().putInt("sort", i).apply() }) }
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Все", "Читаю", "В планах", "Прочитано").forEachIndexed { i, n -> FilterChip(status == i, { status = i; prefs.edit().putInt("status", i).apply() }, { Text(n) }) }
        }
        Spacer(Modifier.height(8.dp))
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().background(backPanel)) {
            val maxW = maxWidth - 32.dp
            val rows = remember(shown.toList(), spines, maxW) {
                val out = mutableListOf<MutableList<Book>>()
                var used = Dp.Infinity
                shown.forEach { b ->
                    val w = (if (spines) spineW(b) else COVER_W) + 3.dp
                    if (used + w > maxW) { out.add(mutableListOf()); used = 0.dp }
                    out.last().add(b); used += w
                }
                if (out.isEmpty()) out.add(mutableListOf())
                out
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(rows) { row ->
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 22.dp).heightIn(min = 60.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom,
                    ) {
                        row.forEach { b -> if (spines) Spine(b) { open(b.id) } else Cover(b) { open(b.id) } }
                    }
                    Box(Modifier.fillMaxWidth().height(14.dp).background(wood))
                }
                if (shown.isEmpty()) item {
                    Text(
                        if (store.books.isEmpty()) "Полка пуста — добавьте первую книгу" else "Ничего не найдено",
                        Modifier.padding(16.dp), color = Color(0xFFD9C6A8),
                    )
                }
            }
        }
    }

    if (adding) BookDialog(null, { adding = false }) { store.add(it); adding = false }
    if (picking) AlertDialog(
        onDismissRequest = { picking = false },
        confirmButton = {},
        dismissButton = { TextButton({ picking = false }) { Text("Отмена") } },
        title = { Text("Что читаем?") },
        text = {
            LazyColumn {
                items(store.books.filter { it.finishedDay == null }) { b ->
                    Text(b.title, Modifier.fillMaxWidth().clickable { picking = false; store.startTimer(b.id) }.padding(vertical = 12.dp))
                }
            }
        },
    )
}

private val COVER_W = 104.dp

@Composable
fun Spine(b: Book, onClick: () -> Unit) {
    val h = spineH(b)
    val img = rememberCover(b)
    val color = remember(img) { img?.let { Color(accentColor(it.asAndroidBitmap())) } ?: Color(b.color) }
    Box(
        Modifier.size(spineW(b), h).clip(RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)).background(color).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (b.finishedDay != null) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(6.dp).background(Color(0xFFE0B94A)))
        Text(
            b.title, Modifier.requiredWidth(h - 20.dp).rotate(90f), color = Color.White, fontSize = 12.sp,
            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun rememberCover(b: Book): ImageBitmap? {
    val dir = LocalContext.current.filesDir
    return produceState<ImageBitmap?>(null, b.coverUrl) { value = b.coverUrl?.let { loadCover(dir, it)?.asImageBitmap() } }.value
}

@Composable
fun Cover(b: Book, onClick: () -> Unit) {
    val img = rememberCover(b)
    if (img != null) Column(Modifier.size(COVER_W, 156.dp).clip(RoundedCornerShape(3.dp)).clickable(onClick = onClick)) {
        Image(img, b.title, Modifier.fillMaxWidth().weight(1f), contentScale = ContentScale.Crop)
        if (b.finishedDay != null) Box(Modifier.fillMaxWidth().height(4.dp).background(Color(0xFFE0B94A)))
        else LinearProgressIndicator({ b.currentPage / b.pages.toFloat() }, Modifier.fillMaxWidth(), color = Color(0xFFE0B94A), trackColor = Color(0xFF3B2818))
    } else Column(
        Modifier.size(COVER_W, 156.dp).clip(RoundedCornerShape(3.dp)).background(Color(b.color)).clickable(onClick = onClick).padding(8.dp),
    ) {
        Text(b.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Text(b.author, color = Color.White.copy(alpha = .8f), fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
        if (b.finishedDay != null) Text("Прочитана", color = Color(0xFFE0B94A), fontSize = 11.sp)
        else LinearProgressIndicator(
            { b.currentPage / b.pages.toFloat() }, Modifier.fillMaxWidth(), color = Color(0xFFE0B94A), trackColor = Color.White.copy(alpha = .25f),
        )
    }
}

// ---------- Add / edit dialog ----------

@Composable
fun BookDialog(book: Book?, onDismiss: () -> Unit, onSave: (Book) -> Unit) {
    var title by remember { mutableStateOf(book?.title ?: "") }
    var author by remember { mutableStateOf(book?.author ?: "") }
    var isbn by remember { mutableStateOf(book?.isbn ?: "") }
    var pages by remember { mutableStateOf(book?.pages?.toString() ?: "") }
    var cur by remember { mutableStateOf(book?.currentPage?.toString() ?: "0") }
    val p = pages.toIntOrNull() ?: 0
    var coverUrl by remember { mutableStateOf(book?.coverUrl) }
    var notes by remember { mutableStateOf(book?.notes ?: "") }
    val ctx = LocalContext.current
    val prefs = ctx.getSharedPreferences("app", 0)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) runCatching { coverUrl = saveLocalCover(ctx.filesDir, ctx.contentResolver, uri) }
            .onFailure { Toast.makeText(ctx, "Не удалось загрузить картинку", Toast.LENGTH_SHORT).show() }
    }
    var online by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<Hit>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun search(q: String) {
        status = "Поиск…"
        scope.launch {
            runCatching { searchOnline(q, googleKey(prefs)) }
                .onSuccess { hits = it; status = if (it.isNotEmpty()) "" else if (googleKey(prefs).isBlank()) "Ничего не найдено. Для украинских и других неанглийских изданий добавьте ключ Google Books (вкладка «Цели»)" else "Ничего не найдено" }
                .onFailure { status = "Нет связи с сервером" }
        }
    }
    fun scan() {
        val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A).build()
        GmsBarcodeScanning.getClient(ctx, opts).startScan()
            .addOnSuccessListener { b -> b.rawValue?.let { online = it; search(it) } }
            .addOnFailureListener { status = "Не удалось открыть сканер" }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (book == null) "Новая книга" else "Редактировать") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (book == null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(online, { online = it }, Modifier.weight(1f), label = { Text("Найти онлайн") }, placeholder = { Text("Название, автор или ISBN") }, singleLine = true)
                        Button({ search(online.trim()) }, enabled = online.isNotBlank()) { Text("OK") }
                    }
                    OutlinedButton({ scan() }) { Text("Сканировать штрихкод") }
                    if (status.isNotEmpty()) Text(status, fontSize = 12.sp)
                    hits.forEach { h ->
                        HitRow(h) { title = h.title; author = h.author; isbn = h.isbn; pages = h.pages?.toString() ?: pages; coverUrl = h.coverUrl; hits = emptyList() }
                    }
                    HorizontalDivider()
                }
                OutlinedTextField(title, { title = it }, label = { Text("Название") }, singleLine = true)
                OutlinedTextField(author, { author = it }, label = { Text("Автор") }, singleLine = true)
                OutlinedTextField(isbn, { isbn = it.filter { c -> c.isDigit() || c == '-' || c == 'X' }.take(17) }, label = { Text("ISBN") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(pages, { pages = it.digits() }, label = { Text("Страниц") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedButton({ picker.launch("image/*") }) { Text(if (coverUrl == null) "Обложка из галереи" else "Сменить обложку (есть)") }
                OutlinedTextField(notes, { notes = it }, label = { Text("Заметки") }, minLines = 3)
                if (book != null) OutlinedTextField(cur, { cur = it.digits() }, label = { Text("Текущая страница") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        },
        confirmButton = {
            TextButton({
                onSave(
                    (book ?: Book(UUID.randomUUID().toString(), "", "", "", 0, color = spineColors.random()))
                        .copy(title = title.trim(), author = author.trim(), isbn = isbn.trim(), pages = p, currentPage = cur.toIntOrNull() ?: 0, coverUrl = coverUrl, notes = notes.trim()),
                )
            }, enabled = title.isNotBlank() && p > 0) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Отмена") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FinishedDateDialog(initialDay: Long, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    val dayMs = 86_400_000L // the picker works in UTC midnight millis, which maps 1:1 to epoch days
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initialDay * dayMs,
        selectableDates = object : SelectableDates { override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today() * dayMs },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ state.selectedDateMillis?.let { onPick(Math.floorDiv(it, dayMs)) } }, enabled = state.selectedDateMillis != null) { Text("Готово") } },
        dismissButton = { TextButton(onDismiss) { Text("Отмена") } },
    ) { DatePicker(state, title = { Text("Когда прочитана?", Modifier.padding(start = 24.dp, top = 16.dp)) }) }
}

@Composable
private fun HitRow(h: Hit, onClick: () -> Unit) {
    val dir = LocalContext.current.filesDir
    val img = produceState<ImageBitmap?>(null, h.coverUrl) { value = h.coverUrl?.let { loadCover(dir, it)?.asImageBitmap() } }.value
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp, 64.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFFDDD2BE))) {
            if (img != null) Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Column {
            Text(h.title, fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(h.author, h.extra, h.pages?.let { "$it стр." }).filter { !it.isNullOrEmpty() }.joinToString(" · "),
                fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun String.digits() = filter { it.isDigit() }.take(6)

// ---------- Book details ----------

@Composable
fun DetailScreen(store: Store, book: Book, back: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var pickingDate by remember { mutableStateOf(false) }
    var editingSession by remember { mutableStateOf<Int?>(null) }
    val hist = store.sessions.withIndex().filter { it.value.bookId == book.id }.reversed()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(back) { Text("← Назад") }
        rememberCover(book)?.let { Image(it, null, Modifier.height(220.dp).aspectRatio(it.width / it.height.toFloat()).clip(RoundedCornerShape(4.dp)), contentScale = ContentScale.Crop) }
        Text(book.title, style = MaterialTheme.typography.headlineSmall)
        if (book.author.isNotBlank()) Text(book.author, style = MaterialTheme.typography.titleMedium)
        if (book.isbn.isNotBlank()) Text("ISBN ${book.isbn}")
        Row {
            repeat(5) { i ->
                Text(
                    if (i < book.rating) "★" else "☆", fontSize = 30.sp, color = Color(0xFFC8962E),
                    modifier = Modifier.clickable { store.update(book.copy(rating = if (book.rating == i + 1) 0 else i + 1)) }.padding(end = 6.dp),
                )
            }
        }
        if (book.notes.isNotBlank()) Text(book.notes)
        LinearProgressIndicator({ book.currentPage / book.pages.toFloat() }, Modifier.fillMaxWidth())
        Text("Страница ${book.currentPage} из ${book.pages}" + (book.finishedDay?.let { " · прочитана ${LocalDate.ofEpochDay(it)}" } ?: ""))
        if (book.finishedDay == null) Button({ store.startTimer(book.id) }, Modifier.fillMaxWidth()) { Text("Начать чтение") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ editing = true }) { Text("Изменить") }
            OutlinedButton({ deleting = true }) { Text("Удалить") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ pickingDate = true }) { Text(if (book.finishedDay == null) "Прочитана…" else "Дата прочтения") }
            if (book.finishedDay != null) OutlinedButton({ store.setFinished(book, false) }) { Text("Не прочитана") }
        }
        Text("Сессии чтения", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        if (hist.isEmpty()) Text("Пока нет")
        hist.forEach { (i, ss) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${LocalDate.ofEpochDay(ss.day)} · ${ss.seconds / 60} мин · ${ss.pages} стр.", Modifier.weight(1f))
                TextButton({ editingSession = i }) { Text("Правка") }
            }
        }
    }
    editingSession?.let { i ->
        store.sessions.getOrNull(i)?.let { ss ->
            var mins by remember(i) { mutableStateOf((ss.seconds / 60).toString()) }
            var pg by remember(i) { mutableStateOf(ss.pages.toString()) }
            AlertDialog(
                onDismissRequest = { editingSession = null },
                title = { Text("Сессия ${LocalDate.ofEpochDay(ss.day)}") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(mins, { mins = it.digits() }, label = { Text("Минут") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        OutlinedTextField(pg, { pg = it.digits() }, label = { Text("Страниц") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Text("Прогресс самой книги не меняется — его правят через «Изменить».", fontSize = 12.sp)
                    }
                },
                confirmButton = {
                    TextButton({
                        val m = mins.toIntOrNull() ?: 0
                        store.updateSession(i, ss.copy(seconds = if (m == ss.seconds / 60) ss.seconds else m * 60, pages = pg.toIntOrNull() ?: 0)); editingSession = null
                    }) { Text("Сохранить") }
                },
                dismissButton = {
                    Row {
                        TextButton({ store.deleteSession(i); editingSession = null }) { Text("Удалить") }
                        TextButton({ editingSession = null }) { Text("Отмена") }
                    }
                },
            )
        }
    }
    if (editing) BookDialog(book, { editing = false }) { store.update(it); editing = false }
    if (pickingDate) FinishedDateDialog(book.finishedDay ?: today(), { pickingDate = false }) { store.setFinished(book, true, it); pickingDate = false }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("Удалить «${book.title}»?") },
        text = { Text("Вместе с историей чтения.") },
        confirmButton = { TextButton({ store.delete(book.id); back() }) { Text("Удалить") } },
        dismissButton = { TextButton({ deleting = false }) { Text("Отмена") } },
    )
}

// ---------- Timer ----------

@Composable
fun TimerScreen(store: Store, book: Book) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var frozen by remember { mutableStateOf<Int?>(null) }
    var pages by remember { mutableStateOf(book.currentPage.toString()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(500) } }
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    val secs = store.elapsedSeconds(now)
    val running = store.activeStart > 0
    var resumeOnCancel by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(book.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(
            "%d:%02d:%02d".format(secs / 3600, secs / 60 % 60, secs % 60), fontSize = 64.sp, fontWeight = FontWeight.Light,
            modifier = Modifier.padding(top = 32.dp), color = if (running) Color.Unspecified else Color.Gray,
        )
        Text(if (running) " " else "Пауза", Modifier.padding(bottom = 24.dp), color = Color.Gray)
        OutlinedButton({ if (running) store.pauseTimer() else store.resumeTimer() }, Modifier.fillMaxWidth()) { Text(if (running) "Пауза" else "Продолжить") }
        Button({ resumeOnCancel = running; store.pauseTimer(); frozen = secs }, Modifier.fillMaxWidth()) { Text("Закончить") }
        TextButton({ store.cancelTimer() }) { Text("Сбросить") }
    }
    frozen?.let { s ->
        var mins by remember { mutableStateOf((s / 60).toString()) }
        AlertDialog(
            onDismissRequest = { frozen = null; if (resumeOnCancel) store.resumeTimer() },
            title = { Text("На какой странице остановились?") },
            text = {
                Column {
                    Text("Было: стр. ${book.currentPage} из ${book.pages}")
                    OutlinedTextField(pages, { pages = it.digits() }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text("Минут чтения", Modifier.padding(top = 12.dp))
                    OutlinedTextField(mins, { mins = it.digits() }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            },
            confirmButton = { TextButton({ store.finishSession(book, if (mins == (s / 60).toString()) s else (mins.toIntOrNull() ?: 0) * 60, pages.toIntOrNull() ?: book.currentPage) }) { Text("Сохранить") } },
            dismissButton = { TextButton({ frozen = null; if (resumeOnCancel) store.resumeTimer() }) { Text("Продолжить чтение") } },
        )
    }
}

// ---------- Goals, stats, export/import ----------

@Composable
fun GoalsScreen(store: Store) {
    val ctx = LocalContext.current
    val d = today()
    val year = LocalDate.now().year
    val g = store.goals
    val booksThisYear = store.books.count { b -> b.finishedDay?.let { LocalDate.ofEpochDay(it).year == year } == true }
    val todaySessions = store.sessions.filter { it.day == d }
    val prefs = ctx.getSharedPreferences("app", 0)
    var editing by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(store.toJson(true).toByteArray()) } }
            .onSuccess { toast("Экспортировано") }.onFailure { toast("Ошибка экспорта") }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { pendingImport = it }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Цели", style = MaterialTheme.typography.headlineSmall)
        GoalRow("Книг в $year", booksThisYear, g.yearBooks, "")
        GoalRow("Страниц сегодня", todaySessions.sumOf { it.pages }, g.dayPages, "")
        GoalRow("Минут сегодня", todaySessions.sumOf { it.seconds } / 60, g.dayMinutes, "")
        Button({ editing = true }) { Text("Изменить цели") }
        HorizontalDivider()
        Text("Данные", style = MaterialTheme.typography.titleMedium)
        Text("Всё хранится только на этом устройстве. Экспорт сохраняет файл JSON, импорт заменяет текущие данные.")
        var gkey by remember { mutableStateOf(prefs.getString("gkey", "") ?: "") }
        OutlinedTextField(
            gkey, { gkey = it.trim(); prefs.edit().putString("gkey", gkey).apply() }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Ключ Google Books API (необязательно)") },
            supportingText = { Text("Нужен для поиска украинских и других неанглийских изданий. Хранится только на телефоне, в экспорт не попадает.") },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ exporter.launch("open-book-track-${LocalDate.now()}.json") }) { Text("Экспорт") }
            OutlinedButton({ importer.launch(arrayOf("*/*")) }) { Text("Импорт") }
        }
    }

    if (editing) {
        var y by remember { mutableStateOf(g.yearBooks.toString()) }
        var p by remember { mutableStateOf(g.dayPages.toString()) }
        var m by remember { mutableStateOf(g.dayMinutes.toString()) }
        val kb = KeyboardOptions(keyboardType = KeyboardType.Number)
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Цели (0 — без цели)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(y, { y = it.digits() }, label = { Text("Книг в год") }, singleLine = true, keyboardOptions = kb)
                    OutlinedTextField(p, { p = it.digits() }, label = { Text("Страниц в день") }, singleLine = true, keyboardOptions = kb)
                    OutlinedTextField(m, { m = it.digits() }, label = { Text("Минут в день") }, singleLine = true, keyboardOptions = kb)
                }
            },
            confirmButton = {
                TextButton({ store.saveGoals(Goals(y.toIntOrNull() ?: 0, p.toIntOrNull() ?: 0, m.toIntOrNull() ?: 0)); editing = false }) { Text("Сохранить") }
            },
            dismissButton = { TextButton({ editing = false }) { Text("Отмена") } },
        )
    }
    pendingImport?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text("Импортировать данные?") },
            text = { Text("Текущие книги, история и цели будут заменены.") },
            confirmButton = {
                TextButton({
                    pendingImport = null
                    runCatching { store.load(ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }) }
                        .onSuccess { toast("Импортировано") }.onFailure { toast("Неверный файл") }
                }) { Text("Заменить") }
            },
            dismissButton = { TextButton({ pendingImport = null }) { Text("Отмена") } },
        )
    }
}

@Composable
fun GoalRow(label: String, value: Int, target: Int, unit: String) {
    Column {
        Text(if (target > 0) "$label: $value / $target$unit" else "$label: $value (цель не задана)")
        if (target > 0) LinearProgressIndicator({ (value / target.toFloat()).coerceAtMost(1f) }, Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}
