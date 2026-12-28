package me.shedaniel.nicochannel.feature.player

import android.graphics.Color
import android.graphics.Typeface
import androidx.compose.ui.unit.dp
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.sp

@Composable
fun DanmakuOverlay(
    comments: List<DanmakuComment>,
    settings: DanmakuSettings,
    positionMs: () -> Long,
    modifier: Modifier = Modifier,
) {
    if (!settings.enabled) return
    var previous by remember { mutableStateOf(emptyList<DanmakuComment>()) }
    var current by remember { mutableStateOf(DanmakuEngine()) }
    val clock by rememberUpdatedState(positionMs)
    var time by remember { mutableLongStateOf(0) }
    LaunchedEffect(comments) {
        if (comments.size >= previous.size && comments.subList(0, previous.size) == previous) {
            for (index in previous.size until comments.size) current.append(comments[index])
        } else current = DanmakuEngine(comments)
        previous = comments
    }
    LaunchedEffect(Unit) {
        while (true) withFrameNanos { time = clock() }
    }
    val paint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
    }
    Canvas(modifier) {
        // Observe timeline changes even while the playback clock is paused.
        if (previous.isEmpty()) return@Canvas
        val canvas = drawContext.canvas.nativeCanvas
        val fontSize = (size.height / 12.5f).coerceIn(15.sp.toPx(), 28.sp.toPx())
        val glyphs = current.frame(time, size.width, size.height, fontSize, settings) { text, font ->
            paint.textSize = font
            paint.measureText(text)
        }
        for (g in glyphs) {
            paint.textSize = g.textSize
            val baseline = g.y - (paint.ascent() + paint.descent()) / 2
            val alpha = (255 * g.opacity).toInt()
            paint.style = Paint.Style.STROKE
            if (g.highlighted) {
                paint.color = Color.rgb(255, 224, 102)
                paint.alpha = alpha
                paint.strokeWidth = 2.dp.toPx()
                val pad = g.textSize * .12f
                canvas.drawRoundRect(g.x - pad, g.y - g.textSize * .55f,
                    g.x + g.width + pad, g.y + g.textSize * .55f, pad, pad, paint)
            }
            paint.strokeWidth = g.textSize * .16f
            paint.setShadowLayer(g.textSize * .1f, 2f, 2f, Color.argb((alpha * .75f).toInt(), 0, 0, 0))
            paint.color = Color.BLACK
            paint.alpha = alpha
            canvas.drawText(g.comment.message, g.x, baseline, paint)
            paint.clearShadowLayer()
            paint.style = Paint.Style.FILL
            paint.color = runCatching { Color.parseColor(g.comment.colorHex) }.getOrDefault(Color.WHITE)
            paint.alpha = alpha
            canvas.drawText(g.comment.message, g.x, baseline, paint)
        }
    }
}
