package com.openbooktrack

import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.util.Base64
import java.util.UUID

data class Book(
    val id: String,
    val title: String,
    val author: String,
    val isbn: String,
    val pages: Int,
    val currentPage: Int = 0,
    val finishedDay: Long? = null,
    val color: Int,
    val coverUrl: String? = null,
    val rating: Int = 0,
    val notes: String = "",
)

data class Session(val bookId: String, val day: Long, val seconds: Int, val pages: Int)
data class Goals(val yearBooks: Int = 0, val dayPages: Int = 0, val dayMinutes: Int = 0)

/** Only names we generate ourselves are accepted from an import, so a crafted file cannot write outside the covers folder. */
private val LOCAL_COVER = Regex("local-[A-Za-z0-9-]+\\.jpg")

fun today(): Long = LocalDate.now().toEpochDay()

val spineColors = listOf(
    0xFF8B3A3A, 0xFF2F5D62, 0xFF5B4B8A, 0xFF3F6B3A, 0xFFB5651D, 0xFF2E4A7D, 0xFF7A4E2D, 0xFF8A2D5B,
).map { it.toInt() }

/** All data lives in one JSON file in app-private storage; the same JSON is the export format. */
class Store(private val file: File) {
    val books = mutableStateListOf<Book>()
    val sessions = mutableStateListOf<Session>()
    var goals by mutableStateOf(Goals())
        private set
    var activeBookId by mutableStateOf<String?>(null)
        private set
    /** Millis when the running segment began; 0 while paused. */
    var activeStart by mutableLongStateOf(0L)
        private set
    /** Millis accumulated in earlier segments (before pauses). */
    var activeElapsed by mutableLongStateOf(0L)
        private set

    init {
        if (file.exists()) runCatching { load(file.readText(), keepTimer = true) }
    }

    /** Parses everything first, so a bad file never leaves half-imported data. Throws on bad input. */
    fun load(text: String, keepTimer: Boolean = false) {
        val o = JSONObject(text)
        val b = o.getJSONArray("books").let { a ->
            List(a.length()) {
                val j = a.getJSONObject(it)
                Book(
                    j.getString("id"), j.getString("title"), j.optString("author"), j.optString("isbn"),
                    j.getInt("pages"), j.optInt("currentPage"),
                    if (j.has("finishedDay")) j.getLong("finishedDay") else null, j.optInt("color", spineColors[0]),
                    when {
                        j.has("coverUrl") -> j.getString("coverUrl")
                        j.has("coverId") -> "https://covers.openlibrary.org/b/id/${j.getLong("coverId")}-M.jpg?default=false" // exports from older versions
                        else -> null
                    },
                    j.optInt("rating"), j.optString("notes"),
                )
            }
        }
        val s = o.getJSONArray("sessions").let { a ->
            List(a.length()) {
                val j = a.getJSONObject(it)
                Session(j.getString("bookId"), j.getLong("day"), j.getInt("seconds"), j.getInt("pages"))
            }
        }
        val g = o.optJSONObject("goals")?.let { Goals(it.optInt("yearBooks"), it.optInt("dayPages"), it.optInt("dayMinutes")) } ?: Goals()
        // Gallery covers travel inside the export as base64; decode now so a bad file fails before anything is replaced.
        val covers = o.optJSONObject("covers")?.let { c ->
            c.keys().asSequence().filter { k -> LOCAL_COVER.matches(k) }.associateWith { k -> Base64.getDecoder().decode(c.getString(k)) }
        } ?: emptyMap()
        val active = if (keepTimer) o.optString("activeBookId").takeIf { id -> b.any { it.id == id } } else null
        books.clear(); books.addAll(b)
        sessions.clear(); sessions.addAll(s)
        goals = g
        activeBookId = active
        activeStart = if (active != null) o.optLong("activeStart") else 0L
        activeElapsed = if (active != null) o.optLong("activeElapsed") else 0L
        coversDir.mkdirs()
        covers.forEach { (name, bytes) -> File(coversDir, name).writeBytes(bytes) }
        pruneCovers()
        save()
    }

    private val coversDir get() = File(file.parentFile, "covers")

    /** Deletes cached covers no book refers to (e.g. thumbnails of search results that were never picked). */
    private fun pruneCovers() {
        val keep = books.mapNotNull { it.coverUrl }.map { if (it.startsWith("local:")) it.removePrefix("local:") else "${it.hashCode()}.jpg" }.toSet()
        coversDir.listFiles()?.forEach { if (it.name !in keep) it.delete() }
    }

    fun toJson(forExport: Boolean = false): String = JSONObject().apply {
        put("version", 1)
        put("books", JSONArray(books.map {
            JSONObject().put("id", it.id).put("title", it.title).put("author", it.author).put("isbn", it.isbn)
                .put("pages", it.pages).put("currentPage", it.currentPage).put("color", it.color).put("rating", it.rating).put("notes", it.notes)
                .apply { it.finishedDay?.let { d -> put("finishedDay", d) }; it.coverUrl?.let { c -> put("coverUrl", c) } }
        }))
        put("sessions", JSONArray(sessions.map {
            JSONObject().put("bookId", it.bookId).put("day", it.day).put("seconds", it.seconds).put("pages", it.pages)
        }))
        put("goals", JSONObject().put("yearBooks", goals.yearBooks).put("dayPages", goals.dayPages).put("dayMinutes", goals.dayMinutes))
        if (forExport) {
            val local = JSONObject()
            books.mapNotNull { it.coverUrl }.filter { it.startsWith("local:") }.forEach { u ->
                val name = u.removePrefix("local:")
                File(coversDir, name).takeIf { f -> f.exists() }?.let { f -> local.put(name, Base64.getEncoder().encodeToString(f.readBytes())) }
            }
            put("covers", local)
        }
        if (!forExport && activeBookId != null) put("activeBookId", activeBookId).put("activeStart", activeStart).put("activeElapsed", activeElapsed)
    }.toString()

    private fun save() {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(toJson())
        tmp.renameTo(file)
        onTimerChange?.invoke()
    }

    /** Called after every save so the ongoing notification can follow the timer. */
    var onTimerChange: (() -> Unit)? = null

    fun add(b: Book) { books.add(b); save() }

    fun moveBook(from: Int, to: Int) { books.add(to, books.removeAt(from)); save() }

    fun updateSession(i: Int, s: Session) { sessions[i] = s; save() }
    fun deleteSession(i: Int) { sessions.removeAt(i); save() }

    fun update(b: Book) {
        val i = books.indexOfFirst { it.id == b.id }
        if (i < 0) return
        val page = b.currentPage.coerceIn(0, b.pages)
        books[i] = b.copy(currentPage = page)
        save()
    }

    fun delete(id: String) {
        books.removeAll { it.id == id }
        sessions.removeAll { it.bookId == id }
        if (activeBookId == id) activeBookId = null
        save()
    }

    fun setFinished(b: Book, finished: Boolean, day: Long = today()) =
        update(if (finished) b.copy(finishedDay = day, currentPage = b.pages) else b.copy(finishedDay = null))

    fun saveGoals(g: Goals) { goals = g; save() }

    fun startTimer(id: String) { activeBookId = id; activeElapsed = 0; activeStart = System.currentTimeMillis(); save() }
    fun pauseTimer() { if (activeStart > 0) { activeElapsed += System.currentTimeMillis() - activeStart; activeStart = 0; save() } }
    fun resumeTimer() { if (activeStart == 0L) { activeStart = System.currentTimeMillis(); save() } }
    fun elapsedSeconds(now: Long) = ((activeElapsed + if (activeStart > 0) now - activeStart else 0) / 1000).toInt().coerceAtLeast(0)
    fun cancelTimer() { activeBookId = null; save() }

    /** [newPage] is the page where the reader stopped; pages read = progress made (0 if they went back). */
    fun finishSession(book: Book, seconds: Int, newPage: Int) {
        val page = newPage.coerceIn(0, book.pages)
        sessions.add(Session(book.id, today(), seconds, (page - book.currentPage).coerceAtLeast(0)))
        activeBookId = null
        update(book.copy(currentPage = page, finishedDay = book.finishedDay ?: if (page >= book.pages) today() else null))
    }
}

data class Hit(val title: String, val author: String, val isbn: String, val pages: Int?, val coverUrl: String?, val extra: String = "")

private fun httpGet(url: String): String {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 10000; c.readTimeout = 10000
    c.setRequestProperty("User-Agent", "OpenBookTrack")
    try {
        check(c.responseCode in 200..299) { "HTTP ${c.responseCode}" }
        return c.inputStream.use { it.readBytes().decodeToString() }
    } finally { c.disconnect() }
}

private fun isbnOf(q: String) = q.filter { it.isDigit() || it == 'X' }.takeIf { it.length == 10 || it.length == 13 }

private fun searchOpenLibrary(q: String): List<Hit> {
    val isbn = isbnOf(q)
    val param = if (isbn != null) "isbn=$isbn" else "q=" + URLEncoder.encode(q, "UTF-8")
    val docs = JSONObject(httpGet("https://openlibrary.org/search.json?$param&limit=10&fields=title,author_name,isbn,number_of_pages_median,cover_i")).getJSONArray("docs")
    return List(docs.length()) {
        val d = docs.getJSONObject(it)
        val isbns = d.optJSONArray("isbn")
        Hit(
            d.optString("title"), d.optJSONArray("author_name")?.optString(0) ?: "",
            isbn ?: (0 until (isbns?.length() ?: 0)).map { i -> isbns!!.getString(i) }.firstOrNull { s -> s.length == 13 } ?: "",
            d.optInt("number_of_pages_median").takeIf { p -> p > 0 },
            d.optLong("cover_i").takeIf { c -> c > 0 }?.let { c -> "https://covers.openlibrary.org/b/id/$c-M.jpg?default=false" },
        )
    }
}

/** Google Books has far better coverage of non-English editions; keyless requests have no quota, so a personal API key is needed. */
private fun searchGoogle(q: String, key: String): List<Hit> {
    val query = isbnOf(q)?.let { "isbn:$it" } ?: q
    val url = "https://www.googleapis.com/books/v1/volumes?q=" + URLEncoder.encode(query, "UTF-8") +
        "&maxResults=10&printType=books&fields=items(volumeInfo(title,authors,publisher,publishedDate,pageCount,industryIdentifiers,imageLinks))" +
        if (key.isNotBlank()) "&key=" + URLEncoder.encode(key.trim(), "UTF-8") else ""
    val items = JSONObject(httpGet(url)).optJSONArray("items") ?: return emptyList()
    return List(items.length()) {
        val v = items.getJSONObject(it).getJSONObject("volumeInfo")
        val ids = v.optJSONArray("industryIdentifiers")
        val isbn = (0 until (ids?.length() ?: 0)).map { i -> ids!!.getJSONObject(i) }.firstOrNull { o -> o.optString("type") == "ISBN_13" }?.optString("identifier") ?: ""
        Hit(
            v.optString("title"), v.optJSONArray("authors")?.optString(0) ?: "", isbn,
            v.optInt("pageCount").takeIf { p -> p > 0 },
            v.optJSONObject("imageLinks")?.optString("thumbnail")?.takeIf { u -> u.isNotEmpty() }?.replace("http://", "https://")?.replace("&edge=curl", ""),
            listOf(v.optString("publisher"), v.optString("publishedDate").take(4)).filter { x -> x.isNotEmpty() }.joinToString(", "),
        )
    }
}

/** Both sources in parallel; throws only if both fail. Google results first. */
suspend fun searchOnline(q: String, googleKey: String): List<Hit> = withContext(Dispatchers.IO) {
    val g = async { runCatching { searchGoogle(q, googleKey) } }
    val o = async { runCatching { searchOpenLibrary(q) } }
    val gr = g.await(); val or = o.await()
    if (gr.isFailure && or.isFailure) throw or.exceptionOrNull()!!
    gr.getOrDefault(emptyList()) + or.getOrDefault(emptyList())
}

/** Cover cache in app-private storage; downloaded once, re-downloaded if missing (e.g. after import). Null if unavailable. */
suspend fun loadCover(dir: File, url: String): Bitmap? = withContext(Dispatchers.IO) {
    if (url.startsWith("local:")) return@withContext BitmapFactory.decodeFile(File(dir, "covers/" + url.removePrefix("local:")).path)
    val f = File(dir, "covers/${url.hashCode()}.jpg")
    runCatching {
        if (!f.exists()) {
            f.parentFile!!.mkdirs()
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 10000
            try { f.writeBytes(c.inputStream.use { it.readBytes() }) } finally { c.disconnect() }
        }
        BitmapFactory.decodeFile(f.path)
    }.getOrNull()
}

/** Spine colour from a cover: the most vivid hue family (weighted by saturation*value); plain average for near-greyscale covers. Darkened so white text stays readable. */
fun accentColor(src: Bitmap): Int {
    val w = 16; val h = 24
    val px = IntArray(w * h)
    Bitmap.createScaledBitmap(src, w, h, true).getPixels(px, 0, w, 0, 0, w, h)
    val hsv = FloatArray(3)
    val weight = DoubleArray(12)
    val rgb = Array(12) { DoubleArray(3) }
    val all = DoubleArray(3)
    for (c in px) {
        android.graphics.Color.colorToHSV(c, hsv)
        val wt = (hsv[1] * hsv[2]).toDouble()
        val k = (hsv[0] / 30).toInt().coerceAtMost(11)
        weight[k] += wt
        rgb[k][0] += wt * android.graphics.Color.red(c); rgb[k][1] += wt * android.graphics.Color.green(c); rgb[k][2] += wt * android.graphics.Color.blue(c)
        all[0] += android.graphics.Color.red(c); all[1] += android.graphics.Color.green(c); all[2] += android.graphics.Color.blue(c)
    }
    val best = weight.indices.maxBy { weight[it] }
    val col = if (weight[best] < 5.0) android.graphics.Color.rgb((all[0] / px.size).toInt(), (all[1] / px.size).toInt(), (all[2] / px.size).toInt())
    else android.graphics.Color.rgb((rgb[best][0] / weight[best]).toInt(), (rgb[best][1] / weight[best]).toInt(), (rgb[best][2] / weight[best]).toInt())
    android.graphics.Color.colorToHSV(col, hsv)
    hsv[2] = hsv[2].coerceAtMost(0.6f)
    return android.graphics.Color.HSVToColor(hsv)
}

/** Copies a picked image into app storage (downscaled) and returns the "local:" cover reference. Not part of exports. */
fun saveLocalCover(dir: File, cr: ContentResolver, uri: Uri): String {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    cr.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
    val opts = BitmapFactory.Options().apply { inSampleSize = maxOf(1, bounds.outHeight / 1200) }
    val bmp = cr.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, opts) }!!
    val scale = minOf(1f, 700f / bmp.height)
    val out = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), 700, true) else bmp
    val name = "local-${UUID.randomUUID()}.jpg"
    File(dir, "covers").mkdirs()
    FileOutputStream(File(dir, "covers/$name")).use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    return "local:$name"
}

/** One Store per process, shared by the activity and the notification receiver. */
object Repo {
    @Volatile private var store: Store? = null
    fun get(ctx: android.content.Context): Store = store ?: synchronized(this) {
        store ?: run {
            val app = ctx.applicationContext
            Store(File(app.filesDir, "data.json")).also { s ->
                s.onTimerChange = { TimerNotification.update(app, s) }
                store = s
            }
        }
    }
}
