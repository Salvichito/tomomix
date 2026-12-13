package com.fluorescente.tomomix.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.flow.map

/**
 * The fold's bounds in window pixels while a foldable is half open
 * (propped up like a laptop, or held like a book), else null. Flat or
 * closed there is no half-open fold, so pages keep their usual layout.
 * iOS reads the same thing from its fold region (PlayPageStack).
 */
@Composable
fun rememberHalfOpenFold(): android.graphics.Rect? {
    val activity = LocalContext.current.findActivity() ?: return null
    val flow = remember(activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).map { info ->
            info.displayFeatures.filterIsInstance<FoldingFeature>()
                .firstOrNull { it.state == FoldingFeature.State.HALF_OPENED }?.bounds
        }
    }
    val fold by flow.collectAsState(initial = null)
    return fold
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Where a half-open fold crosses a page, in the page's own space: the
 * page's first part ends at [firstEnd] (top or left, for the screen), the
 * fold itself is [gap] thick, then the second part (bottom or right, for
 * the logo, name and buttons) is [second] long. [band] is kept clear at
 * the top for the floating Settings / ⋯ bar.
 */
class FoldHalves(val across: Boolean, val firstEnd: Dp, val gap: Dp, val second: Dp, val band: Dp, val width: Dp, val height: Dp) {
    /** The screen's half, without the top band. */
    val firstWidth: Dp get() = if (across) width else firstEnd
    val firstHeight: Dp get() = if (across) firstEnd - band else height - band
    /** The buttons' half. */
    val secondWidth: Dp get() = if (across) width else second
    val secondHeight: Dp get() = if (across) second else height - band
}

/**
 * The fold in a page at [pos] (window pixels) that is [width] x [height],
 * or null when there is none or it doesn't run across the middle of the
 * page (near an edge one half would be too small to use).
 */
fun foldHalves(fold: android.graphics.Rect?, pos: Offset?, density: Density, width: Dp, height: Dp, band: Dp): FoldHalves? {
    if (fold == null || pos == null) return null
    with(density) {
        val l = (fold.left - pos.x).toDp()
        val t = (fold.top - pos.y).toDp()
        val r = (fold.right - pos.x).toDp()
        val b = (fold.bottom - pos.y).toDp()
        return if (fold.width() >= fold.height()) {
            val mid = (t + b) / 2
            if (mid < height * 0.25f || mid > height * 0.75f) null
            else FoldHalves(true, t, b - t, height - b, band, width, height)
        } else {
            val mid = (l + r) / 2
            if (mid < width * 0.25f || mid > width * 0.75f) null
            else FoldHalves(false, l, r - l, width - r, band, width, height)
        }
    }
}

