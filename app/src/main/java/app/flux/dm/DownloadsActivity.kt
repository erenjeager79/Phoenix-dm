package app.flux.dm

import android.app.Activity
import android.app.DownloadManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

/** Simple on-device view of recent FLUX download jobs. */
class DownloadsActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var networkStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply { text = "Downloads"; textSize = 22f },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(this).apply { text = "Refresh"; setOnClickListener { refresh() } })
        root.addView(header)
        networkStatus = TextView(this).apply { setPadding(0, dp(8), 0, dp(8)); textSize = 13f }
        root.addView(networkStatus)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (::list.isInitialized) refresh()
    }

    private fun refresh() {
        networkStatus.text = networkSummary()
        list.removeAllViews()
        val records = DownloadHistory.read(this)
        if (records.isEmpty()) {
            list.addView(TextView(this).apply { text = "No downloads yet."; textSize = 16f; setPadding(0, dp(20), 0, 0) })
            return
        }
        records.forEach { record ->
            val displayed = record.downloadManagerId?.let { runCatching { querySystemDownload(it) }.getOrNull() }
            val status = displayed?.first ?: if (record.status == "Downloading") "${record.status} · ${record.progress}%" else record.status
            val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(record.updatedAt))
            list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(14), 0, dp(14))
                addView(TextView(context).apply { text = record.name; textSize = 17f })
                addView(TextView(context).apply { text = status; textSize = 14f })
                addView(TextView(context).apply { text = date; textSize = 12f })
                if (record.downloadManagerId != null) {
                    addView(Button(context).apply {
                        text = "Open Android Downloads"
                        setOnClickListener {
                            runCatching { startActivity(android.content.Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }
                        }
                    })
                }
                if (record.status == "Downloading") {
                    addView(Button(context).apply {
                        text = "Cancel"
                        setOnClickListener {
                            val cancel = android.content.Intent(this@DownloadsActivity, DownloadService::class.java).apply {
                                action = DownloadService.ACTION_CANCEL
                                putExtra(DownloadService.EXTRA_ID, record.id)
                            }
                            startService(cancel)
                            list.postDelayed({ refresh() }, 300)
                        }
                    })
                }
            })
        }
    }

    private fun networkSummary(): String {
        val manager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return "Network: disconnected"
        val capabilities = manager.getNetworkCapabilities(network) ?: return "Network: unavailable"
        val transport = when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "other connection"
        }
        val metering = if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) "unmetered" else "metered"
        val internet = if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "internet validated" else "internet not validated"
        return "Network: $transport · $metering · $internet"
    }

    private fun querySystemDownload(id: Long): Pair<String, Int>? {
        val manager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
        return manager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
            if (!cursor.moveToFirst()) return@use "System download record unavailable" to 0
            val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            val received = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val percent = if (total > 0L) ((received.toDouble() / total) * 100).toInt().coerceIn(0, 100) else 0
            val label = when (status) {
                DownloadManager.STATUS_PENDING -> "Queued by Android DownloadManager"
                DownloadManager.STATUS_RUNNING -> if (total > 0L) "Downloading · $percent%" else "Downloading · ${received} bytes"
                DownloadManager.STATUS_PAUSED -> when (reason) {
                    DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Paused: Android is waiting for network"
                    DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Paused: Android is waiting for Wi-Fi"
                    DownloadManager.PAUSED_WAITING_TO_RETRY -> "Paused: Android will retry"
                    else -> "Paused by Android (reason $reason)"
                }
                DownloadManager.STATUS_SUCCESSFUL -> "Completed"
                DownloadManager.STATUS_FAILED -> "Failed in Android DownloadManager (reason $reason)"
                else -> "Android download status unavailable"
            }
            label to percent
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
