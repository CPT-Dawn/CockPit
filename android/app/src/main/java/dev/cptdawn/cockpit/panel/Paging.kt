package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/**
 * Paging: a panel with more than its room holds shows it a page at a time, each page in turn for
 * [PAGE_SECONDS] of the Host's clock, so every item shows without a touch and nothing is only counted.
 */
const val PAGE_SECONDS = 8L

/** The page turn at [hostSecond]: it moves on once every [PAGE_SECONDS]. */
fun pageTurn(hostSecond: Long): Long = Math.floorDiv(hostSecond, PAGE_SECONDS)

/** Which of [count] pages shows at [turn] (see [pageTurn]). */
fun pageAt(turn: Long, count: Int): Int = if (count <= 1) 0 else Math.floorMod(turn, count.toLong()).toInt()

/** [items] in as few pages of at most [perPage] as hold them, as even as they go: seven in pages of five are four and three. */
fun <T> pagesOf(items: List<T>, perPage: Int): List<List<T>> {
    if (items.size <= perPage) return listOf(items)
    val count = (items.size + perPage - 1) / perPage
    val base = items.size / count
    val extra = items.size % count
    var start = 0
    return List(count) { i ->
        val size = base + if (i < extra) 1 else 0
        items.subList(start, start + size).also { start += size }
    }
}

/**
 * Which page shows, of how many: "1/3", and under it a hairline that fills over the page's
 * [PAGE_SECONDS] on the Host's clock, so the turn never comes as a surprise.
 */
@Composable
fun PageMarker(page: Int, count: Int, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Txt("${page + 1}/$count", style.copy(color = color))
        Spacer(
            Modifier.padding(start = 6.dp).width(PAGE_BAR.dp).height(2.dp).live {
                val radius = CornerRadius(size.height / 2, size.height / 2)
                onDrawBehind {
                    drawRoundRect(color.copy(alpha = 0.18f), cornerRadius = radius)
                    val millis = motion.hostMillis() ?: return@onDrawBehind
                    val through = ((millis / 1000.0) % PAGE_SECONDS / PAGE_SECONDS).toFloat()
                    drawRoundRect(color.copy(alpha = 0.7f), Offset.Zero, Size(size.width * through, size.height), radius)
                }
            },
        )
    }
}

/** How wide a page marker's hairline is, in dp. */
const val PAGE_BAR = 18f
