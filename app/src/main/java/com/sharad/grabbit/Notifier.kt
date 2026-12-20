package com.sharad.grabbit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

object Notifier {
    const val SUMMARY_ID = 1
    private const val CH_PROGRESS = "downloads"
    private const val CH_RESULT = "finished"
    private const val GROUP = "com.sharad.grabbit.ACTIVE"

    @Volatile
    private var lastSummary = ""

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_PROGRESS, "Download progress", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Shows downloads in progress" }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_RESULT, "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Tells you when a download is saved or fails" }
        )
    }

    private fun progressId(job: DlJob) = 1000 + job.seq
    private fun resultId(job: DlJob) = 500000 + job.seq

    private fun openApp(ctx: Context): PendingIntent =
        PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun cancelAction(ctx: Context, job: DlJob): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, job.seq,
            Intent(ctx, CancelReceiver::class.java).putExtra(CancelReceiver.EXTRA_ID, job.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun openFile(ctx: Context, job: DlJob): PendingIntent {
        val uri = job.savedUri ?: return openApp(ctx)
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, job.savedMime ?: "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            ctx, job.seq, view,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun summary(ctx: Context, jobs: List<DlJob>): Notification {
        val running = jobs.count { it.state == JobState.RUNNING || it.state == JobState.SAVING }
        val queued = jobs.count { it.state == JobState.QUEUED }
        val text = buildString {
            append(if (running == 1) "1 downloading" else "$running downloading")
            if (queued > 0) append(" · $queued waiting")
        }
        lastSummary = text
        return NotificationCompat.Builder(ctx, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("Grabbit")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setContentIntent(openApp(ctx))
            .build()
    }

    fun updateSummary(ctx: Context, jobs: List<DlJob>) {
        val running = jobs.count { it.state == JobState.RUNNING || it.state == JobState.SAVING }
        val queued = jobs.count { it.state == JobState.QUEUED }
        val text = buildString {
            append(if (running == 1) "1 downloading" else "$running downloading")
            if (queued > 0) append(" · $queued waiting")
        }
        if (text == lastSummary) return
        post(ctx, SUMMARY_ID, summary(ctx, jobs))
    }

    fun progress(ctx: Context, job: DlJob) {
        val indeterminate = job.progress !in 0..100
        val n = NotificationCompat.Builder(ctx, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(job.title)
            .setContentText(job.detail)
            .setSubText(job.options.label())
            .setProgress(100, if (indeterminate) 0 else job.progress, indeterminate)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setGroup(GROUP)
            .setContentIntent(openApp(ctx))
            .addAction(0, "Cancel", cancelAction(ctx, job))
            .build()
        post(ctx, progressId(job), n)
    }

    fun done(ctx: Context, job: DlJob) {
        clearProgress(ctx, job)
        val n = NotificationCompat.Builder(ctx, CH_RESULT)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(if (job.isConvert) "Converted to audio" else "Downloaded")
            .setContentText(job.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText("${job.title}\n${job.detail}"))
            .setAutoCancel(true)
            .setContentIntent(openFile(ctx, job))
            .build()
        post(ctx, resultId(job), n)
    }

    fun failed(ctx: Context, job: DlJob) {
        clearProgress(ctx, job)
        val n = NotificationCompat.Builder(ctx, CH_RESULT)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(if (job.isConvert) "Conversion failed" else "Download failed")
            .setContentText(job.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText("${job.title}\n${job.detail}"))
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx))
            .build()
        post(ctx, resultId(job), n)
    }

    fun clearProgress(ctx: Context, job: DlJob) {
        NotificationManagerCompat.from(ctx).cancel(progressId(job))
    }

    fun clearResult(ctx: Context, job: DlJob) {
        NotificationManagerCompat.from(ctx).cancel(resultId(job))
    }

    private fun post(ctx: Context, id: Int, n: Notification) {
        val nm = NotificationManagerCompat.from(ctx)
        if (!nm.areNotificationsEnabled()) return
        try {
            nm.notify(id, n)
        } catch (_: SecurityException) {
        }
    }
}
