package com.unishuttle.app.presentation.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import com.unishuttle.app.presentation.ui.theme.UniColors
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/**
 * Renders the Campus Ink design-system markers to bitmaps for MapLibre
 * symbol layers. Stop markers keep the 20dp Sun circle with a 2dp Ink ring
 * (dashed outer ring when selected); shuttle markers are currently a large,
 * high-visibility light blue dot with white and Ink contrast rings (no labels,
 * plates, IDs, or vehicle details).
 */
object CampusMarkerFactory {

    private val SHUTTLE_DOT_LIGHT_BLUE = Color(0xFF4FC3F7)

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
        val sizePx = (48 * density).toInt()
        val bitmap = createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = sizePx / 2f
        val cy = sizePx / 2f

        // Dark outer ring so the large dot stays crisp against light map tiles.
        canvas.drawCircle(
            cx,
            cy,
            20f * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UniColors.Ink.toArgb() },
        )
        // Bright white inner ring so the dot pops against dark maps and roads.
        canvas.drawCircle(
            cx,
            cy,
            18f * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UniColors.Surface.toArgb() },
        )
        // Large vivid light blue dot (noticeably bigger than the 20dp yellow stop dot).
        canvas.drawCircle(
            cx,
            cy,
            15.5f * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SHUTTLE_DOT_LIGHT_BLUE.toArgb() },
        )
        return bitmap
    }
}
