package com.example.codeeditor

import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.example.codeeditor.databinding.ActivityPreviewBinding
import java.io.File

/** Preview layar penuh (dibuka dari tombol fullscreen di panel preview). */
class PreviewActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROOT = "root"
        const val EXTRA_PATH = "path"
    }

    private lateinit var b: ActivityPreviewBinding
    private var panel: PreviewPanel? = null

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

        b.toolbar.title = rel
        b.toolbar.setNavigationOnClickListener { finish() }

        val p = PreviewPanel(this, b.panel)
        p.showClose(false)
        p.showFullscreen(false)
        p.load(File(rootPath), rel)
        panel = p

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (panel?.handleBack() != true) finish()
            }
        })
    }

    override fun onDestroy() {
        panel?.destroy()
        super.onDestroy()
    }
}
