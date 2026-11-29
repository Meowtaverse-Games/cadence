package com.meowtaversegames.cadence

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore

data class QuickLaunchTarget(val packageName: String, val intent: Intent)

class QuickLaunchResolver(private val packages: PackageManager, private val ownPackage: String) {
    fun resolve(): Map<QuickLaunchKind, QuickLaunchTarget> = buildMap {
        browser()?.let { put(QuickLaunchKind.BROWSER, it) }
        resolveActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))?.let { put(QuickLaunchKind.CAMERA, it) }
    }

    private fun browser(): QuickLaunchTarget? {
        resolveActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER))?.let { return it }
        // Resolve only; never launch this URL. A chooser is not a default browser.
        val web = resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))) ?: return null
        val launch = try { packages.getLaunchIntentForPackage(web.packageName) } catch (_: RuntimeException) { null }
        return launch?.let(::resolveActivity)?.takeIf { it.packageName == web.packageName }
    }

    @Suppress("DEPRECATION")
    private fun resolveActivity(intent: Intent): QuickLaunchTarget? = try {
        val activity = packages.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        if (activity == null || !activity.enabled || !activity.exported ||
            activity.packageName == ownPackage || activity.packageName == "android" ||
            activity.name.endsWith("ResolverActivity") || activity.name.endsWith("ChooserActivity")) null
        else {
            val component = ComponentName(activity.packageName, activity.name)
            // Resolver activities from OEM packages must not become launch targets either.
            val concrete = packages.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .any { it.activityInfo?.let { info -> ComponentName(info.packageName, info.name) == component } == true }
            if (!concrete) null else QuickLaunchTarget(activity.packageName,
                explicitQuickLaunchIntent(intent, component))
        }
    } catch (_: RuntimeException) { null }
}

/** Keep the outer MAIN/LAUNCHER identity so a browser's existing task can be reused. */
internal fun explicitQuickLaunchIntent(source: Intent, component: ComponentName): Intent = Intent(source).apply {
    selector = null
    this.component = component
    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
