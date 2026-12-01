package io.github.gaong5247.katago

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.min
import kotlin.math.roundToInt

private const val COORDINATES = "ABCDEFGHJKLMNOPQRST"

@Composable
fun GoBoard(
    board: GameBoard,
    evaluation: Evaluation?,
    showNumbers: Boolean,
    confirm: Boolean,
    scoreMarking: Boolean,
    dead: Set<Int>,
    onPlay: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var scale by remember(board.size) { mutableFloatStateOf(1f) }
    var pan by remember(board.size) { mutableStateOf(Offset.Zero) }
    var selected by remember(board.size, board.turn, scoreMarking) { mutableIntStateOf(-1) }
    var drag by remember(board.size, board.turn) { mutableIntStateOf(-1) }
    val play by rememberUpdatedState(onPlay)
    val labels = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    Canvas(
        modifier.aspectRatio(1f)
            .semantics { contentDescription = "${board.size} by ${board.size} Go board, turn ${board.turn}, ${board.next} to play" }
            .pointerInput(board.size, board.turn, confirm, scoreMarking) {
                val margin = size.width * 0.064f
                val cell = (size.width - 2 * margin) / (board.size - 1)
                val center = Offset(size.width / 2f, size.height / 2f)
                fun point(position: Offset): Int {
                    val unscaled = center + (position - pan - center) / scale
                    val column = ((unscaled.x - margin) / cell).roundToInt()
                    val row = ((unscaled.y - margin) / cell).roundToInt()
                    return if (column in 0 until board.size && row in 0 until board.size) row * board.size + column else -1
                }
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var multiTouch = false
                    do {
                        val event = awaitPointerEvent()
                        val count = event.changes.count { it.pressed }
                        if (count >= 2) {
                            val previous = scale
                            val next = (scale * event.calculateZoom()).coerceIn(1f, 2.8f)
                            val focus = event.calculateCentroid()
                            if (focus.x.isFinite() && focus.y.isFinite()) {
                                val vector = focus - center - pan
                                val changed = pan + event.calculatePan() + vector * (1 - next / previous)
                                val limit = (next - 1) * size.width / 2
                                pan = Offset(changed.x.coerceIn(-limit, limit), changed.y.coerceIn(-limit, limit))
                            }
                            scale = next
                            drag = -1
                            multiTouch = true
                            event.changes.forEach { it.consume() }
                        } else if (!multiTouch) {
                            val change = event.changes.first()
                            val p = point(change.position)
                            if (change.pressed) drag = p
                            else if (p >= 0) {
                                if (!confirm || selected == p || scoreMarking) {
                                    selected = -1
                                    play(p)
                                } else selected = p
                                change.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    drag = -1
                }
            },
    ) {
        val width = min(size.width, size.height)
        val margin = width * 0.064f
        val cell = (width - 2 * margin) / (board.size - 1)
        val ink = Color(0xff47301b)
        val wood = Brush.linearGradient(listOf(Color(0xffe8bd7d), Color(0xffc78e51), Color(0xffedba75)))
        drawRect(brush = wood)
        // Fine lines reinforce the woodgrain without disturbing stone legibility.
        for (line in 0 until 62) {
            val y = width * line / 61
            drawLine(ink.copy(alpha = if (line % 5 == 0) 0.08f else 0.032f),
                Offset(0f, y), Offset(width, y + width * 0.015f), 0.7f)
        }

        fun transformed(x: Float, y: Float): Offset =
            center + (Offset(x, y) - center) * scale + pan

        val radius = cell * 0.454f * scale
        val gridStart = transformed(margin, margin)
        val gridEnd = transformed(width - margin, width - margin)
        for (index in 0 until board.size) {
            val p = transformed(margin + cell * index, margin + cell * index)
            drawLine(ink, Offset(gridStart.x, p.y), Offset(gridEnd.x, p.y), 1.05f * scale)
            drawLine(ink, Offset(p.x, gridStart.y), Offset(p.x, gridEnd.y), 1.05f * scale)
        }

        val stars = if (board.size == 9) {
            listOf(2 to 2, 6 to 2, 4 to 4, 2 to 6, 6 to 6)
        } else {
            val indices = listOf(3, board.size / 2, board.size - 4)
            indices.flatMap { x -> indices.map { y -> x to y } }
        }
        for ((x, y) in stars) drawCircle(ink, cell * 0.11f * scale,
            transformed(margin + x * cell, margin + y * cell))

        labels.color = 0xff543921.toInt()
        labels.textSize = width * 0.021f * scale
        val canvas = drawContext.canvas.nativeCanvas
        for (index in 0 until board.size) {
            val x = margin + index * cell
            val top = transformed(x, margin * 0.52f)
            val bottom = transformed(x, width - margin * 0.30f)
            val left = transformed(margin * 0.38f, x + width * 0.007f)
            val right = transformed(width - margin * 0.34f, x + width * 0.007f)
            val row = (board.size - index).toString()
            canvas.drawText(COORDINATES[index].toString(), top.x, top.y, labels)
            canvas.drawText(COORDINATES[index].toString(), bottom.x, bottom.y, labels)
            canvas.drawText(row, left.x, left.y, labels)
            canvas.drawText(row, right.x, right.y, labels)
        }

        fun location(point: Int) = transformed(margin + cell * (point % board.size), margin + cell * (point / board.size))
        for (point in board.stones.indices) {
            val owner = evaluation?.ownership?.getOrNull(point) ?: 0.0
            if (owner != 0.0) {
                val p = location(point)
                val color = if (owner > 0) Color.White else Color.Black
                drawRect(color.copy(alpha = (kotlin.math.abs(owner) * 0.32).toFloat()),
                    p - Offset(radius, radius), Size(radius * 2, radius * 2))
            }
            val stone = board.stones[point]
            if (stone == 0) continue
            val p = location(point)
            val alpha = if (point in dead) 0.38f else 1f
            val colors = if (stone == 1) listOf(Color(0xff595959), Color(0xff141414), Color(0xff080808))
                else listOf(Color.White, Color(0xfff2eee6), Color(0xffc4bdae))
            drawCircle(Color.Black.copy(alpha = 0.22f * alpha), radius, p + Offset(0f, radius * 0.15f))
            drawCircle(Brush.radialGradient(colors, p - Offset(radius * 0.3f, radius * 0.35f), radius * 1.5f),
                radius, p, alpha)
            val move = board.numbers[point]
            if (showNumbers && move > 0) {
                labels.color = if (stone == 1) android.graphics.Color.WHITE else android.graphics.Color.BLACK
                labels.textSize = radius * 0.93f
                canvas.drawText(move.toString(), p.x, p.y + labels.textSize * 0.32f, labels)
            }
            if (point == board.last) drawCircle(
                if (stone == 1) Color(0xffe8ba7d) else Color(0xff7e451e),
                radius * 0.62f, p, style = Stroke(radius * 0.12f))
        }

        evaluation?.candidates?.take(5)?.forEachIndexed { index, item ->
            if (item.point !in board.stones.indices || board.stones[item.point] != 0) return@forEachIndexed
            val p = location(item.point)
            val colors = listOf(Color(0xff0e7665), Color(0xff2874a0), Color(0xff6a4e88),
                Color(0xff8b5147), Color(0xff715e2f))
            drawCircle(colors[index].copy(alpha = 0.88f), radius * 0.61f, p)
            labels.color = android.graphics.Color.WHITE
            labels.textSize = radius * 0.83f
            canvas.drawText((index + 1).toString(), p.x, p.y + labels.textSize * 0.33f, labels)
        }

        val preview = if (drag >= 0) drag else selected
        if (preview in board.stones.indices && board.stones[preview] == 0 && !board.finished) {
            drawCircle((if (board.next == "B") Color.Black else Color.White).copy(alpha = 0.54f), radius, location(preview))
        }
    }
}

@Composable
fun EvaluationChart(data: Map<Int, Evaluation>, score: Boolean, modifier: Modifier = Modifier) {
    val values = data.toSortedMap().entries.toList()
    val chartColor = androidx.compose.material3.MaterialTheme.colorScheme.primary
    val baseline = androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier) {
        drawLine(baseline, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1f)
        if (values.size < 2) return@Canvas
        val last = values.last().key.coerceAtLeast(1)
        val span = values.maxOf { kotlin.math.abs(it.value.whiteScore) }.coerceAtLeast(1.0)
        fun point(entry: Map.Entry<Int, Evaluation>): Offset {
            val rate = if (score) (entry.value.whiteScore / span + 1) / 2 else entry.value.whiteWin
            return Offset(size.width * entry.key / last, (size.height * (1 - rate)).toFloat())
        }
        values.zipWithNext().forEach { (from, to) -> drawLine(chartColor, point(from), point(to), 3f) }
    }
}
