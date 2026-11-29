package com.meowtaversegames.cadence

import kotlin.math.PI
import kotlin.math.sin

enum class QuickLaunchKind(val label: String) {
    CAMERA("カメラを開く"), BROWSER("ブラウザを開く")
}

fun quickLaunchVisible(packageName: String?, searchFocused: Boolean, searching: Boolean,
    imeVisible: Boolean, blocked: Boolean, targets: Set<String>): Boolean =
    packageName != null && !searchFocused && !searching && !imeVisible && !(blocked && packageName in targets)

data class QuickLaunchMotion(val offsetDp: Float, val haloAlpha: Float)

/** One clock for both orbs; opposite phases remain synchronized after visibility changes. */
fun quickLaunchMotion(elapsedMillis: Float, kind: QuickLaunchKind, frozen: Boolean): QuickLaunchMotion {
    if (frozen) return QuickLaunchMotion(0f, QuickLaunchStyle.haloMidAlpha)
    val phase = if (kind == QuickLaunchKind.CAMERA) 0.0 else PI
    return QuickLaunchMotion(
        (QuickLaunchStyle.driftDp * sin(elapsedMillis / QuickLaunchStyle.driftPeriodMillis * 2 * PI + phase)).toFloat(),
        QuickLaunchStyle.haloMidAlpha + (QuickLaunchStyle.haloMaxAlpha - QuickLaunchStyle.haloMidAlpha) *
            sin(elapsedMillis / QuickLaunchStyle.haloPeriodMillis * 2 * PI).toFloat())
}

fun quickLaunchReservedDp(count: Int): Int = if (count == 0) 0 else
    count * QuickLaunchStyle.diameterDp + (count - 1) * QuickLaunchStyle.gapDp +
        2 * (QuickLaunchStyle.haloExtentDp + QuickLaunchStyle.driftDp)
