package io.github.d3tal.luxin.dialogskip.diagnostics

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import android.view.WindowManager

data class ScreenMetrics(
    val width: Int,
    val height: Int,
    val rotation: Int,
    val density: Float,
    val source: String,
    val safeInsetLeft: Int = 0,
    val safeInsetRight: Int = 0,
) {
    val isLandscape: Boolean get() = width > height

    val aspectRatio: Float get() = width.toFloat() / height.coerceAtLeast(1).toFloat()

    val safeInsetLeftPercent: Float get() = safeInsetLeft.toFloat() / width.coerceAtLeast(1).toFloat()
    val safeInsetRightPercent: Float get() = safeInsetRight.toFloat() / width.coerceAtLeast(1).toFloat()

    val rotationDegrees: Int
        get() = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }

    fun toTapPoint(xPercent: Float, yPercent: Float): Pair<Float, Float> {
        val safeW = width.coerceAtLeast(2)
        val safeH = height.coerceAtLeast(2)
        val x = (safeW * xPercent.coerceIn(0.02f, 0.98f)).coerceIn(1f, (safeW - 1).toFloat())
        val y = (safeH * yPercent.coerceIn(0.02f, 0.98f)).coerceIn(1f, (safeH - 1).toFloat())
        return x to y
    }

    fun summary(): String =
        "${width}x${height} rot=${rotationDegrees}° inset=(${safeInsetLeft},${safeInsetRight}) src=$source"
}

/**
 * Resolves full physical screen dimensions and display cutout insets in the current orientation.
 * Avoids stale portrait Service.resources.displayMetrics when games run in landscape.
 */
object ScreenMetricsHelper {

    fun getScreenMetrics(context: Context): ScreenMetrics {
        val dm = context.getSystemService(DisplayManager::class.java)
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        val density = context.resources.displayMetrics.density

        if (display != null) {
            val rotation = display.rotation
            try {
                val displayContext = context.createDisplayContext(display)
                val wm = displayContext.getSystemService(WindowManager::class.java)
                val metrics = wm?.maximumWindowMetrics
                val bounds = metrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    val cutout = runCatching { metrics.windowInsets.displayCutout }.getOrNull()
                    return ScreenMetrics(
                        width = bounds.width(),
                        height = bounds.height(),
                        rotation = rotation,
                        density = displayContext.resources.displayMetrics.density,
                        source = "maxWindowMetrics",
                        safeInsetLeft = cutout?.safeInsetLeft ?: 0,
                        safeInsetRight = cutout?.safeInsetRight ?: 0,
                    )
                }
            } catch (_: Throwable) {
                // Fall back to WindowManager or Display.mode below.
            }

            try {
                val wm = context.getSystemService(WindowManager::class.java)
                val metrics = wm?.maximumWindowMetrics
                val bounds = metrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    val cutout = runCatching { metrics.windowInsets.displayCutout }.getOrNull()
                    return ScreenMetrics(
                        width = bounds.width(),
                        height = bounds.height(),
                        rotation = rotation,
                        density = density,
                        source = "wmMaxMetrics",
                        safeInsetLeft = cutout?.safeInsetLeft ?: 0,
                        safeInsetRight = cutout?.safeInsetRight ?: 0,
                    )
                }
            } catch (_: Throwable) {
                // Fall back to Display.mode below.
            }

            val mode = display.mode
            if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
                val swap = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
                val w = if (swap) mode.physicalHeight else mode.physicalWidth
                val h = if (swap) mode.physicalWidth else mode.physicalHeight
                return ScreenMetrics(
                    width = w,
                    height = h,
                    rotation = rotation,
                    density = density,
                    source = "displayMode",
                )
            }
        }

        val resDm = context.resources.displayMetrics
        return ScreenMetrics(
            width = resDm.widthPixels.coerceAtLeast(1),
            height = resDm.heightPixels.coerceAtLeast(1),
            rotation = Surface.ROTATION_0,
            density = resDm.density,
            source = "resourcesFallback",
        )
    }
}
