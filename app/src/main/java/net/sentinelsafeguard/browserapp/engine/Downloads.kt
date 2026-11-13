package net.sentinelsafeguard.browserapp.engine

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.sentinelsafeguard.browserapp.data.DownloadProgress
import net.sentinelsafeguard.browserapp.data.DownloadRecord
import net.sentinelsafeguard.browserapp.data.DownloadState
import net.sentinelsafeguard.browserapp.data.DownloadsStore
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors

// ---------------------------------------------------------------------------
// Downloads. When the engine meets a response it cannot render
// (ContentDelegate.onExternalResponse), the response BODY STREAM
// is already the fetched bytes — the page's session (cookies and
// all) made the request, so downloading here succeeds exactly
// where re-fetching the URL from scratch would fail an auth check.
//
// Design (recorded in PROGRAM-RECORD.md):
// - The stream is consumed on a single background executor,
//   written to the device Downloads collection via MediaStore
//   (API 29+), or to the app-visible external Downloads directory
//   on API 26–28 (no storage permission exists to ask for — the
//   manifest deliberately declares none).
// - State lives in DownloadsStore + a flow for the UI. Progress
//   is bytes actually written; the total is the response's
//   Content-Length when the server sent one, else unknown and
//   the UI shows bytes only.
// - NOTHING FAILS SILENTLY: every failure path lands in the
//   record with its reason, and an interrupted (process-death)
//   download is reconciled to FAILED on next read (Stores.kt).
// - The destination name is sanitized by DownloadProgress — a
//   server-supplied name never carries a path.
// ---------------------------------------------------------------------------

object Downloads {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sentinel-downloads").apply { isDaemon = true }
    }

    @Volatile
    private var store: DownloadsStore? = null

    private val _records = MutableStateFlow<List<DownloadRecord>>(emptyList())
    val records: StateFlow<List<DownloadRecord>> = _records

    private val _lastStarted = MutableStateFlow<String?>(null)
    val lastStarted: StateFlow<String?> = _lastStarted

    fun init(store: DownloadsStore) {
        this.store = store
        _records.value = store.all
    }

    fun enqueue(context: Context, response: WebResponse) {
        val store = store ?: return
        val appContext = context.applicationContext
        val url = response.uri ?: ""
        val disposition = response.headers["Content-Disposition"]
            ?: response.headers["content-disposition"]
        val fileName = DownloadProgress.fileNameFor(
            DownloadProgress.fromContentDisposition(disposition), url,
        )
        val total = (response.headers["Content-Length"]
            ?: response.headers["content-length"])?.toLongOrNull() ?: -1L
        val record = DownloadRecord(
            id = UUID.randomUUID().toString(),
            url = url,
            fileName = fileName,
            startedAtMs = System.currentTimeMillis(),
            state = DownloadState.ACTIVE,
            totalBytes = total,
        )
        store.add(record)
        _records.value = store.all
        _lastStarted.value = fileName
        val body = response.body
        if (body == null) {
            finishWithError(store, record.id, "empty response body")
            return
        }
        executor.execute { pump(appContext, store, record.id, fileName, body) }
    }

    private fun pump(
        context: Context,
        store: DownloadsStore,
        id: String,
        fileName: String,
        body: InputStream,
    ) {
        var written = 0L
        try {
            openDestination(context, fileName).use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = body.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    written += n
                    if (written % (512 * 1024) < buffer.size) {
                        val w = written
                        store.update(id) { it.copy(bytesWritten = w) }
                        _records.value = store.all
                    }
                }
                out.flush()
            }
            body.close()
            store.update(id) { it.copy(state = DownloadState.DONE, bytesWritten = written) }
        } catch (e: Exception) {
            runCatching { body.close() }
            finishWithError(store, id, e.message ?: e.javaClass.simpleName, written)
            return
        }
        _records.value = store.all
    }

    private fun finishWithError(
        store: DownloadsStore,
        id: String,
        error: String,
        written: Long = 0L,
    ) {
        store.update(id) {
            it.copy(state = DownloadState.FAILED, error = error, bytesWritten = written)
        }
        _records.value = store.all
    }

    fun remove(id: String) {
        val store = store ?: return
        if (store.remove(id)) _records.value = store.all
    }

    private fun openDestination(context: Context, fileName: String): OutputStream {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values,
            ) ?: throw IllegalStateException("MediaStore refused the download destination")
            return context.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("MediaStore gave no output stream")
        }
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: throw IllegalStateException("no external downloads directory")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, fileName).outputStream()
    }
}
