package com.unishuttle.app.presentation.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import com.unishuttle.app.presentation.ui.theme.UniColors
import androidx.compose.ui.graphics.toArgb

/**
 * Renders the Campus Ink design-system markers to bitmaps for MapLibre
 * symbol layers. Stop markers keep the 20dp Sun circle with a 2dp Ink ring
 * (dashed outer ring when selected); shuttle markers are high-contrast bare
 * Brick badges with a light outer halo ring and heading arrow, rotated on the
 * map via the layer's icon-rotate (no labels, IDs, or vehicle details).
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
        val bodySize = 30 * density
        val haloPadding = 5 * density
        val sizePx = (bodySize + haloPadding * 2).toInt()
        val bitmap = createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val radius = bodySize / 2f

        // Soft dark outer contrast ring so the badge separates from light maps.
        canvas.drawCircle(
            cx,
            cy,
            radius + 3 * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UniColors.Ink.toArgb() },
        )
        // Bright Canvas halo ring so the shuttle pops immediately on dark maps.
        canvas.drawCircle(
            cx,
            cy,
            radius + 2 * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UniColors.Canvas.toArgb() },
        )
        // Solid Brick core badge.
        canvas.drawCircle(
            cx,
            cy,
            radius - 0.5f * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UniColors.Brick.toArgb() },
        )

        // Crisp directional arrow pointing north (rotated on-map by icon-rotate).
        val half = 7 * density
        val arrow = android.graphics.Path().apply {
            moveTo(cx, cy - half)
            lineTo(cx + half * 0.85f, cy + half * 0.7f)
            lineTo(cx, cy + half * 0.2f)
            lineTo(cx - half * 0.85f, cy + half * 0.7f)
            close()
        }
        canvas.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UniColors.Canvas.toArgb() })
        return bitmap
    }
}
