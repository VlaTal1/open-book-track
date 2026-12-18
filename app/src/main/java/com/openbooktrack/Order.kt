package com.openbooktrack

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay

private val ROW_H = 76.dp

/** Long-press a row and drag to reorder; the new order is the book list order, shown on the shelf as "Мой порядок". */
@Composable
fun OrderScreen(store: Store) {
    val list = rememberLazyListState()
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val rowPx = with(LocalDensity.current) { ROW_H.toPx() }

    // Moves the dragged book past neighbours it has crossed; rows have a fixed height, so the shift is exact.
    fun settle() {
        val id = dragging ?: return
        val from = store.books.indexOfFirst { it.id == id }
        if (from < 0) return
        val to = (from + Math.round(dragOffset / rowPx)).coerceIn(0, store.books.lastIndex)
        if (to != from) { store.moveBook(from, to); dragOffset -= (to - from) * rowPx }
    }

    // Auto-scroll while the dragged row is held near the top or bottom edge.
    LaunchedEffect(dragging) {
        while (dragging != null) {
            val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == dragging }
            if (info != null) {
                val center = info.offset + dragOffset + rowPx / 2
                val dy = when {
                    center < rowPx -> -14f
                    center > list.layoutInfo.viewportSize.height - rowPx -> 14f
                    else -> 0f
                }
                if (dy != 0f) { dragOffset += list.scrollBy(dy); settle() }
            }
            delay(16)
        }
    }

    LazyColumn(Modifier.fillMaxSize(), state = list) {
        item(key = "hint") {
            Text("Порядок книг", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 4.dp))
            Text(
                "Удерживайте строку и перетащите. На полке этот порядок виден при сортировке «Мой порядок».",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), fontSize = 13.sp, color = Color.Gray,
            )
        }
        itemsIndexed(store.books, key = { _, b -> b.id }) { _, b ->
            val isDragged = dragging == b.id
            val img = rememberCover(b)
            Row(
                Modifier.fillMaxWidth().height(ROW_H).zIndex(if (isDragged) 1f else 0f)
                    .pointerInput(b.id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { dragging = b.id; dragOffset = 0f },
                            onDrag = { change, d -> change.consume(); dragOffset += d.y; settle() },
                            onDragEnd = { dragging = null; dragOffset = 0f },
                            onDragCancel = { dragging = null; dragOffset = 0f },
                        )
                    }
                    .then(
                        if (isDragged) Modifier.graphicsLayer { translationY = dragOffset; shadowElevation = 16f }.background(MaterialTheme.colorScheme.surface)
                        else Modifier.animateItem(),
                    )
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(40.dp, 58.dp).clip(RoundedCornerShape(3.dp)).background(Color(b.color))) {
                    if (img != null) Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Column(Modifier.weight(1f)) {
                    Text(b.title, fontWeight = FontWeight.Medium, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (b.author.isNotBlank()) Text(b.author, fontSize = 12.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("≡", fontSize = 26.sp, color = Color.Gray)
            }
        }
    }
}
