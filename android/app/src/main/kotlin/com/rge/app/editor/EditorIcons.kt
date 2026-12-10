package com.rge.app.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Crisp, zero-dependency vector IDE icons drawn directly on Compose Canvas.
 */
@Composable
fun IdeMoveIcon(color: Color, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f
        val stroke = w * 0.09f
        val pad = w * 0.14f
        val head = w * 0.14f

        drawLine(color, Offset(cx, pad), Offset(cx, h - pad), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(pad, cy), Offset(w - pad, cy), strokeWidth = stroke, cap = StrokeCap.Round)

        val arrows = Path().apply {
            // Up
            moveTo(cx - head, pad + head)
            lineTo(cx, pad)
            lineTo(cx + head, pad + head)
            // Down
            moveTo(cx - head, h - pad - head)
            lineTo(cx, h - pad)
            lineTo(cx + head, h - pad - head)
            // Left
            moveTo(pad + head, cy - head)
            lineTo(pad, cy)
            lineTo(pad + head, cy + head)
            // Right
            moveTo(w - pad - head, cy - head)
            lineTo(w - pad, cy)
            lineTo(w - pad - head, cy + head)
        }
        drawPath(arrows, color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun IdePanIcon(color: Color, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = w * 0.085f
        val p = Path().apply {
            moveTo(w * 0.25f, h * 0.52f)
            lineTo(w * 0.25f, h * 0.30f)
            lineTo(w * 0.36f, h * 0.30f)
            lineTo(w * 0.36f, h * 0.45f)
            lineTo(w * 0.36f, h * 0.18f)
            lineTo(w * 0.48f, h * 0.18f)
            lineTo(w * 0.48f, h * 0.45f)
            lineTo(w * 0.48f, h * 0.15f)
            lineTo(w * 0.60f, h * 0.15f)
            lineTo(w * 0.60f, h * 0.45f)
            lineTo(w * 0.60f, h * 0.24f)
            lineTo(w * 0.72f, h * 0.24f)
            lineTo(w * 0.72f, h * 0.66f)
            cubicTo(w * 0.72f, h * 0.80f, w * 0.60f, h * 0.86f, w * 0.48f, h * 0.86f)
            cubicTo(w * 0.34f, h * 0.86f, w * 0.25f, h * 0.74f, w * 0.25f, h * 0.58f)
            close()
        }
        drawPath(p, color, style = Stroke(width = s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun IdePlusIcon(color: Color, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = w * 0.10f
        val p = w * 0.22f
        drawLine(color, Offset(w / 2f, p), Offset(w / 2f, h - p), strokeWidth = s, cap = StrokeCap.Round)
        drawLine(color, Offset(p, h / 2f), Offset(w - p, h / 2f), strokeWidth = s, cap = StrokeCap.Round)
    }
}

@Composable
fun IdeDuplicateIcon(color: Color, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = w * 0.09f
        val r = CornerRadius(w * 0.10f, w * 0.10f)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.32f, h * 0.32f),
            size = Size(w * 0.50f, h * 0.50f),
            cornerRadius = r,
            style = Stroke(width = s),
        )
        val back = Path().apply {
            moveTo(w * 0.26f, h * 0.66f)
            lineTo(w * 0.18f, h * 0.66f)
            lineTo(w * 0.18f, h * 0.18f)
            lineTo(w * 0.66f, h * 0.18f)
            lineTo(w * 0.66f, h * 0.26f)
        }
        drawPath(back, color, style = Stroke(width = s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun IdeTrashIcon(color: Color, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = w * 0.09f
        // Lid
        drawLine(color, Offset(w * 0.18f, h * 0.28f), Offset(w * 0.82f, h * 0.28f), strokeWidth = s, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.38f, h * 0.17f), Offset(w * 0.62f, h * 0.17f), strokeWidth = s, cap = StrokeCap.Round)
        // Body
        val body = Path().apply {
            moveTo(w * 0.27f, h * 0.32f)
            lineTo(w * 0.32f, h * 0.82f)
            lineTo(w * 0.68f, h * 0.82f)
            lineTo(w * 0.73f, h * 0.32f)
        }
        drawPath(body, color, style = Stroke(width = s, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(color, Offset(w * 0.43f, h * 0.44f), Offset(w * 0.43f, h * 0.70f), strokeWidth = s * 0.85f, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.57f, h * 0.44f), Offset(w * 0.57f, h * 0.70f), strokeWidth = s * 0.85f, cap = StrokeCap.Round)
    }
}

@Composable
fun IdeCameraResetIcon(color: Color, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = w * 0.09f
        val p = w * 0.18f
        val leg = w * 0.18f
        val corners = Path().apply {
            moveTo(p, p + leg); lineTo(p, p); lineTo(p + leg, p)
            moveTo(w - p - leg, p); lineTo(w - p, p); lineTo(w - p, p + leg)
            moveTo(p, h - p - leg); lineTo(p, h - p); lineTo(p + leg, h - p)
            moveTo(w - p - leg, h - p); lineTo(w - p, h - p); lineTo(w - p, h - p - leg)
        }
        drawPath(corners, color, style = Stroke(width = s, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, radius = w * 0.14f, center = Offset(w / 2f, h / 2f), style = Stroke(width = s))
    }
}

@Composable
fun IdeLayersIcon(color: Color, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = w * 0.09f
        val top = Path().apply {
            moveTo(w * 0.50f, h * 0.14f)
            lineTo(w * 0.86f, h * 0.36f)
            lineTo(w * 0.50f, h * 0.58f)
            lineTo(w * 0.14f, h * 0.36f)
            close()
        }
        drawPath(top, color, style = Stroke(width = s, join = StrokeJoin.Round))
        val mid = Path().apply {
            moveTo(w * 0.18f, h * 0.55f)
            lineTo(w * 0.50f, h * 0.74f)
            lineTo(w * 0.82f, h * 0.55f)
        }
        drawPath(mid, color, style = Stroke(width = s, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val bot = Path().apply {
            moveTo(w * 0.18f, h * 0.71f)
            lineTo(w * 0.50f, h * 0.90f)
            lineTo(w * 0.82f, h * 0.71f)
        }
        drawPath(bot, color, style = Stroke(width = s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun IdeEyeIcon(visible: Boolean, color: Color, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = w * 0.09f
        val eye = Path().apply {
            moveTo(w * 0.10f, h * 0.50f)
            cubicTo(w * 0.30f, h * 0.22f, w * 0.70f, h * 0.22f, w * 0.90f, h * 0.50f)
            cubicTo(w * 0.70f, h * 0.78f, w * 0.30f, h * 0.78f, w * 0.10f, h * 0.50f)
        }
        drawPath(eye, color, style = Stroke(width = s, join = StrokeJoin.Round))
        drawCircle(color, radius = w * 0.13f, center = Offset(w * 0.50f, h * 0.50f), style = Stroke(width = s))
        if (!visible) {
            drawLine(color, Offset(w * 0.18f, h * 0.82f), Offset(w * 0.82f, h * 0.18f), strokeWidth = s, cap = StrokeCap.Round)
        }
    }
}

@Composable
fun IdeSparkleIcon(color: Color, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.48f, h * 0.10f)
            quadraticTo(w * 0.48f, h * 0.48f, w * 0.86f, h * 0.48f)
            quadraticTo(w * 0.48f, h * 0.48f, w * 0.48f, h * 0.86f)
            quadraticTo(w * 0.48f, h * 0.48f, w * 0.10f, h * 0.48f)
            quadraticTo(w * 0.48f, h * 0.48f, w * 0.48f, h * 0.10f)
            close()
        }
        drawPath(p, color)
        val small = Path().apply {
            moveTo(w * 0.80f, h * 0.10f)
            quadraticTo(w * 0.80f, h * 0.22f, w * 0.92f, h * 0.22f)
            quadraticTo(w * 0.80f, h * 0.22f, w * 0.80f, h * 0.34f)
            quadraticTo(w * 0.80f, h * 0.22f, w * 0.68f, h * 0.22f)
            quadraticTo(w * 0.80f, h * 0.22f, w * 0.80f, h * 0.10f)
            close()
        }
        drawPath(small, color)
    }
}
