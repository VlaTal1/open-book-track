package com.openbooktrack

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

private val RU = Locale.forLanguageTag("ru")

private fun duration(secs: Int) = if (secs >= 3600) "${secs / 3600} ч ${secs / 60 % 60} мин" else "${secs / 60} мин"

@Composable
fun StatsScreen(store: Store) {
    val s = store.sessions
    val days = s.filter { it.pages > 0 || it.seconds > 0 }.map { it.day }.toSortedSet()
    val pages = s.sumOf { it.pages }
    val secs = s.sumOf { it.seconds }
    val t = today()
    var streak = 0
    var d = if (t in days) t else t - 1
    while (d in days) { streak++; d-- }
    var best = 0; var run = 0; var prev = Long.MIN_VALUE
    for (x in days) { run = if (x == prev + 1) run + 1 else 1; best = maxOf(best, run); prev = x }
    val last7 = (6 downTo 0).map { t - it }.map { day -> day to s.filter { it.day == day }.sumOf { it.pages } }
    val max = maxOf(1, last7.maxOf { it.second })

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Статистика", style = MaterialTheme.typography.headlineSmall)
        StatRow("Прочитано книг", store.books.count { it.finishedDay != null }.toString())
        StatRow("Всего страниц", pages.toString())
        StatRow("Всего времени", duration(secs))
        StatRow("Дней с чтением", days.size.toString())
        StatRow("Страниц в день (в среднем)", if (days.isEmpty()) "—" else (pages / days.size).toString())
        StatRow("Минут в день (в среднем)", if (days.isEmpty()) "—" else (secs / 60 / days.size).toString())
        StatRow("Скорость", if (secs < 60) "—" else "${pages * 3600 / secs} стр/час")
        StatRow("Серия подряд", "$streak дн.")
        StatRow("Лучшая серия", "$best дн.")
        Text("Страниц за 7 дней", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        Row(Modifier.fillMaxWidth().height(130.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            last7.forEach { (day, p) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(p.toString(), fontSize = 11.sp)
                    Box(Modifier.fillMaxWidth().height((80f * p / max).coerceAtLeast(2f).dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.primary))
                    Text(LocalDate.ofEpochDay(day).dayOfWeek.getDisplayName(TextStyle.SHORT, RU), fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Text(value, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun CalendarScreen(store: Store, open: (String) -> Unit) {
    var month by rememberSaveable { mutableStateOf(YearMonth.now().toString()) }
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    val ym = YearMonth.parse(month)
    val offset = ym.atDay(1).dayOfWeek.value - 1
    val len = ym.lengthOfMonth()
    val byDay = store.sessions.groupBy { it.day }
    val finishedByDay = store.books.filter { it.finishedDay != null }.groupBy { it.finishedDay!! }
    val t = today()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ month = ym.minusMonths(1).toString() }) { Text("<") }
            Text(
                ym.month.getDisplayName(TextStyle.FULL_STANDALONE, RU).replaceFirstChar { it.uppercase() } + " ${ym.year}",
                Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium,
            )
            TextButton({ month = ym.plusMonths(1).toString() }) { Text(">") }
        }
        Row {
            (1..7).forEach { i ->
                Text(
                    java.time.DayOfWeek.of(i).getDisplayName(TextStyle.SHORT, RU),
                    Modifier.weight(1f), textAlign = TextAlign.Center, fontSize = 12.sp,
                )
            }
        }
        repeat((offset + len + 6) / 7) { r ->
            Row {
                repeat(7) { c ->
                    val n = r * 7 + c - offset + 1
                    Box(Modifier.weight(1f).height(72.dp).padding(1.dp)) {
                        if (n in 1..len) {
                            val day = ym.atDay(n).toEpochDay()
                            val books = (byDay[day].orEmpty().map { it.bookId } + finishedByDay[day].orEmpty().map { it.id }).distinct().mapNotNull { id -> store.books.find { it.id == id } }
                            DayCell(n, books, today = day == t, chosen = day == selected) { selected = day }
                        }
                    }
                }
            }
        }
        selected?.let { day ->
            Text(LocalDate.ofEpochDay(day).toString(), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
            val list = byDay[day].orEmpty()
            val done = finishedByDay[day].orEmpty()
            if (list.isEmpty() && done.isEmpty()) Text("В этот день чтения не было")
            done.forEach { b -> Text("«${b.title}» — прочитана", Modifier.fillMaxWidth().clickable { open(b.id) }.padding(vertical = 8.dp), fontWeight = FontWeight.Medium) }
            list.forEach { ss ->
                val b = store.books.find { it.id == ss.bookId }
                if (b != null) Text(
                    "${b.title} · ${ss.seconds / 60} мин · ${ss.pages} стр.",
                    Modifier.fillMaxWidth().clickable { open(b.id) }.padding(vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun DayCell(n: Int, books: List<Book>, today: Boolean, chosen: Boolean, onClick: () -> Unit) {
    val first = books.firstOrNull()
    val img = first?.let { rememberCover(it) }
    Box(
        Modifier.fillMaxSize().clip(RoundedCornerShape(4.dp))
            .background(first?.let { Color(it.color) } ?: Color(0xFFEFE6D6))
            .then(if (chosen || today) Modifier.border(2.dp, if (chosen) MaterialTheme.colorScheme.primary else Color(0xFFE0B94A), RoundedCornerShape(4.dp)) else Modifier)
            .clickable(onClick = onClick),
    ) {
        if (img != null) Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Text(
            n.toString(), Modifier.align(Alignment.TopStart).background(Color.Black.copy(alpha = if (first != null) .55f else 0f)).padding(horizontal = 3.dp),
            fontSize = 11.sp, color = if (first != null) Color.White else Color.Black,
        )
        if (books.size > 1) Text(
            "+${books.size - 1}", Modifier.align(Alignment.BottomEnd).background(Color.Black.copy(alpha = .65f)).padding(horizontal = 3.dp),
            fontSize = 11.sp, color = Color.White,
        )
    }
}
