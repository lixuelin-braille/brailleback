package com.linxi.brailleback.batch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

import androidx.core.app.NotificationCompat

import com.linxi.brailleback.R

/**
 * 跑批期间的前台服务：只做三件事——把进程提到前台（离开页面、锁屏不被回收）、
 * 每两秒刷新一条带进度的通知、把通知上的「取消」转成 [BatchRunTracker.stopped]。
 *
 * 跑批本身的循环仍在 [BatchExportActivity] 起的线程里：这一版刻意不把队列搬进 Service，
 * 因为搬进去要连带把台账、SAF 目录、翻译器全部改成服务持有，收益只是「页面销毁后还能跑」，
 * 而前台服务已经把「进程被回收」这个真正的风险挡住了。
 */
class BatchExportService : Service() {

    private val ui = Handler(Looper.getMainLooper())
    private var ticking = false

    private val tick = object : Runnable {
        override fun run() {
            if (!BatchRunTracker.running) {
                stopSelf()
                return
            }
            notifyProgress()
            ui.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            BatchRunTracker.stopped = true
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        if (!ticking) {
            ticking = true
            ui.postDelayed(tick, REFRESH_MS)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ticking = false
        ui.removeCallbacks(tick)
        super.onDestroy()
    }

    private fun notifyProgress() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val counts = getString(
            R.string.batch_service_counts,
            BatchRunTracker.currentIndex.coerceAtLeast(0),
            BatchRunTracker.total,
            BatchRunTracker.batchIndex,
            BatchRunTracker.batchCount,
        )
        val avg = BatchRunTracker.remainingSeconds()
        val book = BatchRunTracker.currentName
        val line = if (avg == null) {
            getString(R.string.batch_service_eta_waiting)
        } else {
            getString(
                R.string.batch_service_eta,
                BatchRunTracker.remaining(),
                BatchRunTracker.minutesOf(avg),
            )
        }
        val text = if (book.isEmpty()) line else getString(R.string.batch_service_text, book, line)

        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, BatchExportActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(BatchExportActivity.EXTRA_ATTACH, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancel = PendingIntent.getService(
            this,
            1,
            Intent(this, BatchExportService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(counts)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.batch_export_cancel), cancel)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.batch_service_channel),
            NotificationManager.IMPORTANCE_LOW,
        )
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "batch_export_run"
        const val NOTIFICATION_ID = 4242
        const val EXTRA_ATTACH = "attach"
        private const val REFRESH_MS = 2000L
        const val ACTION_CANCEL = "com.linxi.brailleback.batch.CANCEL"

        fun start(context: Context) {
            val intent = Intent(context, BatchExportService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** 收尾通知：成功/失败/跳过三计数，点开回到批量页看失败清单。 */
        fun notifyDone(context: Context, title: String, text: String) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val open = PendingIntent.getActivity(
                context,
                2,
                Intent(context, BatchExportActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(BatchExportActivity.EXTRA_ATTACH, false),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val done = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            manager.notify(NOTIFICATION_ID + 1, done)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BatchExportService::class.java))
        }
    }
}
