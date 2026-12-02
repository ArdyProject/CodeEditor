package com.example.codeeditor

import java.io.File

class FileNode(val file: File, val depth: Int) {
    val isDir: Boolean = file.isDirectory
    var expanded: Boolean = false
    var children: List<FileNode>? = null

    fun loadChildren() {
        val list = file.listFiles()
            ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            ?: emptyList()
        children = list.map { FileNode(it, depth + 1) }
    }
}

class EditorTab(var file: File) {
    var text: String = ""
    var modified: Boolean = false
    var version: Int = 0
    var readOnly: Boolean = false
    var blobs: List<String> = emptyList()
    val history: UndoHistory = UndoHistory()
    var view: com.example.codeeditor.databinding.ItemTabBinding? = null
    var tabRef: com.google.android.material.tabs.TabLayout.Tab? = null
}
