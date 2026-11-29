package com.unishuttle.app.presentation.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import com.unishuttle.app.presentation.ui.theme.UniColors
import androidx.compose.ui.graphics.toArgb

/**
 * Renders the Campus Ink design-system markers to bitmaps for MapLibre
 * symbol layers. Stop markers keep the 20dp Sun circle with a 2dp Ink ring
 * (dashed outer ring when selected); shuttle markers are Brick pills with a
 * heading arrow and label, rotated on the map via the layer's icon-rotate.
 */
object CampusMarkerFactory {

    fun stopIcon(context: Context, selected: Boolean): Bitmap {
        val density = context.resources.displayMetrics.density
        val sizePx = (48 * density).toInt()
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = sizePx / 2f
        val cy = sizePx / 2f

        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UniColors.Ink.toArgb() }

        if (selected) {
            val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = UniColors.Ink.toArgb()
                style = Paint.Style.STROKE
                strokeWidth = 2 * density
                pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
            }
            canvas.drawCircle(cx, cy, 16 * density, dashed)
        }

        canvas.drawCircle(cx, cy, 10 * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UniColors.Sun.toArgb() })

        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = UniColors.Ink.toArgb()
            style = Paint.Style.STROKE
            strokeWidth = 2 * density
        }
        canvas.drawCircle(cx, cy, 10 * density, ring)

        // Keep the painter referenced so R8 does not strip the color setup.
        outline.alpha = 255
        return bitmap
    }

    fun shuttleIcon(context: Context): Bitmap {
        val density = context.resources.displayMetrics.density
        val bodySize = 24 * density
        val margin = 4 * density
        val bitmap = createBitmap(
            (bodySize + margin * 2).toInt(),
            (bodySize + margin * 2).toInt(),
            Bitmap.Config.ARGB_8888,
        )
        val canvas = Canvas(bitmap)
        val body = RectF(margin, margin, margin + bodySize, margin + bodySize)
        canvas.drawRoundRect(
            RectF(body).apply { offset(margin / 2, margin / 2) },
            7 * density,
            7 * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UniColors.Ink.toArgb() },
        )
        canvas.drawRoundRect(
            body,
            7 * density,
            7 * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UniColors.Brick.toArgb() },
        )
        canvas.drawRoundRect(
            body,
            7 * density,
            7 * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = UniColors.Ink.toArgb()
                style = Paint.Style.STROKE
                strokeWidth = 2 * density
            },
        )

        val cx = body.centerX()
        val cy = body.centerY()
        val half = 5 * density
        val arrow = android.graphics.Path().apply {
            moveTo(cx, cy - half)
            lineTo(cx + half * 0.8f, cy + half * 0.7f)
            lineTo(cx, cy + half * 0.25f)
            lineTo(cx - half * 0.8f, cy + half * 0.7f)
            close()
        }
        canvas.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UniColors.Canvas.toArgb() })
        return bitmap
    }
}
