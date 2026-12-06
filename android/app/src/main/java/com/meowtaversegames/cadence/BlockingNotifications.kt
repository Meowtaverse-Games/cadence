package com.meowtaversegames.cadence

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock

object BlockingNotifications {
    const val ID = 1
    private const val CHANNEL = "blocking"

    private var channelCreated = false
    private var lastContent: Content? = null
    private var lastCheckedContent: Content? = null
    private var lastPresenceCheck: Long? = null
    private var channelEnabled = true
    private data class Content(val title: String, val warnings: String)

    private fun content(runtime: BlockingRuntime): Content {
        val warnings = buildList {
            if (runtime.readFailed) add("設定を読み込めません")
            if (runtime.startFailed) add("ブロックを始められませんでした")
            if (!runtime.permissionState.usage) add("使用状況へのアクセスを許可してください")
            if (!runtime.permissionState.exact) add("正確なアラームが使えません。境目が遅れることがあります")
            if (runtime.launchFailed) add("ブロック画面を出せませんでした。重ねて表示と端末独自の背景表示の設定を確認してください")
            if (runtime.blockWindow.resumed && runtime.blockWindow.multiWindow) add("分割画面を閉じてください")
        }.joinToString("\n")
        val end = runtime.decision?.end
        val title = if (runtime.startFailed) "ブロックを始められませんでした"
            else if (end != null) runtime.blockingText().let {
                listOfNotNull(it.notificationTitle, it.notificationDetail).joinToString("\n")
            } else "設定を読み込めません"
        return Content(title, warnings)
    }

    fun build(context: Context, runtime: BlockingRuntime): Notification = build(context, content(runtime))

    private fun build(context: Context, content: Content): Notification {
        if (!channelCreated) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "集中時間", NotificationManager.IMPORTANCE_LOW),
            )
            channelCreated = true
        }
        val settings = PendingIntent.getActivity(context, 0,
            Intent(context, SettingsActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(content.title.lineSequence().first())
            .setContentText(content.warnings.ifEmpty { content.title.substringAfter('\n', "タップして設定を開く") })
            .setStyle(Notification.BigTextStyle().bigText(listOf(content.title, content.warnings)
                .filter { it.isNotEmpty() }.joinToString("\n")))
            .setContentIntent(settings).setOngoing(true).setOnlyAlertOnce(true).build()
    }

    fun show(context: Context, runtime: BlockingRuntime) {
        if (!runtime.shouldShowNotification || !runtime.permissionState.notifications) return
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val next = content(runtime)
        val now = SystemClock.elapsedRealtime()
        val due = notificationCheckDue(lastPresenceCheck, now)
        if (!due && next == lastCheckedContent) return
        lastCheckedContent = next
        val manager = context.getSystemService(NotificationManager::class.java)
        if (due) {
            lastPresenceCheck = now
            channelEnabled = manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }
        // Remember a disabled channel, including when content changes, until the next periodic check.
        if (!channelEnabled) return
        if (next != lastContent || (due && manager.activeNotifications.none { it.id == ID })) {
            manager.notify(ID, build(context, next))
            lastContent = next
        }
    }

    // startForeground always publishes; the first presence/channel check is five seconds later.
    fun foregroundPublished(runtime: BlockingRuntime) {
        lastContent = content(runtime)
        lastCheckedContent = lastContent
        lastPresenceCheck = SystemClock.elapsedRealtime()
        channelEnabled = true
    }
    fun foregroundRemoved() {
        lastContent = null
        lastCheckedContent = null
        lastPresenceCheck = null
        channelEnabled = true
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(ID)
        foregroundRemoved()
    }
}
