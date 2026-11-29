package com.meowtaversegames.cadence

import android.Manifest
import android.app.*
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import java.util.UUID
import java.util.concurrent.Executors

/** All state transitions run on main. Only the one-shot usage query runs on a worker. */
class AppLimitController private constructor(private val context: Context) {
    private val store = LocalStore(context)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var sessionRevision = 0L
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "cadence-app-limit") }

    /** Call only after a successful home launch, from any future home launch path. */
    fun started(packageName: String) {
        try {
            if (!clearSession()) return
            dismiss()
            val session = startAppLimit(packageName, store.appLimits.read(), Permissions.protectedPackages(context),
                System.currentTimeMillis()) ?: return
            store.appLimitSession.save(session)
            schedule(DEADLINE, session.deadline)
            store.log("app_limit_started package=$packageName deadline=${session.deadline}")
        } catch (_: Exception) {
            clearSession()
            store.log("app_limit_start_failed")
        }
    }

    private fun clearSession(): Boolean {
        sessionRevision++
        return try {
            alarms.cancel(pending(DEADLINE))
            store.appLimitSession.save(null)
            true
        }
        catch (_: Exception) { store.log("app_limit_clear_failed"); false }
    }

    fun reset() { clearSession(); dismiss() }

    fun packageRemoved(packageName: String) {
        if (store.appLimitSession.read().value?.packageName == packageName) clearSession()
        if (store.readAppLimitDelivery()?.session?.packageName == packageName) dismiss()
        val limits = store.appLimits.read()
        if (!limits.failed && packageName in limits.value.orEmpty()) {
            try { store.appLimits.save(limits.value.orEmpty() - packageName) }
            catch (_: Exception) { store.log("app_limits_remove_failed") }
        }
    }

    /** Return the persisted notice even after process death; extras never supply untrusted text. */
    fun homeResumed(): AppLimitDelivery? {
        clearSession()
        var delivery = noticeForHome() ?: return null
        if (delivery.acknowledgedAt == null) {
            delivery = delivery.copy(acknowledgedAt = System.currentTimeMillis())
            saveDelivery(delivery)
            checkDelivery()
        }
        return store.readAppLimitDelivery()
    }

    fun noticeForHome(): AppLimitDelivery? {
        val delivery = store.readAppLimitDelivery() ?: return null
        if (appLimitNoticeValid(delivery, System.currentTimeMillis())) return delivery
        dismiss()
        return null
    }

    fun dismiss() {
        alarms.cancel(pending(VERIFY))
        saveDelivery(null)
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    fun isNoticeIntent(intent: Intent): Boolean = intent.getStringExtra(NOTICE_TOKEN)?.let {
        it == store.readAppLimitDelivery()?.token
    } == true

    fun screenReady(): Boolean = context.getSystemService(PowerManager::class.java).isInteractive &&
        !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    fun deadline(finished: () -> Unit) {
        val session = store.appLimitSession.read().value
        if (session == null) { clearSession(); finished(); return }
        val now = System.currentTimeMillis()
        if (now < session.deadline) {
            schedule(DEADLINE, session.deadline)
            finished()
            return
        }
        if (!Permissions.usage(context)) {
            store.log("app_limit_usage_denied")
            clearSession(); finished(); return
        }
        val interactive = context.getSystemService(PowerManager::class.java).isInteractive
        val locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val queryRevision = sessionRevision
        worker.execute {
            val events = try {
                readEvents(context.getSystemService(UsageStatsManager::class.java),
                    (session.startedAt - 10_000).coerceAtLeast(0), now)
            } catch (_: RuntimeException) { null }
            handler.post {
                try {
                    // HOME, removal, or another launch while the query ran invalidates this result.
                    if (sessionRevision == queryRevision && store.appLimitSession.read().value == session) {
                        val decision = decideAppLimit(session, events, interactive, locked, now, context.packageName)
                        if (events == null) store.log("app_limit_events_unavailable")
                        val limits = store.appLimits.read()
                        if (!Permissions.usage(context)) store.log("app_limit_usage_denied")
                        val allowed = !limits.failed && session.packageName !in Permissions.protectedPackages(context) &&
                            Permissions.usage(context)
                        if (clearSession() && allowed && decision == AppLimitDecision.NOTICE) deliver(session, !interactive || locked)
                    }
                } catch (_: Exception) { store.log("app_limit_deadline_failed") }
                finally { finished() }
            }
        }
    }

    private fun deliver(session: AppLimitSession, waitingForUnlock: Boolean) {
        val delivery = AppLimitDelivery(UUID.randomUUID().toString(), session, System.currentTimeMillis(),
            waitingForUnlock = waitingForUnlock)
        if (!appLimitNoticeValid(delivery, System.currentTimeMillis())) return
        if (!saveDelivery(delivery)) return
        // A separate alarm survives process death; the handler also avoids idle-alarm throttling
        // delaying the check when this process is still running. Both are idempotent.
        schedule(VERIFY, delivery.requestedAt + 3_000)
        handler.postDelayed({ checkDelivery() }, 3_000)
        try { context.startActivity(homeIntent(delivery)) }
        catch (_: RuntimeException) { store.log("app_limit_home_start_denied") }
        store.log("app_limit_notice package=${session.packageName}")
    }

    fun checkDelivery() {
        val delivery = noticeForHome() ?: return
        if (delivery.checked) return
        val now = System.currentTimeMillis()
        if (now < delivery.requestedAt + 3_000) {
            schedule(VERIFY, delivery.requestedAt + 3_000)
            return
        }
        // Mark before notifying, so a delayed duplicate alarm cannot repeat delivery.
        val checked = delivery.copy(checked = true)
        if (!saveDelivery(checked)) return
        alarms.cancel(pending(VERIFY))
        if (appLimitDeliveryFailed(delivery, now)) {
            store.log("app_limit_home_not_resumed")
            // Clear the card before switching to notification, even if notification permission is absent.
            if (!appLimitNoticeValid(checked, now)) saveDelivery(null)
            notifyFallback(delivery)
        }
    }

    private fun saveDelivery(delivery: AppLimitDelivery?): Boolean = try {
        store.saveAppLimitDelivery(delivery); true
    } catch (_: Exception) { store.log("app_limit_delivery_write_failed"); false }

    fun label(packageName: String): String = try {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(packageName, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) { packageName }

    fun body(session: AppLimitSession) = "${label(session.packageName)}を開いてから ${session.minutes} 分たちました"

    private fun homeIntent(delivery: AppLimitDelivery) = Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .putExtra(NOTICE_TOKEN, delivery.token)

    private fun notifyFallback(delivery: AppLimitDelivery) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        manager.createNotificationChannel(NotificationChannel("app-limits", "使う時間の区切り", NotificationManager.IMPORTANCE_DEFAULT))
        val home = PendingIntent.getActivity(context, NOTIFICATION_ID, homeIntent(delivery),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try {
            manager.notify(NOTIFICATION_ID, Notification.Builder(context, "app-limits")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setContentTitle(APP_LIMIT_TITLE)
                .setContentText(body(delivery.session)).setStyle(Notification.BigTextStyle().bigText(body(delivery.session)))
                .setContentIntent(home).setAutoCancel(true).build())
        } catch (_: SecurityException) { store.log("app_limit_notification_denied") }
    }

    // Component + action + request code are all distinct from BlockingRuntime's alarms.
    private fun pending(action: String) = PendingIntent.getBroadcast(context,
        if (action == DEADLINE) 101 else 102, Intent(context, AppLimitReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun schedule(action: String, at: Long) {
        val intent = pending(action)
        var exact = Permissions.exact(context)
        if (exact) try { alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent) }
        catch (_: SecurityException) { exact = false }
        if (!exact) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        store.log("app_limit_alarm action=$action at=$at exact=$exact")
    }

    companion object {
        const val DEADLINE = "com.meowtaversegames.cadence.APP_LIMIT_DEADLINE"
        const val VERIFY = "com.meowtaversegames.cadence.APP_LIMIT_VERIFY"
        const val NOTICE_TOKEN = "appLimitNoticeToken"
        private const val NOTIFICATION_ID = 101
        private var instance: AppLimitController? = null
        fun get(context: Context): AppLimitController = instance ?: AppLimitController(context.applicationContext).also { instance = it }
    }
}

const val APP_LIMIT_TITLE = "集中の時間が来ました"

class AppLimitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val controller = AppLimitController.get(context)
        when (intent.action) {
            AppLimitController.DEADLINE -> {
                val result = goAsync()
                try { controller.deadline { result.finish() } }
                catch (_: Exception) { LocalStore(context).log("app_limit_receiver_failed"); result.finish() }
            }
            AppLimitController.VERIFY -> controller.checkDelivery()
        }
    }
}
