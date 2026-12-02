package com.example.codeeditor

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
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
    }

    private lateinit var b: ActivityPreviewBinding
    private var root: File? = null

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
        b.toolbar.setOnMenuItemClickListener {
            if (it.itemId == R.id.action_reload) {
                b.webView.reload()
                true
            } else false
        }

        WebView.setWebContentsDebuggingEnabled(true)
        b.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = false
        }
        b.webView.webChromeClient = WebChromeClient()
        b.webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url ?: return null
                return serve(uri)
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

        val ext = f.extension.lowercase()
        val mime = mimeFor(ext)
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
