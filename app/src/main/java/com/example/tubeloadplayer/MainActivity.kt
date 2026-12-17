package com.example.tubeloadplayer

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.getSystemService
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

class MainActivity : AppCompatActivity() {
    private val preferences by lazy {
        getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    }
    private lateinit var playerView: PlayerView
    private lateinit var libraryList: LinearLayout
    private lateinit var emptyLibraryText: TextView
    private lateinit var statusText: TextView
    private lateinit var urlInput: EditText
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val importFile = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                val mimeType = contentResolver.getType(uri)
                if (mimeType?.startsWith("audio/") != true &&
                    mimeType?.startsWith("video/") != true
                ) {
                    showStatus("الملف المحدد ليس ملفًا صوتيًا أو فيديو.")
                    return@registerForActivityResult
                }
                val files = savedFiles().toMutableSet()
                files.add(uri.toString())
                preferences.edit().putStringSet(FILE_URIS_KEY, files).apply()
                renderLibrary()
                playFile(uri)
            } catch (error: SecurityException) {
                showStatus("تعذر الوصول إلى الملف. أعد استيراده ثم حاول مجددًا.")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        playerView = findViewById(R.id.playerView)
        libraryList = findViewById(R.id.libraryList)
        emptyLibraryText = findViewById(R.id.emptyLibraryText)
        statusText = findViewById(R.id.statusText)
        urlInput = findViewById(R.id.urlInput)

        findViewById<Button>(R.id.importButton).setOnClickListener {
            importFile.launch(arrayOf("audio/*", "video/*"))
        }
        findViewById<Button>(R.id.downloadButton).setOnClickListener {
            enqueueDirectDownload(urlInput.text.toString().trim())
        }
        renderLibrary()
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, android.content.ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync().also { future ->
            future.addListener(
                {
                    try {
                        controller = future.get()
                        playerView.player = controller
                    } catch (error: ExecutionException) {
                        showStatus("تعذر تهيئة مشغل الوسائط.")
                    } catch (error: InterruptedException) {
                        Thread.currentThread().interrupt()
                        showStatus("تم إيقاف تهيئة المشغل.")
                    } catch (_: CancellationException) {
                        // The activity stopped before the media session connected.
                    }
                },
                ContextCompat.getMainExecutor(this)
            )
        }
    }

    override fun onStop() {
        playerView.player = null
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        reconcileCompletedDownloads()
        renderLibrary()
    }

    private fun renderLibrary() {
        libraryList.removeAllViews()
        val files = savedFiles().sortedBy { displayName(Uri.parse(it)).lowercase() }
        emptyLibraryText.visibility = if (files.isEmpty()) TextView.VISIBLE else TextView.GONE

        files.forEach { value ->
            val uri = Uri.parse(value)
            val button = Button(this).apply {
                text = displayName(uri)
                isAllCaps = false
                setOnClickListener { playFile(uri) }
            }
            libraryList.addView(
                button,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun playFile(uri: Uri) {
        val activeController = controller
        if (activeController == null) {
            showStatus("المشغل قيد التهيئة. حاول مرة أخرى بعد لحظة.")
            return
        }

        val files = savedFiles().sortedBy { displayName(Uri.parse(it)).lowercase() }
        val queue = files.map { value ->
            val itemUri = Uri.parse(value)
            MediaItem.Builder()
                .setUri(itemUri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(displayName(itemUri))
                        .build()
                )
                .build()
        }
        val selectedIndex = files.indexOf(uri.toString())
        if (selectedIndex < 0) {
            showStatus("الملف غير موجود في المكتبة.")
            return
        }
        activeController.setMediaItems(queue, selectedIndex, 0L)
        activeController.prepare()
        activeController.play()
        showStatus("يتم التشغيل: ${displayName(uri)}")
    }

    private fun enqueueDirectDownload(value: String) {
        val uri = Uri.parse(value)
        val fileName = uri?.lastPathSegment
        val extension = fileName?.substringAfterLast('.', "")?.lowercase()
        if (uri.scheme != "https" || uri.host.isNullOrBlank() || fileName.isNullOrBlank() ||
            (extension != "mp3" && extension != "mp4")
        ) {
            showStatus("أدخل رابط HTTPS مباشرًا ينتهي بامتداد MP3 أو MP4.")
            return
        }

        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val request = DownloadManager.Request(uri)
            .setTitle(safeName)
            .setDescription("تنزيل ملف وسائط اخترته")
            .setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            .setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS,
                "TubeLoad/${System.currentTimeMillis()}_$safeName"
            )
        val downloadManager = getSystemService<DownloadManager>()
        if (downloadManager == null) {
            showStatus("خدمة التنزيل غير متاحة على هذا الجهاز.")
            return
        }
        try {
            val downloadId = downloadManager.enqueue(request)
            val pendingIds = preferences.getStringSet(PENDING_DOWNLOAD_IDS_KEY, emptySet())
                ?.toMutableSet() ?: mutableSetOf()
            pendingIds.add(downloadId.toString())
            preferences.edit().putStringSet(PENDING_DOWNLOAD_IDS_KEY, pendingIds).apply()
            reconcileCompletedDownloads()
            showStatus("بدأ التنزيل. ستجده في مجلد Downloads/TubeLoad.")
            urlInput.text.clear()
        } catch (error: IllegalArgumentException) {
            showStatus("تعذر بدء التنزيل. تحقق من الرابط المباشر.")
        } catch (error: SecurityException) {
            showStatus("لا يسمح النظام بحفظ هذا التنزيل.")
        }
    }

    private fun reconcileCompletedDownloads() {
        val downloadManager = getSystemService<DownloadManager>() ?: return
        val pendingIds = preferences.getStringSet(PENDING_DOWNLOAD_IDS_KEY, emptySet())
            ?.toMutableSet() ?: return
        if (pendingIds.isEmpty()) return

        val finishedIds = mutableSetOf<String>()
        val downloadedUris = mutableSetOf<String>()
        pendingIds.forEach { value ->
            val id = value.toLongOrNull() ?: run {
                finishedIds.add(value)
                return@forEach
            }
            downloadManager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
                if (!cursor.moveToFirst()) return@use
                val status = cursor.getInt(
                    cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                )
                if (status == DownloadManager.STATUS_SUCCESSFUL) {
                    downloadManager.getUriForDownloadedFile(id)?.let {
                        downloadedUris.add(it.toString())
                    }
                    finishedIds.add(value)
                } else if (status == DownloadManager.STATUS_FAILED) {
                    finishedIds.add(value)
                }
            }
        }

        if (finishedIds.isNotEmpty()) {
            pendingIds.removeAll(finishedIds)
            val files = savedFiles().toMutableSet()
            files.addAll(downloadedUris)
            preferences.edit()
                .putStringSet(PENDING_DOWNLOAD_IDS_KEY, pendingIds)
                .putStringSet(FILE_URIS_KEY, files)
                .apply()
        }
    }

    private fun savedFiles(): Set<String> =
        preferences.getStringSet(FILE_URIS_KEY, emptySet())?.toSet() ?: emptySet()

    private fun displayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameColumn >= 0 && cursor.moveToFirst()) cursor.getString(nameColumn) else null
            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "ملف وسائط"
        } catch (error: SecurityException) {
            uri.lastPathSegment?.substringAfterLast('/') ?: "ملف وسائط"
        }
    }

    private fun showStatus(message: String) {
        statusText.text = message
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val PREFERENCES_NAME = "media_library"
        const val FILE_URIS_KEY = "file_uris"
        const val PENDING_DOWNLOAD_IDS_KEY = "pending_download_ids"
    }
}
