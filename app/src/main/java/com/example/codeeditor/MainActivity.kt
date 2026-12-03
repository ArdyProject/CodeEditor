package com.example.codeeditor

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.Editable
import android.text.InputFilter
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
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
import com.example.codeeditor.databinding.ViewPreviewPanelBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : AppCompatActivity() {

    companion object {
        private const val MAX_FILE_BYTES = 5_000_000L
        private const val MAX_EDIT_CHARS = 1_000_000
        private const val MAX_LINE = 10_000
        private const val CONTEXT_LINES = 40
        private const val MAX_WINDOW_CHARS = 80_000
        private const val FULL_DOC_MAX = 60_000
    }

    private lateinit var b: ActivityMainBinding
    private lateinit var adapter: FileTreeAdapter

    private val tabs = ArrayList<EditorTab>()
    private var current: EditorTab? = null
    private var projectRoot: File? = null
    private var loading = false

    // pengaturan
    private var autosave = true
    private var highlightOn = true
    private var autocompleteOn = true
    private var autoEditOn = true

    // penanda edit programatik
    private var applyingHistory = false
    private var skipFilter = false
    private var pendStart = 0
    private var pendOld = ""
    private var pendNew = ""

    // cari & ganti
    private var matchStart = -1
    private var matchEnd = -1
    private var findCase = false
    private val findSpan = BackgroundColorSpan(0x66F9E2AF)

    // preview langsung
    private var panel: PreviewPanel? = null
    private var previewRoot: View? = null

    private val handler = Handler(Looper.getMainLooper())
    private val highlightRunnable = Runnable { highlight() }
    private val suggestRunnable = Runnable { computeSuggestions() }
    private val autosaveRunnable = Runnable {
        val t = current
        if (t != null && t.modified) saveAsync(t, false)
    }
    private val reloadRunnable = Runnable {
        if (previewRoot?.visibility == View.VISIBLE) panel?.reload()
    }
    private val highlightGen = AtomicInteger(0)
    private val highlightExecutor =
        Executors.newSingleThreadExecutor { r -> Thread(null, r, "highlight", 8L * 1024 * 1024) }
    private val ioExecutor = Executors.newSingleThreadExecutor()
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
        b.toolbar.setOnMenuItemClickListener { item -> onMenu(item) }

        b.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                showTab(tab?.tag as? EditorTab)
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        // Filter: mode baca-saja, auto-indent, auto-close
        b.editor.filters = arrayOf(InputFilter { source, _, _, dest, dstart, dend ->
            val t = current
            if (!loading && t != null && t.readOnly) {
                dest.subSequence(dstart, dend)
            } else if (loading || applyingHistory || skipFilter || t == null || !autoEditOn) {
                null
            } else {
                val r = AutoEdit.handle(source, dest, dstart, dend, t.file.extension.lowercase())
                if (r == null) {
                    null
                } else {
                    val pos = r.cursor
                    b.editor.post { b.editor.setSelection(minOf(pos, b.editor.length())) }
                    r.text
                }
            }
        })

        b.editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (loading || applyingHistory) return
                if (current?.readOnly == true) return
                pendStart = start
                pendOld = if (s != null && count > 0) s.subSequence(start, start + count).toString() else ""
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (loading || applyingHistory) return
                pendNew = if (s != null && count > 0) s.subSequence(start, start + count).toString() else ""
            }

            override fun afterTextChanged(s: Editable?) {
                if (loading) return
                val t = current ?: return
                if (t.readOnly) return
                if (!applyingHistory) {
                    if (pendOld == pendNew) return
                    t.history.record(pendStart, pendOld, pendNew)
                }
                t.version++
                highlightGen.incrementAndGet()
                if (!t.modified) {
                    t.modified = true
                    updateTabTitle(t)
                }
                if (matchStart >= 0 && !skipFilter) {
                    matchStart = -1
                    matchEnd = -1
                }
                b.editor.refreshGutter()
                updateUndoRedoState()
                scheduleHighlight(200)
                if (!applyingHistory) scheduleSuggest()
                if (autosave) {
                    handler.removeCallbacks(autosaveRunnable)
                    handler.postDelayed(autosaveRunnable, 2000)
                }
            }
        })

        // Highlight hanya area terlihat, khusus file besar
        b.editor.setOnScrollChangeListener { _, _, _, _, _ ->
            if (!loading && b.editor.length() > FULL_DOC_MAX) scheduleHighlight(100)
        }

        b.btnOpenFolder.setOnClickListener { requestStorageThenPick() }
        buildSymbolBar()
        setupFindBar()
        loadSettings()
        updateRunVisibility()
        updateUndoRedoState()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (b.drawer.isDrawerOpen(GravityCompat.START)) {
                    b.drawer.closeDrawer(GravityCompat.START)
                } else if (b.findBar.visibility == View.VISIBLE) {
                    closeFind()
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

        showCrashReportIfAny()
    }

    private fun loadSettings() {
        autosave = prefs.getBoolean("autosave", true)
        highlightOn = prefs.getBoolean("highlight", true)
        autocompleteOn = prefs.getBoolean("autocomplete", true)
        autoEditOn = prefs.getBoolean("autoedit", true)
        val menu = b.toolbar.menu
        menu.findItem(R.id.action_autosave)?.isChecked = autosave
        menu.findItem(R.id.action_highlight)?.isChecked = highlightOn
        menu.findItem(R.id.action_autocomplete)?.isChecked = autocompleteOn
        menu.findItem(R.id.action_autoedit)?.isChecked = autoEditOn

        val lineNo = prefs.getBoolean("lineNumbers", true)
        menu.findItem(R.id.action_linenumbers)?.isChecked = lineNo
        val px = prefs.getFloat("fontPx", 0f)
        if (px > 0f) b.editor.setTextSizePx(px)
        b.editor.onZoomFinished = { v -> prefs.edit().putFloat("fontPx", v).apply() }
        b.editor.showLineNumbers = lineNo
        b.editor.refreshGutter(true)
    }

    private fun toggleItem(item: MenuItem, key: String, currentValue: Boolean): Boolean {
        val v = !currentValue
        item.isChecked = v
        prefs.edit().putBoolean(key, v).apply()
        return v
    }

    private fun onMenu(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_undo -> doUndo()
            R.id.action_redo -> doRedo()
            R.id.action_save -> current?.let { saveAsync(it, true) }
            R.id.action_run -> runCurrent()
            R.id.action_find -> toggleFind()
            R.id.action_format -> formatCurrent()
            R.id.action_save_all -> saveAll()
            R.id.action_autosave -> {
                autosave = toggleItem(item, "autosave", autosave)
                if (autosave) current?.let { if (it.modified) saveAsync(it, false) }
            }
            R.id.action_highlight -> {
                highlightOn = toggleItem(item, "highlight", highlightOn)
                if (highlightOn) scheduleHighlight(10) else Highlighter.clear(b.editor.text)
            }
            R.id.action_autocomplete -> {
                autocompleteOn = toggleItem(item, "autocomplete", autocompleteOn)
                if (!autocompleteOn) hideSuggestions()
            }
            R.id.action_autoedit -> autoEditOn = toggleItem(item, "autoedit", autoEditOn)
            R.id.action_linenumbers -> {
                val v = toggleItem(item, "lineNumbers", b.editor.showLineNumbers)
                b.editor.showLineNumbers = v
            }
            R.id.action_new_file -> {
                val r = projectRoot
                if (r == null) toast("Pilih folder project dulu")
                else askName("File baru") { n -> createIn(r, n, false) }
            }
            R.id.action_new_folder -> {
                val r = projectRoot
                if (r == null) toast("Pilih folder project dulu")
                else askName("Folder baru") { n -> createIn(r, n, true) }
            }
            else -> return false
        }
        return true
    }

    override fun onStop() {
        saveAll()
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        highlightGen.incrementAndGet()
        highlightExecutor.shutdownNow()
        ioExecutor.shutdown()
        panel?.destroy()
        super.onDestroy()
    }

    // ---------- Laporan crash ----------

    private fun showCrashReportIfAny() {
        val f = File(filesDir, "crash.txt")
        if (!f.exists()) return
        val txt = try {
            f.readText().take(5000)
        } catch (e: Exception) {
            ""
        }
        f.delete()
        if (txt.isBlank()) return
        val tv = TextView(this)
        tv.text = txt
        tv.setTextIsSelectable(true)
        tv.textSize = 11f
        tv.typeface = Typeface.MONOSPACE
        tv.setPadding(dp(16), dp(8), dp(16), dp(8))
        val sv = ScrollView(this)
        sv.addView(tv)
        MaterialAlertDialogBuilder(this)
            .setTitle("Aplikasi sempat crash")
            .setView(sv)
            .setPositiveButton("Salin") { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("crash", txt))
                toast("Disalin, kirim ke Claude")
            }
            .setNegativeButton("Tutup", null)
            .show()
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
        closeLivePreview()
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
        if (file.length() > MAX_FILE_BYTES) {
            toast("File terlalu besar (maks 5 MB)")
            return
        }
        ioExecutor.execute {
            var raw: String? = null
            try {
                raw = file.readText()
            } catch (e: Throwable) {
                // raw tetap null
            }
            val content = raw
            if (content == null) {
                runOnUiThread { toast("Gagal membuka file") }
            } else if (content.indexOf('\u0000') >= 0) {
                runOnUiThread { toast("Ini bukan file teks") }
            } else {
                val folded = TextFolder.fold(content)
                var text = folded.text
                var readOnly = false
                if (text.length > MAX_EDIT_CHARS || TextFolder.maxLineLength(text) > MAX_LINE) {
                    readOnly = true
                    text = TextFolder.makeReadable(text)
                }
                val finalText = text
                val ro = readOnly
                val blobs = if (ro) emptyList() else folded.blobs
                runOnUiThread {
                    if (!isFinishing) addTab(file, finalText, blobs, ro)
                }
            }
        }
    }

    private fun addTab(file: File, content: String, blobs: List<String>, readOnly: Boolean) {
        val existing = tabs.firstOrNull { it.file.path == file.path }
        if (existing != null) {
            existing.tabRef?.select()
            return
        }
        val tab = EditorTab(file)
        tab.text = content
        tab.blobs = blobs
        tab.readOnly = readOnly
        val tb = ItemTabBinding.inflate(layoutInflater)
        tab.view = tb
        updateTabTitle(tab)
        tb.tabClose.setOnClickListener { closeTab(tab) }
        val t = b.tabs.newTab()
        t.customView = tb.root
        t.tag = tab
        tab.tabRef = t
        tabs.add(tab)
        if (readOnly) {
            toast("File besar / baris sangat panjang: dibuka mode baca-saja agar ringan")
        } else if (blobs.isNotEmpty()) {
            toast("Data base64 panjang dilipat agar ringan (tetap utuh saat disimpan)")
        }
        b.tabs.addTab(t, true)
    }

    private fun showTab(tab: EditorTab?) {
        val old = current
        if (old != null && old !== tab && tabs.contains(old) && !old.readOnly) {
            old.text = b.editor.text.toString()
            if (autosave && old.modified) saveAsync(old, false)
        }
        current = tab
        handler.removeCallbacks(autosaveRunnable)
        handler.removeCallbacks(highlightRunnable)
        highlightGen.incrementAndGet()
        hideSuggestions()
        matchStart = -1
        matchEnd = -1
        b.toolbar.title = tab?.file?.name ?: "Code Editor"
        b.toolbar.subtitle = if (tab != null && tab.readOnly) "Mode baca-saja" else null
        updateRunVisibility()
        updateUndoRedoState()
        if (tab == null) {
            b.editor.visibility = View.GONE
            b.bottomBar.visibility = View.GONE
            b.emptyView.visibility = View.VISIBLE
            return
        }
        b.emptyView.visibility = View.GONE
        b.editor.visibility = View.VISIBLE
        b.bottomBar.visibility = if (tab.readOnly) View.GONE else View.VISIBLE
        b.editor.setShowSoftInputOnFocus(!tab.readOnly)
        loading = true
        b.editor.setText(tab.text)
        b.editor.scrollTo(0, 0)
        loading = false
        b.editor.refreshGutter()
        Highlighter.clear(b.editor.text)
        scheduleHighlight(60)
        followLivePreview(tab)
    }

    private fun updateRunVisibility() {
        val ext = current?.file?.extension?.lowercase() ?: ""
        val canRun = ext == "html" || ext == "htm" || ext == "css" || ext == "js" || ext == "mjs"
        b.toolbar.menu.findItem(R.id.action_run)?.isVisible = canRun
    }

    private fun updateTabTitle(tab: EditorTab) {
        val prefix = if (tab.readOnly) "🔒 " else if (tab.modified) "● " else ""
        tab.view?.tabTitle?.text = prefix + tab.file.name
    }

    private fun closeTab(tab: EditorTab) {
        if (tab === current && !tab.readOnly) tab.text = b.editor.text.toString()
        if (tab.modified && autosave) {
            if (saveSync(tab)) doClose(tab)
        } else if (tab.modified) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Simpan perubahan?")
                .setMessage(tab.file.name)
                .setPositiveButton("Simpan") { _, _ ->
                    if (saveSync(tab)) doClose(tab)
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

    // ---------- Simpan ----------

    private fun onSaved() {
        if (previewRoot?.visibility == View.VISIBLE && panel?.currentPath != null) {
            handler.removeCallbacks(reloadRunnable)
            handler.postDelayed(reloadRunnable, 300)
        }
    }

    private fun saveAsync(tab: EditorTab, announce: Boolean) {
        if (tab.readOnly) return
        if (tab === current) tab.text = b.editor.text.toString()
        val text = TextFolder.unfold(tab.text, tab.blobs)
        val v = tab.version
        val file = tab.file
        ioExecutor.execute {
            val ok = try {
                file.writeText(text)
                true
            } catch (e: Throwable) {
                false
            }
            runOnUiThread {
                if (ok) {
                    if (tab.version == v) {
                        tab.modified = false
                        updateTabTitle(tab)
                    }
                    if (announce) toast("Tersimpan")
                    onSaved()
                } else {
                    toast("Gagal menyimpan ${file.name}")
                }
            }
        }
    }

    private fun saveSync(tab: EditorTab): Boolean {
        if (tab.readOnly) return true
        if (tab === current) tab.text = b.editor.text.toString()
        try {
            ioExecutor.submit(Runnable { }).get()
        } catch (e: Exception) {
            // abaikan
        }
        return try {
            tab.file.writeText(TextFolder.unfold(tab.text, tab.blobs))
            tab.modified = false
            updateTabTitle(tab)
            onSaved()
            true
        } catch (e: Throwable) {
            toast("Gagal menyimpan: ${e.message}")
            false
        }
    }

    private fun saveAll() {
        for (t in tabs.toList()) {
            if (t.modified) saveSync(t)
        }
    }

    // ---------- Syntax highlight ----------

    private fun scheduleHighlight(delayMs: Long) {
        handler.removeCallbacks(highlightRunnable)
        handler.postDelayed(highlightRunnable, delayMs)
    }

    private fun highlight() {
        val t = current ?: return
        val ed = b.editor
        if (t.readOnly || !highlightOn) {
            Highlighter.clear(ed.text)
            return
        }
        val l = ed.layout
        if (l == null || l.lineCount == 0) {
            if (ed.visibility == View.VISIBLE) scheduleHighlight(120)
            return
        }
        val gen = highlightGen.incrementAndGet()
        val total = ed.text.length
        var ws = 0
        var we = total
        if (total > FULL_DOC_MAX) {
            val top = ed.scrollY
            val bottom = top + ed.height
            val lines = l.lineCount
            val first = maxOf(l.getLineForVertical(top) - CONTEXT_LINES, 0)
            val last = minOf(l.getLineForVertical(bottom) + CONTEXT_LINES, lines - 1)
            ws = l.getLineStart(first)
            we = minOf(l.getLineEnd(last), total)
            if (we <= ws || we - ws > MAX_WINDOW_CHARS) {
                Highlighter.clear(ed.text)
                return
            }
        }
        val offset = ws
        val ext = t.file.extension.lowercase()
        val chunk = ed.text.subSequence(ws, we).toString()
        highlightExecutor.execute {
            val spans = Highlighter.compute(chunk, ext) { highlightGen.get() != gen }
            if (spans != null) {
                for (s in spans) {
                    s[0] += offset
                    s[1] += offset
                }
                runOnUiThread {
                    if (!isFinishing && gen == highlightGen.get()) {
                        Highlighter.applySpans(b.editor.text, spans)
                    }
                }
            }
        }
    }

    // ---------- Undo / Redo ----------

    private fun doUndo() {
        val t = current ?: return
        if (t.readOnly) return
        val ed = t.history.popUndo() ?: return
        applyEdit(ed.start, ed.new.length, ed.old)
    }

    private fun doRedo() {
        val t = current ?: return
        if (t.readOnly) return
        val ed = t.history.popRedo() ?: return
        applyEdit(ed.start, ed.old.length, ed.new)
    }

    private fun applyEdit(start: Int, removeLen: Int, insert: String) {
        val e = b.editor.text
        val s = start.coerceIn(0, e.length)
        val end = (start + removeLen).coerceIn(s, e.length)
        BaseInputConnection.removeComposingSpans(e)
        applyingHistory = true
        try {
            e.replace(s, end, insert)
        } finally {
            applyingHistory = false
        }
        b.editor.setSelection((s + insert.length).coerceAtMost(e.length))
        updateUndoRedoState()
    }

    private fun updateUndoRedoState() {
        val t = current
        val ok = t != null && !t.readOnly
        setMenuEnabled(R.id.action_undo, ok && t != null && t.history.canUndo)
        setMenuEnabled(R.id.action_redo, ok && t != null && t.history.canRedo)
    }

    private fun setMenuEnabled(id: Int, on: Boolean) {
        val item = b.toolbar.menu.findItem(id) ?: return
        item.isEnabled = on
        item.icon?.mutate()?.alpha = if (on) 255 else 70
    }

    // ---------- Cari & ganti ----------

    private fun setupFindBar() {
        b.btnFindClose.setOnClickListener { closeFind() }
        b.btnFindNext.setOnClickListener { doFind(true) }
        b.btnFindPrev.setOnClickListener { doFind(false) }
        b.btnFindCase.setOnClickListener {
            findCase = !findCase
            b.btnFindCase.setTextColor(if (findCase) 0xFFA6E3A1.toInt() else 0xFF89B4FA.toInt())
            doFind(true, true)
        }
        b.btnReplace.setOnClickListener { replaceCurrent() }
        b.btnReplaceAll.setOnClickListener { replaceAll() }
        b.findInput.setOnEditorActionListener { _, _, _ ->
            doFind(true)
            true
        }
        b.findInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                doFind(true, true)
            }
        })
    }

    private fun toggleFind() {
        if (current == null) {
            toast("Buka file dulu")
            return
        }
        if (b.findBar.visibility == View.VISIBLE) {
            closeFind()
            return
        }
        b.findBar.visibility = View.VISIBLE
        val ed = b.editor
        val a = ed.selectionStart
        val z = ed.selectionEnd
        if (a >= 0 && z > a && z - a < 100) {
            val sel = ed.text.subSequence(a, z).toString()
            if (!sel.contains('\n')) b.findInput.setText(sel)
        }
        b.findInput.requestFocus()
        b.findInput.setSelection(b.findInput.text.length)
        getSystemService(InputMethodManager::class.java)?.showSoftInput(b.findInput, 0)
    }

    private fun closeFind() {
        b.findBar.visibility = View.GONE
        clearMatch()
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(b.findInput.windowToken, 0)
        b.editor.requestFocus()
    }

    private fun clearMatch() {
        matchStart = -1
        matchEnd = -1
        b.editor.text.removeSpan(findSpan)
    }

    private fun doFind(forward: Boolean, keepPos: Boolean = false) {
        val q = b.findInput.text.toString()
        if (q.isEmpty() || current == null) {
            clearMatch()
            b.findCount.text = "0"
            return
        }
        val text = b.editor.text.toString()
        val ic = !findCase
        var idx: Int
        if (forward) {
            val from = if (keepPos && matchStart >= 0) matchStart
            else if (matchEnd >= 0) matchEnd
            else maxOf(b.editor.selectionEnd, 0)
            idx = text.indexOf(q, from, ic)
            if (idx < 0) idx = text.indexOf(q, 0, ic)
        } else {
            val from = if (matchStart > 0) matchStart - 1 else text.length
            idx = text.lastIndexOf(q, from, ic)
            if (idx < 0) idx = text.lastIndexOf(q, text.length, ic)
        }
        if (idx < 0) {
            clearMatch()
            b.findCount.text = "0"
            return
        }
        matchStart = idx
        matchEnd = idx + q.length
        b.editor.text.setSpan(findSpan, matchStart, matchEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        scrollToOffset(matchStart)
        updateFindCount(text, q, idx)
    }

    private fun scrollToOffset(offset: Int) {
        val l = b.editor.layout ?: return
        val y = l.getLineTop(l.getLineForOffset(offset))
        val visible = b.editor.height - b.editor.extendedPaddingTop - b.editor.extendedPaddingBottom
        val maxY = maxOf(0, l.height - visible)
        b.editor.scrollTo(0, (y - visible / 3).coerceIn(0, maxY))
    }

    private fun updateFindCount(text: String, q: String, idx: Int) {
        if (text.length > 500_000) {
            b.findCount.text = "•"
            return
        }
        var count = 0
        var cur = 0
        var pos = 0
        while (true) {
            val i = text.indexOf(q, pos, !findCase)
            if (i < 0) break
            count++
            if (i == idx) cur = count
            pos = i + maxOf(1, q.length)
            if (count >= 9999) break
        }
        b.findCount.text = "$cur/$count"
    }

    private fun replaceCurrent() {
        val t = current ?: return
        if (t.readOnly) {
            toast("File ini baca-saja")
            return
        }
        val q = b.findInput.text.toString()
        if (q.isEmpty()) return
        val e = b.editor.text
        if (matchStart < 0 || matchEnd > e.length) {
            doFind(true)
            return
        }
        val seg = e.subSequence(matchStart, matchEnd).toString()
        if (!seg.equals(q, ignoreCase = !findCase)) {
            doFind(true)
            return
        }
        val repl = b.replaceInput.text.toString()
        val s = matchStart
        e.removeSpan(findSpan)
        skipFilter = true
        try {
            e.replace(s, matchEnd, repl)
        } finally {
            skipFilter = false
        }
        matchStart = -1
        matchEnd = s + repl.length
        doFind(true)
    }

    private fun replaceAll() {
        val t = current ?: return
        if (t.readOnly) {
            toast("File ini baca-saja")
            return
        }
        val q = b.findInput.text.toString()
        if (q.isEmpty()) return
        val e = b.editor.text
        val s = e.toString()
        val out = s.replace(q, b.replaceInput.text.toString(), ignoreCase = !findCase)
        if (out == s) {
            toast("Tidak ada yang diganti")
            return
        }
        var count = 0
        var pos = 0
        while (true) {
            val i = s.indexOf(q, pos, !findCase)
            if (i < 0) break
            count++
            pos = i + maxOf(1, q.length)
        }
        e.removeSpan(findSpan)
        skipFilter = true
        try {
            e.replace(0, e.length, out)
        } finally {
            skipFilter = false
        }
        matchStart = -1
        matchEnd = -1
        b.findCount.text = "0"
        toast("$count diganti")
    }

    // ---------- Format kode ----------

    private fun formatCurrent() {
        val t = current
        if (t == null) {
            toast("Buka file dulu")
            return
        }
        if (t.readOnly) {
            toast("File ini baca-saja")
            return
        }
        val ext = t.file.extension.lowercase()
        if (!Formatter.supports(ext)) {
            toast("Format mendukung HTML, CSS, JS, TS, dan JSON")
            return
        }
        val e = b.editor.text
        if (e.length > 300_000) {
            toast("File terlalu besar untuk diformat")
            return
        }
        val old = e.toString()
        val res = Formatter.format(ext, old)
        if (res == null) {
            toast("Gagal memformat: struktur file tidak valid")
            return
        }
        if (res == old) {
            toast("Sudah rapi")
            return
        }
        val newPos = Formatter.mapCursor(old, res, maxOf(b.editor.selectionStart, 0))
        replaceProgrammatic(0, e.length, res)
        b.editor.setSelection(newPos.coerceIn(0, b.editor.length()))
        toast("Dirapikan")
    }

    // ---------- Autocomplete & Emmet ----------

    private fun scheduleSuggest() {
        if (!autocompleteOn) return
        handler.removeCallbacks(suggestRunnable)
        handler.postDelayed(suggestRunnable, 150)
    }

    private fun hideSuggestions() {
        handler.removeCallbacks(suggestRunnable)
        b.suggestScroll.visibility = View.GONE
    }

    private fun computeSuggestions() {
        val t = current
        if (t == null || t.readOnly || !autocompleteOn) {
            hideSuggestions()
            return
        }
        val ed = b.editor
        val cur = ed.selectionStart
        if (cur < 0 || cur != ed.selectionEnd) {
            hideSuggestions()
            return
        }
        val ext = t.file.extension.lowercase()
        val text = ed.text
        val emmet = Emmet.find(text, cur, ext)
        val sug = Completion.suggest(text, cur, ext)
        if (emmet == null && sug == null) {
            hideSuggestions()
            return
        }
        b.suggestBar.removeAllViews()
        addChip("✕") { hideSuggestions() }
        if (emmet != null) {
            val preview = emmet.result.text.replace("\n", " ").take(28)
            addChip("⇥ $preview") { applyEmmet(emmet) }
        }
        if (sug != null) {
            for (item in sug.items) {
                addChip(item.label) { applySuggestion(sug, item) }
            }
        }
        b.suggestScroll.scrollTo(0, 0)
        b.suggestScroll.visibility = View.VISIBLE
    }

    private fun addChip(label: String, onClick: () -> Unit) {
        val tv = TextView(this)
        tv.text = label
        tv.setTextColor(0xFFCDD6F4.toInt())
        tv.textSize = 14f
        tv.gravity = Gravity.CENTER
        tv.setPadding(dp(12), 0, dp(12), 0)
        tv.setBackgroundResource(R.drawable.bg_chip)
        tv.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32))
        lp.setMargins(dp(4), 0, dp(4), 0)
        b.suggestBar.addView(tv, lp)
    }

    private fun replaceProgrammatic(start: Int, end: Int, text: String) {
        val e = b.editor.text
        BaseInputConnection.removeComposingSpans(e)
        skipFilter = true
        try {
            e.replace(start, end, text)
        } finally {
            skipFilter = false
        }
    }

    private fun applySuggestion(sug: Completion.Suggestion, item: Completion.Item) {
        val ed = b.editor
        if (ed.selectionStart != sug.end || sug.end > ed.length()) {
            hideSuggestions()
            return
        }
        replaceProgrammatic(sug.start, sug.end, item.insert)
        ed.setSelection(sug.start + item.insert.length - item.back)
        hideSuggestions()
    }

    private fun applyEmmet(f: Emmet.Found) {
        val ed = b.editor
        if (f.end > ed.length()) {
            hideSuggestions()
            return
        }
        replaceProgrammatic(f.start, f.end, f.result.text)
        ed.setSelection(f.start + f.result.cursor)
        hideSuggestions()
    }

    /** Tombol TAB: kembangkan Emmet kalau ada, kalau tidak sisipkan 2 spasi. */
    private fun onTabKey() {
        val t = current ?: return
        if (t.readOnly) return
        val ed = b.editor
        val cur = ed.selectionStart
        if (cur >= 0 && cur == ed.selectionEnd) {
            val f = Emmet.find(ed.text, cur, t.file.extension.lowercase())
            if (f != null) {
                applyEmmet(f)
                return
            }
        }
        insertText("  ")
    }

    // ---------- Preview langsung ----------

    private fun relPath(root: File, file: File): String? = try {
        file.relativeTo(root).path.replace(File.separatorChar, '/')
    } catch (e: Exception) {
        null
    }

    private fun openLivePreview(root: File, rel: String) {
        if (panel == null) {
            val view = b.previewStub.inflate()
            previewRoot = view
            val p = PreviewPanel(this, ViewPreviewPanelBinding.bind(view))
            p.showClose(true)
            p.showFullscreen(true)
            p.onClose = { closeLivePreview() }
            p.onFullscreen = { launchFullscreen() }
            panel = p
        }
        previewRoot?.visibility = View.VISIBLE
        panel?.load(root, rel)
    }

    private fun closeLivePreview() {
        handler.removeCallbacks(reloadRunnable)
        previewRoot?.visibility = View.GONE
        panel?.stop()
    }

    private fun launchFullscreen() {
        val r = projectRoot
        val p = panel?.currentPath
        if (r == null || p == null) return
        startActivity(
            Intent(this, PreviewActivity::class.java)
                .putExtra(PreviewActivity.EXTRA_ROOT, r.absolutePath)
                .putExtra(PreviewActivity.EXTRA_PATH, p)
        )
        closeLivePreview()
    }

    private fun followLivePreview(tab: EditorTab) {
        val root = projectRoot ?: return
        if (previewRoot?.visibility != View.VISIBLE) return
        val ext = tab.file.extension.lowercase()
        if (ext == "html" || ext == "htm") {
            val rel = relPath(root, tab.file) ?: return
            if (panel?.currentPath != rel) openLivePreview(root, rel)
        }
    }

    private fun runCurrent() {
        val tab = current
        val root = projectRoot
        if (tab == null || root == null) {
            toast("Buka file dari project dulu")
            return
        }
        saveAll()
        val file = tab.file
        val target: File? = when (file.extension.lowercase()) {
            "html", "htm" -> file
            "css", "js", "mjs" -> listOfNotNull(
                file.parentFile?.let { File(it, "index.html") },
                File(root, "index.html")
            ).firstOrNull { it.isFile }
            else -> {
                toast("Tipe file ini tidak bisa dijalankan")
                return
            }
        }
        if (target == null) {
            toast("Buat index.html yang memuat file ini, lalu jalankan")
            return
        }
        val rel = relPath(root, target)
        if (rel == null) {
            toast("File di luar folder project")
            return
        }
        openLivePreview(root, rel)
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
        saveAll()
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
            scheduleHighlight(60)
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
            v.setOnClickListener { if (s == "TAB") onTabKey() else insertText(s) }
            b.symbolBar.addView(
                v,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40))
            )
        }
    }

    private fun insertText(text: String) {
        val t = current ?: return
        if (t.readOnly) return
        val e = b.editor.text
        val a = maxOf(b.editor.selectionStart, 0)
        val z = maxOf(b.editor.selectionEnd, 0)
        val start = minOf(a, z)
        e.replace(start, maxOf(a, z), text)
        // posisi kursor sudah diatur oleh filter bila ada auto-close; selain itu taruh di akhir sisipan
        if (!autoEditOn || text.length != 1 || b.editor.selectionStart != start) {
            b.editor.setSelection(minOf(start + text.length, b.editor.length()))
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
