package com.example.codeeditor

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.example.codeeditor.databinding.ActivityPreviewBinding
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream

class PreviewActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROOT = "root"
        const val EXTRA_PATH = "path"
        private const val HOST = "app.local"
        private const val MAX_LOGS = 300
    }

    private lateinit var b: ActivityPreviewBinding
    private var root: File? = null
    private var errorCount = 0

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPreviewBinding.inflate(layoutInflater)
        setContentView(b.root)

        val rootPath = intent.getStringExtra(EXTRA_ROOT)
        val rel = intent.getStringExtra(EXTRA_PATH)
        if (rootPath == null || rel == null) {
            finish()
            return
        }
        root = File(rootPath).canonicalFile

        b.toolbar.title = rel
        b.toolbar.setNavigationOnClickListener { finish() }
        b.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_reload -> {
                    b.webView.reload()
                    true
                }
                R.id.action_console -> {
                    b.consolePanel.visibility =
                        if (b.consolePanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    true
                }
                else -> false
            }
        }

        b.consoleClose.setOnClickListener { b.consolePanel.visibility = View.GONE }
        b.consoleClear.setOnClickListener { clearLogs() }
        updateConsoleTitle()

        WebView.setWebContentsDebuggingEnabled(true)
        b.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = false
        }

        // console.log dan error JavaScript (termasuk "Uncaught ...") masuk lewat sini
        b.webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                if (m != null) addLog(m.messageLevel(), m.message() ?: "", m.sourceId(), m.lineNumber())
                return true
            }
        }

        b.webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url ?: return null
                return serve(uri)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                clearLogs()
            }

            override fun onReceivedHttpError(
                view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?
            ) {
                val u = request?.url ?: return
                if (u.path == "/favicon.ico") return
                val name = if (u.host == HOST) (u.path ?: "") else u.toString()
                addLog(ConsoleMessage.MessageLevel.ERROR, "Gagal memuat $name (HTTP ${errorResponse?.statusCode})", null, 0)
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                val u = request?.url ?: return
                if (u.path == "/favicon.ico") return
                addLog(ConsoleMessage.MessageLevel.ERROR, "Gagal memuat $u: ${error?.description}", null, 0)
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (b.webView.canGoBack()) b.webView.goBack() else finish()
            }
        })

        b.webView.loadUrl("https://$HOST/" + Uri.encode(rel, "/"))
    }

    override fun onDestroy() {
        if (::b.isInitialized) b.webView.destroy()
        super.onDestroy()
    }

    // ---------- Console ----------

    private fun addLog(level: ConsoleMessage.MessageLevel?, msg: String, src: String?, line: Int) {
        val color = when (level) {
            ConsoleMessage.MessageLevel.ERROR -> 0xFFF38BA8.toInt()
            ConsoleMessage.MessageLevel.WARNING -> 0xFFF9E2AF.toInt()
            ConsoleMessage.MessageLevel.DEBUG, ConsoleMessage.MessageLevel.TIP -> 0xFF6C7086.toInt()
            else -> 0xFFCDD6F4.toInt()
        }
        if (level == ConsoleMessage.MessageLevel.ERROR) errorCount++

        val where = (src ?: "").removePrefix("https://$HOST/")
        val text = if (where.isNotEmpty() && line > 0) "$msg\n   ↳ $where:$line" else msg

        val tv = TextView(this)
        tv.text = text
        tv.setTextColor(color)
        tv.textSize = 12f
        tv.typeface = Typeface.MONOSPACE
        tv.setTextIsSelectable(true)
        tv.setPadding(dp(4), dp(3), dp(4), dp(3))
        b.consoleList.addView(tv)
        if (b.consoleList.childCount > MAX_LOGS) b.consoleList.removeViewAt(0)

        updateConsoleTitle()
        b.consoleScroll.post { b.consoleScroll.scrollTo(0, b.consoleList.height) }
    }

    private fun clearLogs() {
        b.consoleList.removeAllViews()
        errorCount = 0
        updateConsoleTitle()
    }

    private fun updateConsoleTitle() {
        b.consoleTitle.text = if (errorCount > 0) "Console — $errorCount error" else "Console"
        b.toolbar.menu.findItem(R.id.action_console)?.title =
            if (errorCount > 0) "Console ($errorCount)" else "Console"
    }

    // ---------- Server file lokal ----------

    private fun serve(uri: Uri): WebResourceResponse? {
        if (uri.host != HOST) return null
        val base = root ?: return notFound()
        val rel = (uri.path ?: "/").trimStart('/')
        var f = try {
            File(base, rel).canonicalFile
        } catch (e: Exception) {
            return notFound()
        }
        if (f.path != base.path && !f.path.startsWith(base.path + File.separator)) return notFound()
        if (f.isDirectory) f = File(f, "index.html")
        if (!f.isFile) return notFound()

        val mime = mimeFor(f.extension.lowercase())
        val isText = mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json") || mime.contains("xml")
        return try {
            WebResourceResponse(mime, if (isText) "UTF-8" else null, FileInputStream(f))
        } catch (e: Exception) {
            notFound()
        }
    }

    private fun notFound() = WebResourceResponse(
        "text/plain", "UTF-8", 404, "Not Found", emptyMap(),
        ByteArrayInputStream("404 Not Found".toByteArray())
    )

    private fun mimeFor(ext: String): String = when (ext) {
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "js", "mjs" -> "application/javascript"
        "json" -> "application/json"
        "svg" -> "image/svg+xml"
        "txt" -> "text/plain"
        "wasm" -> "application/wasm"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}
