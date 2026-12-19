package app.flux.dm

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import app.flux.dm.download.HttpRangeProbe
import app.flux.dm.download.SegmentedHttpDownloader
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask

/** User-initiated download worker. Uses range transfer when safe; otherwise delegates to DownloadManager. */
class DownloadService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private val jobs = ConcurrentHashMap<String, FutureTask<Unit>>()
    private var activeJobs = 0
    @Volatile private var currentHistoryId: String? = null
    @Volatile private var lastNotifiedPercent = -1

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelDownload(intent.getStringExtra(EXTRA_ID))
            return START_NOT_STICKY
        }
        val request = intent
        val url = request?.getStringExtra(EXTRA_URL)
        val name = request?.getStringExtra(EXTRA_NAME)
        val historyId = request?.getStringExtra(EXTRA_ID) ?: "$startId-${System.nanoTime()}"
        if (request == null || url.isNullOrBlank() || name.isNullOrBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification("Starting $name"))
        synchronized(lock) { activeJobs++ }
        val task = FutureTask<Unit> {
            currentHistoryId = historyId
            try {
                lastNotifiedPercent = -1
                DownloadHistory.update(this@DownloadService, historyId, name, "Starting")
                download(historyId, url, name, request.getStringExtra(EXTRA_USER_AGENT), request.getStringExtra(EXTRA_MIME),
                    request.getStringExtra(EXTRA_COOKIE), request.getStringExtra(EXTRA_REFERER),
                    request.getBooleanExtra(EXTRA_ALLOW_METERED, false))
            } catch (error: Exception) {
                val cancelled = Thread.currentThread().isInterrupted || error.message == "Download canceled"
                val status = if (cancelled) "Canceled" else "Failed"
                DownloadHistory.update(this@DownloadService, historyId, name, status)
                postCompletion("$status: $name")
            } finally {
                currentHistoryId = null
                jobs.remove(historyId)
                synchronized(lock) {
                    activeJobs--
                    if (activeJobs == 0) stopSelf()
                }
            }
            Unit
        }
        jobs[historyId] = task
        executor.execute(task)
        return START_NOT_STICKY
    }

    private fun cancelDownload(historyId: String?) {
        val id = historyId ?: return
        if (currentHistoryId != id) return // queued/system-managed jobs are not cancellable here
        val task = jobs[id] ?: return
        if (task.cancel(true)) {
            val record = DownloadHistory.read(this).firstOrNull { it.id == id } ?: return
            DownloadHistory.update(this, id, record.name, "Canceled", record.progress)
            postCompletion("Canceled: ${record.name}")
        }
    }

    private fun download(
        historyId: String, url: String, name: String, userAgent: String?, mimeType: String?, cookie: String?,
        referer: String?, allowMetered: Boolean
    ) {
        if (!allowMetered && activeNetworkIsMetered() == true) {
            enqueueSystemDownload(historyId, url, name, userAgent, mimeType, cookie, referer, false)
            postCompletion("Waiting for an unmetered network: $name")
            return
        }
        // Cookies/referrers are intentionally left to DownloadManager: the segmented engine currently
        // sends only the non-sensitive User-Agent header and never forwards session secrets to redirects.
        if (!cookie.isNullOrBlank() || !referer.isNullOrBlank()) {
            enqueueSystemDownload(historyId, url, name, userAgent, mimeType, cookie, referer, allowMetered)
            postCompletion("Downloading via Android: $name")
            return
        }
        val headers = userAgent?.takeIf { it.isNotBlank() }?.let { mapOf("User-Agent" to it) } ?: emptyMap()
        val probe = try {
            HttpRangeProbe().probe(url, headers)
        } catch (error: Exception) {
            if (Thread.currentThread().isInterrupted) throw IOException("Download canceled", error)
            enqueueSystemDownload(historyId, url, name, userAgent, mimeType, cookie, referer, allowMetered)
            postCompletion("Downloading via Android: $name")
            return
        }
        if (Thread.currentThread().isInterrupted) throw IOException("Download canceled")
        if (!allowMetered && activeNetworkIsMetered() == true) {
            enqueueSystemDownload(historyId, url, name, userAgent, mimeType, cookie, referer, false)
            postCompletion("Waiting for an unmetered network: $name")
            return
        }
        if (!probe.safeToSegment) {
            enqueueSystemDownload(historyId, url, name, userAgent, mimeType, cookie, referer, allowMetered)
            postCompletion("Downloading via Android: $name")
            return
        }
        val staging = File(cacheDir, "${System.nanoTime()}-$name.part")
        try {
            SegmentedHttpDownloader().download(url, staging, DEFAULT_WORKERS, headers) { downloaded, total ->
                if (!allowMetered && activeNetworkIsMetered() == true) {
                    throw IOException("Network became metered; waiting for an unmetered network")
                }
                val percent = ((downloaded.toDouble() / total.toDouble()) * 100).toInt().coerceIn(0, 100)
                if (percent != lastNotifiedPercent) {
                    lastNotifiedPercent = percent
                    DownloadHistory.update(this@DownloadService, historyId, name, "Downloading", percent)
                    updateProgress(name, percent)
                }
            }
        } catch (error: Exception) {
            staging.delete()
            if (Thread.currentThread().isInterrupted) throw IOException("Download canceled", error)
            enqueueSystemDownload(historyId, url, name, userAgent, mimeType, cookie, referer, allowMetered)
            val message = if (!allowMetered && activeNetworkIsMetered() == true) {
                "Waiting for an unmetered network: $name"
            } else "Downloading via Android: $name"
            postCompletion(message)
            return
        }
        try {
            publish(staging, name, mimeType)
            DownloadHistory.update(this, historyId, name, "Completed", 100)
            postCompletion("Downloaded $name")
        } finally {
            staging.delete()
        }
    }

    private fun activeNetworkIsMetered(): Boolean? {
        val manager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return null
        val capabilities = manager.getNetworkCapabilities(network) ?: return null
        return !capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun enqueueSystemDownload(historyId: String, url: String, name: String, userAgent: String?, mimeType: String?, cookie: String?, referer: String?, allowMetered: Boolean) {
        val request = DownloadManager.Request(Uri.parse(url)).apply {
            setTitle(name)
            setDescription(mimeType ?: "Download")
            mimeType?.let { setMimeType(it) }
            userAgent?.takeIf { it.isNotBlank() }?.let { addRequestHeader("User-Agent", it) }
            cookie?.takeIf { it.isNotBlank() }?.let { addRequestHeader("Cookie", it) }
            referer?.let { addRequestHeader("Referer", it) }
            setAllowedOverMetered(allowMetered)
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
        }
        val managerId = (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
        DownloadHistory.update(
            this, historyId, name, "Handed off to Android DownloadManager", downloadManagerId = managerId
        )
    }

    private fun publish(file: File, name: String, mimeType: String?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mimeType ?: "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Could not create the Downloads entry")
            try {
                contentResolver.openOutputStream(uri)?.use { output -> file.inputStream().use { it.copyTo(output) } }
                    ?: throw IOException("Could not open the Downloads destination")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
            } catch (error: Exception) {
                contentResolver.delete(uri, null, null)
                throw error
            }
        } else {
            val directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!directory.exists() && !directory.mkdirs()) throw IOException("Could not create Downloads directory")
            file.copyTo(File(directory, name), overwrite = false)
        }
    }

    private fun updateProgress(name: String, percent: Int) {
        val notification = buildNotification("Downloading $name · $percent%", percent)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification)
    }

    private fun postCompletion(message: String) {
        val notification = buildNotification(message).apply { flags = flags or Notification.FLAG_AUTO_CANCEL }
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification)
    }

    private fun buildNotification(text: String, percent: Int? = null): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        builder.setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("FLUX download")
            .setContentText(text)
            .setOngoing(percent != null || text.startsWith("Starting "))
        percent?.let { builder.setProgress(100, it, false) }
        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf(startId)
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CANCEL = "app.flux.dm.action.CANCEL_DOWNLOAD"
        const val EXTRA_URL = "download.url"
        const val EXTRA_NAME = "download.name"
        const val EXTRA_USER_AGENT = "download.user_agent"
        const val EXTRA_MIME = "download.mime"
        const val EXTRA_COOKIE = "download.cookie"
        const val EXTRA_REFERER = "download.referer"
        const val EXTRA_ID = "download.id"
        const val EXTRA_ALLOW_METERED = "download.allow_metered"
        private const val CHANNEL_ID = "flux_downloads"
        private const val NOTIFICATION_ID = 4821
        private const val DEFAULT_WORKERS = 4
    }
}
