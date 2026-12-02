package com.example.codeeditor

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.codeeditor.databinding.ItemFileBinding
import java.io.File

class FileTreeAdapter(
    private val onFileClick: (File) -> Unit,
    private val onLongClick: (File) -> Unit
) : RecyclerView.Adapter<FileTreeAdapter.VH>() {

    class VH(val b: ItemFileBinding) : RecyclerView.ViewHolder(b.root)

    private var root: FileNode? = null
    private val visible = ArrayList<FileNode>()

    fun setRoot(dir: File?) {
        root = dir?.let { d -> FileNode(d, -1).also { it.loadChildren() } }
        rebuild()
    }

    fun refresh(expand: File? = null) {
        val r = root ?: return
        reload(r)
        if (expand != null) expandTo(r, expand)
        rebuild()
    }

    private fun reload(node: FileNode) {
        val old = node.children?.associateBy { it.file.path }.orEmpty()
        node.loadChildren()
        node.children = node.children.orEmpty().map { n ->
            val o = old[n.file.path]
            if (o != null && o.isDir == n.isDir) {
                if (o.children != null) reload(o)
                o
            } else n
        }
    }

    private fun expandTo(node: FileNode, target: File) {
        val kids = node.children ?: return
        for (c in kids) {
            if (c.isDir && (target.path == c.file.path || target.path.startsWith(c.file.path + File.separator))) {
                if (c.children == null) c.loadChildren()
                c.expanded = true
                expandTo(c, target)
            }
        }
    }

    private fun rebuild() {
        visible.clear()
        root?.children?.forEach { addVisible(it) }
        notifyDataSetChanged()
    }

    private fun addVisible(n: FileNode) {
        visible.add(n)
        if (n.isDir && n.expanded) n.children?.forEach { addVisible(it) }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemFileBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = visible.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val n = visible[position]
        val ctx = h.b.root.context
        h.b.row.setPadding(ctx.dp(8 + n.depth * 14), 0, ctx.dp(8), 0)
        h.b.name.text = n.file.name

        if (n.isDir) {
            h.b.arrow.visibility = View.VISIBLE
            h.b.arrow.setImageResource(if (n.expanded) R.drawable.ic_expand_more else R.drawable.ic_chevron_right)
            h.b.icon.setImageResource(if (n.expanded) R.drawable.ic_folder_open else R.drawable.ic_folder)
            h.b.icon.setColorFilter(0xFFF9E2AF.toInt())
        } else {
            h.b.arrow.visibility = View.INVISIBLE
            h.b.icon.setImageResource(R.drawable.ic_file)
            h.b.icon.setColorFilter(colorFor(n.file.extension.lowercase()))
        }

        h.b.row.setOnClickListener {
            if (n.isDir) {
                n.expanded = !n.expanded
                if (n.expanded && n.children == null) n.loadChildren()
                rebuild()
            } else {
                onFileClick(n.file)
            }
        }
        h.b.row.setOnLongClickListener {
            onLongClick(n.file)
            true
        }
    }

    private fun colorFor(ext: String): Int = when (ext) {
        "html", "htm" -> 0xFFFAB387.toInt()
        "css" -> 0xFF89B4FA.toInt()
        "js", "mjs", "cjs" -> 0xFFF9E2AF.toInt()
        "php", "phtml" -> 0xFFCBA6F7.toInt()
        "json" -> 0xFFA6E3A1.toInt()
        "md" -> 0xFF94E2D5.toInt()
        "png", "jpg", "jpeg", "gif", "svg", "webp", "ico" -> 0xFFF5C2E7.toInt()
        else -> 0xFF9399B2.toInt()
    }
}
