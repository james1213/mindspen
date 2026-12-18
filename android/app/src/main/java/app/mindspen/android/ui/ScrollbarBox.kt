package app.mindspen.android.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Wysokości pozycji listy: LazyColumn mierzy tylko widoczne, więc zapamiętujemy już widziane, a resztę szacujemy
 * z ich „wagi” ([weight], np. liczba linii tekstu; domyślnie wszystkie równe). Pozycje bywają bardzo różne — cały ciągły tekst notatki to jedna pozycja wyższa niż ekran —
 * dlatego pasek liczy piksele, a nie numery pozycji.
 */
class ItemHeights(private val weight: (Int) -> Float = { 1f }) {
    private class Known(val height: Int, val weight: Float)

    private val known = HashMap<Int, Known>()
    private var heights = 0f
    private var weights = 0f

    fun record(index: Int, height: Int) {
        val entry = Known(height, weight(index))
        val old = known.put(index, entry)
        heights += height - (old?.height ?: 0)
        weights += entry.weight - (old?.weight ?: 0f)
    }

    private fun perWeight(): Float = if (weights <= 0f) 0f else heights / weights

    private fun height(index: Int, unit: Float): Float = known[index]?.height?.toFloat() ?: (unit * weight(index))

    /** Wysokość pozycji przed [index]; dla liczby pozycji — wysokość całej listy. */
    fun before(index: Int): Float {
        val unit = perWeight()
        var y = 0f
        for (i in 0 until index) y += height(i, unit)
        return y
    }

    /** Pozycja listy na wysokości [y] i przesunięcie wewnątrz niej. */
    fun locate(y: Float, count: Int): Pair<Int, Int> {
        val unit = perWeight()
        var rest = y.coerceAtLeast(0f)
        for (i in 0 until count) {
            val h = height(i, unit)
            if (rest < h || i == count - 1) return i to rest.roundToInt()
            rest -= h
        }
        return 0 to 0
    }
}

/** Położenie paska: jaka część treści jest widoczna i jak daleko przewinięto (0–1). */
private data class Position(val visible: Float, val scrolled: Float, val range: Float)

/** Pasek da się chwycić dopiero przy długiej treści; przy krótkiej zajmuje pół ekranu i przeszkadzałby w zwykłym przewijaniu. */
private const val DRAGGABLE_FROM_SCREENS = 3f

private val MIN_THUMB = 48.dp
/** Szerokość pasa przy krawędzi, w którym da się złapać uchwyt. */
private val TOUCH_WIDTH = 24.dp

/** Uchwyt na ekranie: położenie i wysokość w pikselach oraz droga, jaką może przebyć. */
private class Thumb(val top: Float, val height: Float, val free: Float)

private fun thumb(position: Position, scrolled: Float, track: Float, minimum: Float): Thumb {
    val height = (track * position.visible).coerceAtLeast(minimum).coerceAtMost(track)
    val free = (track - height).coerceAtLeast(1f)
    return Thumb(free * scrolled, height, free)
}

/**
 * Lista z paskiem przewijania przy prawej krawędzi — widocznym, gdy treść nie mieści się na ekranie.
 * Przy długiej treści pasek można złapać i przeciągnąć. [content] to LazyColumn z tym samym [state], na całe pudełko.
 * [weight] — przybliżona wysokość pozycji względem innych, gdy bardzo się różnią.
 */
@Composable
fun ScrollbarBox(
    state: LazyListState, modifier: Modifier = Modifier, weight: (Int) -> Float = { 1f }, content: @Composable BoxScope.() -> Unit,
) {
    val currentWeight by rememberUpdatedState(weight)
    val heights = remember(state) { ItemHeights { currentWeight(it) } }
    var dragged by remember(state) { mutableStateOf<Float?>(null) }
    val position by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()
            val viewport = info.viewportSize.height.toFloat()
            if (first == null || viewport <= 0f || !(state.canScrollForward || state.canScrollBackward)) return@derivedStateOf null
            info.visibleItemsInfo.forEach { heights.record(it.index, it.size) }
            val height = heights.before(info.totalItemsCount) + info.beforeContentPadding + info.afterContentPadding
            val range = (height - viewport).coerceAtLeast(1f)
            val scrolled = when {
                !state.canScrollBackward -> 0f // szacunek może się mylić, ale oba końce znamy na pewno
                !state.canScrollForward -> 1f
                else -> ((heights.before(first.index) - first.offset) / range).coerceIn(0f, 1f)
            }
            Position((viewport / (range + viewport)).coerceIn(0f, 1f), scrolled, range)
        }
    }

    Box(
        // Gest na nieruchomym pudełku, a nie na uchwycie: uchwyt ucieka spod palca i ruch liczony względem niego
        // się gubił. Przebieg „Initial” — przed listą, żeby nie zaczęła przewijać się po swojemu.
        modifier.pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val start = position ?: return@awaitEachGesture
                if (start.visible * DRAGGABLE_FROM_SCREENS > 1f) return@awaitEachGesture
                val thumb = thumb(start, start.scrolled, size.height.toFloat(), MIN_THUMB.toPx())
                if (down.position.x < size.width - TOUCH_WIDTH.toPx() || down.position.y !in thumb.top..thumb.top + thumb.height) {
                    return@awaitEachGesture
                }
                down.consume()
                try {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                        if (change == null) break
                        val target = (start.scrolled + (change.position.y - down.position.y) / thumb.free).coerceIn(0f, 1f)
                        dragged = target
                        val (index, offset) = heights.locate(target * (position ?: start).range, state.layoutInfo.totalItemsCount)
                        state.requestScrollToItem(index, offset)
                        change.consume()
                        if (!change.pressed) break // dopiero teraz: przy szybkim ruchu ostatni odcinek przychodzi z puszczeniem
                    }
                } finally {
                    dragged = null
                }
            }
        },
    ) {
        content()
        position?.let { Bar(state, it, dragged) }
    }
}

@Composable
private fun BoxScope.Bar(state: LazyListState, position: Position, dragged: Float?) {
    val alpha by animateFloatAsState(if (dragged != null || state.isScrollInProgress) 0.75f else 0.35f, label = "scrollbarAlpha")
    val thickness by animateDpAsState(if (dragged != null) 8.dp else 4.dp, label = "scrollbarWidth")
    val density = LocalDensity.current
    val thumb = thumb(position, dragged ?: position.scrolled, state.layoutInfo.viewportSize.height.toFloat(), with(density) { MIN_THUMB.toPx() })
    Box(
        Modifier.align(Alignment.TopEnd).offset { IntOffset(0, thumb.top.roundToInt()) }
            .height(with(density) { thumb.height.toDp() }).padding(end = 2.dp, top = 2.dp, bottom = 2.dp).width(thickness)
            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha), CircleShape),
    )
}
