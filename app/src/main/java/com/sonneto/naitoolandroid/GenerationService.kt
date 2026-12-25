package com.sonneto.naitoolandroid

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import kotlinx.coroutines.*

class GenerationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null
    private var active = false
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (active) return START_NOT_STICKY
        val vm = (application as NaiApp).studio
        val work = vm.takePending() ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        active = true
        fun current() = Progress(vm.autoProgress?.counter ?: "1/1", !vm.dimPanelVisible)
        val first = current()
        try {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "生成进度", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            )
            startForeground(ID, notification(first))
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NAI:Generation")
                .apply { setReferenceCounted(false); acquire(SLICE) }
        } catch (_: RuntimeException) {
            finish(vm, "无法启动后台生成，请检查应用权限")
            return START_NOT_STICKY
        }

        scope.launch {
            val renewal = launch {
                while (isActive) {
                    delay(SLICE / 2)
                    wake?.acquire(SLICE)
                }
            }
            var shown = first
            vm.onNotificationChange = {
                val progress = current()
                if (progress != shown) show(progress)
                shown = progress
            }
            vm.onNotificationChange?.invoke()
            try {
                work()
            } finally {
                renewal.cancel()
                finish(vm)
            }
        }
        // Never replay a possibly billed request on process restart.
        return START_NOT_STICKY
    }

    private fun releaseWakeLock() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }

    private fun finish(vm: Studio, failure: String? = null) {
        if (!active) return
        active = false
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        vm.finishGeneration(failure)
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        if (active) {
            active = false
            (application as NaiApp).studio.finishGeneration("后台服务已停止")
        }
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun show(progress: Progress) {
        if (notifications.areNotificationsEnabled()) {
            runCatching { notifications.notify(ID, notification(progress)) }
        }
    }

    private data class Progress(val counter: String, val promote: Boolean)

    private fun notification(progress: Progress): Notification {
        val counter = progress.counter
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_generation)
            .setContentTitle(counter)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setShowWhen(false)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        if (progress.promote && Build.VERSION.SDK_INT >= 36) {
            builder.addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
            // Public Android 16 API, accessed reflectively while compiling against SDK 35.
            runCatching {
                Notification.Builder::class.java.getMethod("setShortCriticalText", String::class.java)
                    .invoke(builder, counter)
            }
        }
        return builder.build()
    }

    private companion object {
        const val ID = 132
        const val CHANNEL = "generation"
        const val SLICE = 10 * 60_000L
    }
}
