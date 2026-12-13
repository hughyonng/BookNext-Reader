package com.booknext.app.assistant.proactive

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.booknext.app.MainActivity
import com.booknext.app.R
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException

@HiltWorker
class AssistantReminderWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val insightService: AssistantInsightService,
    private val preferences: AssistantReminderPreferences,
    private val scheduler: AssistantReminderScheduler,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!preferences.enabled.value) return Result.success()
        if (isAppForeground()) {
            scheduler.scheduleNext()
            return Result.success()
        }
        return try {
            val now = System.currentTimeMillis()
            val candidate = AssistantReminderPolicy.candidate(insightService.load(now))
            if (!AssistantReminderPolicy.shouldNotify(
                    candidate = candidate,
                    lastInsightId = preferences.lastNotifiedInsightId(),
                    lastNotifiedAt = preferences.lastNotifiedAt(),
                    now = now,
                )
            ) {
                scheduler.scheduleNext()
                return Result.success()
            }
            val insight = requireNotNull(candidate)
            showNotification(insight)
            preferences.recordNotification(insight.id, now)
            scheduler.scheduleNext()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            Result.retry()
        }
    }

    private fun showNotification(insight: AssistantInsight) {
        if (!NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) return
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            manager.getNotificationChannel(CHANNEL_ID) == null
        ) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "阅读助手提醒", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            action = MainActivity.ACTION_ASSISTANT_REMINDER
        }
        val pending = PendingIntent.getActivity(
            applicationContext,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(insight.title)
            .setContentText(insight.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(insight.message))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching {
            NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun isAppForeground(): Boolean {
        val manager = applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return manager.runningAppProcesses.orEmpty().any { process ->
            process.processName == applicationContext.packageName &&
                process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }
    }

    private companion object {
        const val CHANNEL_ID = "assistant_reading_reminder"
        const val NOTIFICATION_ID = 4402
    }
}
