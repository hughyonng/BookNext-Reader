package com.booknext.app.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.delay

/**
 * WorkManager 只作为前台保活壳：不自己跑抽取、不自己写状态。
 * 任务状态和断点都在 BookKnowledgeScheduler/数据库；进程被杀后下次由用户恢复。
 */
@HiltWorker
class KnowledgeBuildWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val scheduler: BookKnowledgeScheduler,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val bookId = inputData.getString(KEY_BOOK_ID) ?: return Result.success()
        if (runCatching { setForeground(foregroundInfo()) }.isFailure) {
            // 前台通知失败不能让整个阅读进程崩溃；调度器仍会保留数据库中的断点。
            return Result.failure()
        }
        while (scheduler.isRunning(bookId)) delay(2_000)
        return Result.success()
    }

    private fun foregroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            manager.getNotificationChannel(CHANNEL_ID) == null
        ) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "知识库整理", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val notification: Notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(com.booknext.app.R.drawable.ic_launcher_foreground)
            .setContentTitle("BookNext 正在整理本书知识库")
            .setContentText("可以返回阅读，任务会在断点处继续")
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val KEY_BOOK_ID = "book_id"
        private const val CHANNEL_ID = "book_knowledge_build"
        private const val NOTIFICATION_ID = 4401
    }
}
