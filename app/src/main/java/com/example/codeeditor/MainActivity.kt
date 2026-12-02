package com.example.codeeditor

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.codeeditor.databinding.ActivityMainBinding
import com.example.codeeditor.databinding.ItemTabBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var adapter: FileTreeAdapter

    private val tabs = ArrayList<EditorTab>()
    private var current: EditorTab? = null
    private var projectRoot: File? = null
    private var loading = false

    private val handler = Handler(Looper.getMainLooper())
    private val highlightRunnable = Runnable { highlight() }
    private val autosaveRunnable = Runnable {
        val t = current
        if (t != null && t.modified) save(t)
    }
    private var autosave = true
    private val highlightGen = AtomicInteger(0)
    private val highlightExecutor = Executors.newSingleThreadExecutor { r -> Thread(null, r, "highlight", 8L * 1024 * 1024) }
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val highlightMax = 150_000
    private val prefs by lazy { getSharedPreferences("prefs", MODE_PRIVATE) }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onFolderPicked(uri)
    }

    private val allFilesLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (hasStorageAccess()) pickFolder.launch(null)
        else toast("Izin akses semua file dibutuhkan untuk membuka project")
    }

    private val legacyPermLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasStorageAccess()) pickFolder.launch(null)
        else toast("Izin penyimpanan ditolak")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        adapter = FileTreeAdapter(
            onFileClick = { f ->
                b.drawer.closeDrawer(GravityCompat.START)
                openFile(f)
            },
            onLongClick = { f -> showFileMenu(f) }
        )
        b.fileList.layoutManager = LinearLayoutManager(this)
        b.fileList.adapter = adapter

        b.toolbar.setNavigationOnClickListener { b.drawer.openDrawer(GravityCompat.START) }
        b.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_save -> {
                    current?.let { save(it) }
                    true
                }
                R.id.action_run -> {
                    runCurrent()
                    true
                }
                R.id.action_save_all -> {
                    saveAll()
                    true
                }
                R.id.action_autosave -> {
                    autosave = !autosave
                    item.isChecked = autosave
                    prefs.edit().putBoolean("autosave", autosave).apply()
                    if (autosave) current?.let { if (it.modified) save(it) }
                    true
                }
                R.id.action_new_file -> {
                    val r = projectRoot
                    if (r == null) toast("Pilih folder project dulu")
                    else askName("File baru") { n -> createIn(r, n, false) }
                    true
                }
                R.id.action_new_folder -> {
                    val r = projectRoot
                    if (r == null) toast("Pilih folder project dulu")
                    else askName("Folder baru") { n -> createIn(r, n, true) }
                    true
                }
                else -> false
            }
        }

        b.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                showTab(tab?.tag as? EditorTab)
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        b.editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (loading) return
                val t = current ?: return
                if (!t.modified) {
                    t.modified = true
                    updateTabTitle(t)
                }
                highlightGen.incrementAndGet()
                handler.removeCallbacks(highlightRunnable)
                handler.postDelayed(highlightRunnable, 250)
                if (autosave) {
                    handler.removeCallbacks(autosaveRunnable)
                    handler.postDelayed(autosaveRunnable, 1500)
                }
            }
        })

        b.btnOpenFolder.setOnClickListener { requestStorageThenPick() }
        buildSymbolBar()
        autosave = prefs.getBoolean("autosave", true)
        b.toolbar.menu.findItem(R.id.action_autosave)?.isChecked = autosave
        updateRunVisibility()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (b.drawer.isDrawerOpen(GravityCompat.START)) {
                    b.drawer.closeDrawer(GravityCompat.START)
                } else {
                    finish()
                }
            }
        })

        val last = prefs.getString("root", null)
        if (last != null && hasStorageAccess() && File(last).isDirectory) {
            openProject(File(last))
        } else {
            b.drawer.post { b.drawer.openDrawer(GravityCompat.START) }
        }
    }

    override fun onStop() {
        saveAll()
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        highlightGen.incrementAndGet()
        highlightExecutor.shutdownNow()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    // ---------- Izin & pemilihan folder ----------

    private fun hasStorageAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestStorageThenPick() {
        if (hasStorageAccess()) {
            pickFolder.launch(null)
            return
        }
        if (Build.VERSION.SDK_INT >= 30) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Izin akses file")
                .setMessage("Aplikasi butuh izin \"Akses semua file\" agar bisa membaca dan menyimpan file project. Aktifkan di layar berikutnya, lalu kembali ke aplikasi.")
                .setPositiveButton("Lanjut") { _, _ ->
                    val i = Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    allFilesLauncher.launch(i)
                }
                .setNegativeButton("Batal", null)
                .show()
        } else {
            legacyPermLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    private fun onFolderPicked(uri: Uri) {
        val dir = uriToFile(uri)
        if (dir == null || !dir.isDirectory) {
            toast("Hanya folder di penyimpanan internal yang didukung")
            return
        }
        openProject(dir)
    }

    private fun uriToFile(uri: Uri): File? {
        val docId = try {
            DocumentsContract.getTreeDocumentId(uri)
        } catch (e: Exception) {
            return null
        }
        val parts = docId.split(":", limit = 2)
        if (parts[0] != "primary") return null
        val rel = parts.getOrNull(1) ?: ""
        return File(Environment.getExternalStorageDirectory(), rel)
    }

    private fun openProject(dir: File) {
        saveAll()
        for (t in tabs.toList()) doClose(t)
        projectRoot = dir
        prefs.edit().putString("root", dir.absolutePath).apply()
        b.projectName.text = dir.name
        adapter.setRoot(dir)
    }

    // ---------- Tab & file ----------

    private fun openFile(file: File) {
        val existing = tabs.firstOrNull { it.file.path == file.path }
        if (existing != null) {
            existing.tabRef?.select()
            return
        }
        if (file.length() > 2_000_000) {
            toast("File terlalu besar (maks 2 MB)")
            return
        }
        // baca file di thread terpisah supaya UI tidak hang
        ioExecutor.execute {
            val content = try {
                file.readText()
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (!isFinishing) {
                    if (content == null) {
                        toast("Gagal membuka file")
                    } else if (content.indexOf('\u0000') >= 0) {
                        toast("Ini bukan file teks")
                    } else {
                        addTab(file, content)
                    }
                }
            }
        }
    }

    private fun addTab(file: File, content: String) {
        val existing = tabs.firstOrNull { it.file.path == file.path }
        if (existing != null) {
            existing.tabRef?.select()
            return
        }
        val tab = EditorTab(file)
        tab.text = content
        val tb = ItemTabBinding.inflate(layoutInflater)
        tb.tabTitle.text = file.name
        tb.tabClose.setOnClickListener { closeTab(tab) }
        val t = b.tabs.newTab()
        t.customView = tb.root
        t.tag = tab
        tab.view = tb
        tab.tabRef = t
        tabs.add(tab)
        b.tabs.addTab(t, true)
    }

    private fun showTab(tab: EditorTab?) {
        val old = current
        if (old != null && old !== tab && tabs.contains(old)) {
            old.text = b.editor.text.toString()
            if (autosave && old.modified) save(old)
        }
        current = tab
        handler.removeCallbacks(autosaveRunnable)
        handler.removeCallbacks(highlightRunnable)
        highlightGen.incrementAndGet()
        b.toolbar.title = tab?.file?.name ?: "Code Editor"
        updateRunVisibility()
        if (tab == null) {
            b.editor.visibility = View.GONE
            b.symbolScroll.visibility = View.GONE
            b.emptyView.visibility = View.VISIBLE
            return
        }
        b.emptyView.visibility = View.GONE
        b.editor.visibility = View.VISIBLE
        b.symbolScroll.visibility = View.VISIBLE
        loading = true
        b.editor.setText(tab.text)
        loading = false
        if (tab.text.length > highlightMax) toast("File besar: syntax highlight dimatikan")
        highlight()
    }

    private fun updateRunVisibility() {
        val ext = current?.file?.extension?.lowercase() ?: ""
        val canRun = ext == "html" || ext == "htm" || ext == "css" || ext == "js" || ext == "mjs"
        b.toolbar.menu.findItem(R.id.action_run)?.isVisible = canRun
    }

    private fun updateTabTitle(tab: EditorTab) {
        tab.view?.tabTitle?.text = (if (tab.modified) "● " else "") + tab.file.name
    }

    private fun closeTab(tab: EditorTab) {
        if (tab === current) tab.text = b.editor.text.toString()
        if (tab.modified && autosave) {
            if (save(tab)) doClose(tab)
        } else if (tab.modified) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Simpan perubahan?")
                .setMessage(tab.file.name)
                .setPositiveButton("Simpan") { _, _ ->
                    if (save(tab)) doClose(tab)
                }
                .setNegativeButton("Buang") { _, _ -> doClose(tab) }
                .setNeutralButton("Batal", null)
                .show()
        } else {
            doClose(tab)
        }
    }

    private fun doClose(tab: EditorTab) {
        tabs.remove(tab)
        tab.tabRef?.let { b.tabs.removeTab(it) }
        if (tabs.isEmpty()) showTab(null)
    }

    private fun save(tab: EditorTab): Boolean {
        if (tab === current) tab.text = b.editor.text.toString()
        return try {
            tab.file.writeText(tab.text)
            tab.modified = false
            updateTabTitle(tab)
            true
        } catch (e: Exception) {
            toast("Gagal menyimpan: ${e.message}")
            false
        }
    }

    private fun saveAll() {
        for (t in tabs.toList()) {
            if (t.modified || t === current) {
                if (t === current) t.text = b.editor.text.toString()
                if (t.modified) save(t)
            }
        }
    }

    private fun highlight() {
        val t = current ?: return
        val gen = highlightGen.incrementAndGet()
        val e = b.editor.text
        if (e.length > highlightMax) {
            Highlighter.clear(e)
            return
        }
        val ext = t.file.extension.lowercase()
        val text = e.toString()
        highlightExecutor.execute {
            val spans = Highlighter.compute(text, ext) { highlightGen.get() != gen }
            if (spans != null) {
                runOnUiThread {
                    if (!isFinishing && gen == highlightGen.get()) {
                        Highlighter.applySpans(b.editor.text, spans)
                    }
                }
            }
        }
    }

    // ---------- Run ----------

    private fun runCurrent() {
        val tab = current
        val root = projectRoot
        if (tab == null || root == null) {
            toast("Buka file dari project dulu")
            return
        }
        saveAll()
        val file = tab.file
        when (file.extension.lowercase()) {
            "html", "htm" -> preview(root, file)
            "css", "js", "mjs" -> {
                val target = listOfNotNull(
                    file.parentFile?.let { File(it, "index.html") },
                    File(root, "index.html")
                ).firstOrNull { it.isFile }
                if (target != null) preview(root, target)
                else toast("Buat index.html yang memuat file ini, lalu jalankan")
            }
            else -> toast("Tipe file ini tidak bisa dijalankan")
        }
    }

    private fun preview(root: File, file: File) {
        val rel = try {
            file.relativeTo(root).path.replace(File.separatorChar, '/')
        } catch (e: Exception) {
            toast("File di luar folder project")
            return
        }
        val i = Intent(this, PreviewActivity::class.java)
            .putExtra(PreviewActivity.EXTRA_ROOT, root.absolutePath)
            .putExtra(PreviewActivity.EXTRA_PATH, rel)
        startActivity(i)
    }

    // ---------- Operasi file (tekan lama di tree) ----------

    private fun showFileMenu(file: File) {
        val dir = (if (file.isDirectory) file else file.parentFile) ?: return
        val items = arrayOf("File baru", "Folder baru", "Ganti nama", "Hapus")
        MaterialAlertDialogBuilder(this)
            .setTitle(file.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> askName("File baru") { n -> createIn(dir, n, false) }
                    1 -> askName("Folder baru") { n -> createIn(dir, n, true) }
                    2 -> askName("Ganti nama", file.name) { n -> rename(file, n) }
                    3 -> confirmDelete(file)
                }
            }
            .show()
    }

    private fun askName(title: String, initial: String = "", onOk: (String) -> Unit) {
        val input = EditText(this)
        input.setSingleLine()
        input.setText(initial)
        input.setSelection(input.text.length)
        val box = FrameLayout(this)
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(input)
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val n = input.text.toString().trim()
                if (n.isNotEmpty() && !n.contains('/')) onOk(n)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun createIn(dir: File, name: String, isDir: Boolean) {
        val f = File(dir, name)
        if (f.exists()) {
            toast("Sudah ada")
            return
        }
        val ok = try {
            if (isDir) f.mkdirs() else f.createNewFile()
        } catch (e: IOException) {
            false
        }
        if (!ok) {
            toast("Gagal membuat")
            return
        }
        adapter.refresh(dir)
        if (!isDir) openFile(f)
    }

    private fun rename(file: File, newName: String) {
        val target = File(file.parentFile, newName)
        if (target.exists()) {
            toast("Sudah ada")
            return
        }
        if (!file.renameTo(target)) {
            toast("Gagal mengganti nama")
            return
        }
        for (t in tabs) {
            val p = t.file.path
            if (p == file.path || p.startsWith(file.path + File.separator)) {
                t.file = File(target.path + p.removePrefix(file.path))
                updateTabTitle(t)
            }
        }
        if (current != null) {
            b.toolbar.title = current?.file?.name
            updateRunVisibility()
            highlight()
        }
        adapter.refresh()
    }

    private fun confirmDelete(file: File) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Hapus ${file.name}?")
            .setMessage("Tidak bisa dibatalkan.")
            .setPositiveButton("Hapus") { _, _ ->
                val affected = tabs.filter {
                    it.file.path == file.path || it.file.path.startsWith(file.path + File.separator)
                }
                for (t in affected) doClose(t)
                if (!file.deleteRecursively()) toast("Sebagian file gagal dihapus")
                adapter.refresh()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------- Bar simbol ----------

    private fun buildSymbolBar() {
        val syms = listOf(
            "TAB", "{", "}", "(", ")", "[", "]", "<", ">", "\"", "'", ";", ":",
            "=", "/", "$", "!", "&", "|", "#", "+", "-", "*", "_"
        )
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        for (s in syms) {
            val v = TextView(this)
            v.text = if (s == "TAB") "⇥" else s
            v.setTextColor(0xFFCDD6F4.toInt())
            v.textSize = 16f
            v.gravity = Gravity.CENTER
            v.minWidth = dp(40)
            v.minHeight = dp(40)
            v.setBackgroundResource(tv.resourceId)
            v.setOnClickListener { insertText(if (s == "TAB") "  " else s) }
            b.symbolBar.addView(
                v,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40))
            )
        }
    }

    private fun insertText(text: String) {
        if (current == null) return
        val e = b.editor.text
        val a = maxOf(b.editor.selectionStart, 0)
        val z = maxOf(b.editor.selectionEnd, 0)
        val start = minOf(a, z)
        e.replace(start, maxOf(a, z), text)
        b.editor.setSelection(start + text.length)
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
