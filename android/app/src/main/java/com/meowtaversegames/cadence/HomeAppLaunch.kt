package com.meowtaversegames.cadence

enum class HomeLaunchResult { IGNORED, FAILED, STARTED }

/** Shared by rows and quick buttons. Android launch and limit bookkeeping have separate failure boundaries. */
fun launchHomeApp(packageName: String, blocked: Boolean, targets: Set<String>, noticeVisible: Boolean,
    launch: () -> Unit, started: (String) -> Unit): HomeLaunchResult {
    if (noticeVisible || (blocked && packageName in targets)) return HomeLaunchResult.IGNORED
    try { launch() }
    catch (_: RuntimeException) { return HomeLaunchResult.FAILED }
    // Also called for packages with no limit, so a successful launch replaces the previous count.
    started(packageName)
    return HomeLaunchResult.STARTED
}
