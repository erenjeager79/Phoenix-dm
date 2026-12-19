package app.flux.dm

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.URLUtil
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import java.net.URLEncoder
import java.util.UUID

/** Browser shell using Android DownloadManager for basic HTTP(S) downloads. */
class MainActivity : Activity() {
    private lateinit var browser: WebView
    private lateinit var address: EditText
    private lateinit var progress: ProgressBar
    private var pendingDownload: DownloadSpec? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF7F7FA.toInt())
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(4))
        }
        address = EditText(this).apply {
            hint = "Search or enter address"
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            textSize = 15f
        }
        toolbar.addView(address, LinearLayout.LayoutParams(0, dp(48), 1f))
        val go = Button(this).apply {
            text = "Go"
            setOnClickListener { navigate(address.text.toString()) }
        }
        toolbar.addView(go)
        toolbar.addView(Button(this).apply {
            text = "Downloads"
            setOnClickListener { startActivity(Intent(this@MainActivity, DownloadsActivity::class.java)) }
        })
        root.addView(toolbar)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            setVisibility(ProgressBar.GONE)
        }
        root.addView(progress, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))

        browser = WebView(this).apply {
            settings.javaScriptEnabled = false
            settings.domStorageEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    if (url != null) address.setText(url)
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    this@MainActivity.progress.setVisibility(ProgressBar.GONE)
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    this@MainActivity.progress.setProgress(newProgress)
                    this@MainActivity.progress.setVisibility(if (newProgress in 1..99) ProgressBar.VISIBLE else ProgressBar.GONE)
                }
            }
            setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                startDownload(url, userAgent, contentDisposition, mimeType)
            }
        }
        address.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                navigate(address.text.toString())
                true
            } else false
        }
        root.addView(browser, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        if (savedInstanceState == null) {
            browser.loadUrl("https://duckduckgo.com")
        } else {
            address.setText(savedInstanceState.getString(KEY_ADDRESS, ""))
            browser.restoreState(savedInstanceState)
        }
    }

    private fun navigate(input: String) {
        val value = input.trim()
        if (value.isEmpty()) return
        val target = when {
            value.startsWith("https://", ignoreCase = true) || value.startsWith("http://", ignoreCase = true) -> value
            value.contains(' ') || !value.contains('.') -> "https://duckduckgo.com/?q=" + URLEncoder.encode(value, "UTF-8")
            else -> "https://$value"
        }
        val uri = runCatching { android.net.Uri.parse(target) }.getOrNull()
        if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            Toast.makeText(this, "Only valid HTTP or HTTPS addresses are supported", Toast.LENGTH_SHORT).show()
            return
        }
        browser.loadUrl(target)
    }

    private fun startDownload(url: String?, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        if (url.isNullOrBlank()) {
            Toast.makeText(this, "Download URL is missing", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        if (uri == null || (uri.scheme != "http" && uri.scheme != "https") || uri.host.isNullOrBlank()) {
            Toast.makeText(this, "Only HTTP or HTTPS downloads are supported", Toast.LENGTH_SHORT).show()
            return
        }

        val name = safeFileName(URLUtil.guessFileName(url, contentDisposition, mimeType))
        // DownloadManager runs outside the WebView and does not inherit its cookie jar.
        // Forward the matching site cookies so authenticated/session-bound downloads work.
        val cookies = android.webkit.CookieManager.getInstance().getCookie(url)
        val referer = browser.url?.takeIf { runCatching { Uri.parse(it).host == uri.host }.getOrDefault(false) }
        val download = DownloadSpec(url, name, userAgent, mimeType, cookies, referer)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownload = download
            requestPermissions(
                arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQUEST_STORAGE_PERMISSION
            )
            return
        }
        startOrConfirmMetered(download)
    }

    private fun startOrConfirmMetered(download: DownloadSpec) {
        val manager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork
        val capabilities = network?.let(manager::getNetworkCapabilities)
        val metered = network != null && (capabilities == null ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        if (!metered) {
            enqueueDownload(download.copy(allowMetered = false))
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Metered network")
            .setMessage("This Wi-Fi or mobile network is marked metered. A large download can use substantial data and may incur charges. Continue on this metered network?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue") { _, _ -> enqueueDownload(download.copy(allowMetered = true)) }
            .show()
    }

    private fun enqueueDownload(download: DownloadSpec) {
        val intent = Intent(this, DownloadService::class.java).apply {
            putExtra(DownloadService.EXTRA_URL, download.url)
            putExtra(DownloadService.EXTRA_NAME, download.fileName)
            putExtra(DownloadService.EXTRA_USER_AGENT, download.userAgent)
            putExtra(DownloadService.EXTRA_MIME, download.mimeType)
            putExtra(DownloadService.EXTRA_COOKIE, download.cookies)
            putExtra(DownloadService.EXTRA_REFERER, download.referer)
            putExtra(DownloadService.EXTRA_ID, UUID.randomUUID().toString())
            putExtra(DownloadService.EXTRA_ALLOW_METERED, download.allowMetered)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            Toast.makeText(this, "Download started: ${download.fileName}", Toast.LENGTH_SHORT).show()
        } catch (error: RuntimeException) {
            Toast.makeText(this, "Could not start download: ${error.message ?: "download service error"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun safeFileName(candidate: String): String {
        val cleaned = candidate.map { character ->
            if (character.isISOControl() || character == '/' || character.code == 92) '_' else character
        }.joinToString("").trim()
        if (cleaned.isBlank() || cleaned == "." || cleaned == "..") return "download"
        return cleaned.take(180)
    }

    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_STORAGE_PERMISSION) {
            val download = pendingDownload
            pendingDownload = null
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && download != null) {
                startOrConfirmMetered(download)
            } else {
                Toast.makeText(this, "Storage permission is required to save this download", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_ADDRESS, address.text.toString())
        browser.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (::browser.isInitialized && browser.canGoBack()) browser.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        if (::browser.isInitialized) {
            (browser.parent as? ViewGroup)?.removeView(browser)
            browser.stopLoading()
            browser.destroy()
        }
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private data class DownloadSpec(
        val url: String,
        val fileName: String,
        val userAgent: String?,
        val mimeType: String?,
        val cookies: String?,
        val referer: String?,
        val allowMetered: Boolean = false
    )

    companion object {
        private const val KEY_ADDRESS = "flux.address"
        private const val REQUEST_STORAGE_PERMISSION = 2001
    }
}
