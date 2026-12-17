package com.example.tubeloadplayer

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.getSystemService

class DownloadCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val downloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (downloadId < 0L) return

        val preferences = context.getSharedPreferences("media_library", Context.MODE_PRIVATE)
        val pendingIds = preferences.getStringSet(PENDING_DOWNLOAD_IDS_KEY, emptySet())
            ?.toMutableSet() ?: mutableSetOf()
        if (!pendingIds.remove(downloadId.toString())) return

        val manager = context.getSystemService<DownloadManager>()
        val query = DownloadManager.Query().setFilterById(downloadId)
        val downloadedUri = manager?.let { downloadManager ->
            downloadManager.query(query)?.use { cursor ->
                if (cursor.moveToFirst() &&
                    cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) ==
                    DownloadManager.STATUS_SUCCESSFUL
                ) {
                    downloadManager.getUriForDownloadedFile(downloadId)
                } else {
                    null
                }
            }
        }

        val editor = preferences.edit()
            .putStringSet(PENDING_DOWNLOAD_IDS_KEY, pendingIds)
        if (downloadedUri != null) {
            val files = preferences.getStringSet(FILE_URIS_KEY, emptySet())
                ?.toMutableSet() ?: mutableSetOf()
            files.add(downloadedUri.toString())
            editor.putStringSet(FILE_URIS_KEY, files)
        }
        editor.apply()
    }

    private companion object {
        const val FILE_URIS_KEY = "file_uris"
        const val PENDING_DOWNLOAD_IDS_KEY = "pending_download_ids"
    }
}
