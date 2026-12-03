package com.example.codeeditor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.Uri
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import com.example.codeeditor.databinding.ViewPreviewPanelBinding
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream

/** Panel preview (WebView + console). Dipakai di layar penuh (PreviewActivity) dan split di editor. */
class PreviewPanel(private val ctx: Context, private val v: ViewPreviewPanelBinding) {

    companion object {
        private const val HOST = "app.local"
        private const val MAX_LOGS = 300
    }

    private var root: File? = null
    private var errorCount = 0
    private var modeIdx = 0
    private val modes = listOf(
        Pair("Penuh", 0), Pair("HP 360", 360), Pair("Tablet 768", 768), Pair("PC 1280", 1280)
    )

    var currentPath: String? = null
        private set
    var onClose: (() -> Unit)? = null
    var onFullscreen: (() -> Unit)? = null

    init {
        setup()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setup() {
        v.panelReload.setOnClickListener { reload() }
        v.panelConsole.setOnClickListener {
            v.consolePanel.visibility = if (v.consolePanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        v.panelFullscreen.setOnClickListener { onFullscreen?.invoke() }
        v.panelClose.setOnClickListener { onClose?.invoke() }
        v.consoleClose.setOnClickListener { v.consolePanel.visibility = View.GONE }
        v.consoleClear.setOnClickListener { clearLogs() }
        v.panelDevice.setOnClickListener {
            modeIdx = (modeIdx + 1) % modes.size
            applyDevice()
        }
        v.webContainer.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) applyDevice()
        }
        updateConsoleTitle()

        WebView.setWebContentsDebuggingEnabled(true)
        v.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = false
        }

        v.webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                if (m != null) addLog(m.messageLevel(), m.message() ?: "", m.sourceId(), m.lineNumber())
                return true
            }
        }

        v.webView.webViewClient = object : WebViewClient() {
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
    }

    fun showClose(show: Boolean) {
        v.panelClose.visibility = if (show) View.VISIBLE else View.GONE
    }

    fun showFullscreen(show: Boolean) {
        v.panelFullscreen.visibility = if (show) View.VISIBLE else View.GONE
    }

    fun load(projectRoot: File, rel: String) {
        root = projectRoot.canonicalFile
        currentPath = rel
        v.panelTitle.text = rel
        v.webView.loadUrl("https://$HOST/" + Uri.encode(rel, "/"))
    }

    fun reload() {
        if (currentPath != null) v.webView.reload()
    }

    fun stop() {
        currentPath = null
        v.webView.loadUrl("about:blank")
    }

    fun handleBack(): Boolean {
        return if (v.webView.canGoBack()) {
            v.webView.goBack()
            true
        } else false
    }

    fun destroy() {
        v.webView.destroy()
    }

    /** Simulasi lebar layar: WebView dibuat selebar N dp lalu diperkecil agar muat di panel. */
    private fun applyDevice() {
        val c = v.webContainer
        val cw = c.width
        val ch = c.height
        if (cw <= 0 || ch <= 0) return
        val mode = modes[modeIdx]
        v.panelDevice.text = mode.first
        val lp = v.webView.layoutParams as FrameLayout.LayoutParams
        if (mode.second == 0) {
            lp.width = FrameLayout.LayoutParams.MATCH_PARENT
            lp.height = FrameLayout.LayoutParams.MATCH_PARENT
            v.webView.scaleX = 1f
            v.webView.scaleY = 1f
            v.webView.translationX = 0f
        } else {
            val targetW = (mode.second * ctx.resources.displayMetrics.density).toInt()
            val s = minOf(1f, cw.toFloat() / targetW)
            lp.width = targetW
            lp.height = (ch / s).toInt()
            v.webView.pivotX = 0f
            v.webView.pivotY = 0f
            v.webView.scaleX = s
            v.webView.scaleY = s
            v.webView.translationX = (cw - targetW * s) / 2f
        }
        v.webView.layoutParams = lp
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

        val tv = TextView(ctx)
        tv.text = text
        tv.setTextColor(color)
        tv.textSize = 12f
        tv.typeface = Typeface.MONOSPACE
        tv.setTextIsSelectable(true)
        tv.setPadding(ctx.dp(4), ctx.dp(3), ctx.dp(4), ctx.dp(3))
        v.consoleList.addView(tv)
        if (v.consoleList.childCount > MAX_LOGS) v.consoleList.removeViewAt(0)

        updateConsoleTitle()
        v.consoleScroll.post { v.consoleScroll.scrollTo(0, v.consoleList.height) }
    }

    private fun clearLogs() {
        v.consoleList.removeAllViews()
        errorCount = 0
        updateConsoleTitle()
    }

    private fun updateConsoleTitle() {
        v.consoleTitle.text = if (errorCount > 0) "Console — $errorCount error" else "Console"
        v.panelConsole.text = if (errorCount > 0) "Console ($errorCount)" else "Console"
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
