package com.openbooktrack

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build

object TimerNotification {
    private const val CHANNEL = "timer"
    private const val ID = 1
    const val PAUSE = "com.openbooktrack.PAUSE"
    const val RESUME = "com.openbooktrack.RESUME"

    fun update(ctx: Context, store: Store) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val book = store.books.find { it.id == store.activeBookId }
        if (book == null) { nm.cancel(ID); return }
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Таймер чтения", NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val running = store.activeStart > 0
        val toggle = PendingIntent.getBroadcast(ctx, 1, Intent(ctx, TimerReceiver::class.java).setAction(if (running) PAUSE else RESUME), flags)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(book.title)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (running) n.setUsesChronometer(true).setShowWhen(true).setWhen(store.activeStart - store.activeElapsed).setContentText("Читаю")
        else {
            val s = store.elapsedSeconds(System.currentTimeMillis())
            n.setContentText("Пауза · %d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60))
        }
        n.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(ctx, if (running) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
                if (running) "Пауза" else "Продолжить", toggle,
            ).build(),
        )
        nm.notify(ID, n.build())
    }
}

class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val store = Repo.get(ctx)
        when (intent.action) {
            TimerNotification.PAUSE -> store.pauseTimer()
            TimerNotification.RESUME -> store.resumeTimer()
        }
    }
}
