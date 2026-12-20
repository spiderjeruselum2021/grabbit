package com.sharad.grabbit

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles the "Cancel" button on a download notification. */
class CancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra(EXTRA_ID)?.let { DownloadRepo.cancel(context, it) }
    }

    companion object {
        const val EXTRA_ID = "job_id"
    }
}
