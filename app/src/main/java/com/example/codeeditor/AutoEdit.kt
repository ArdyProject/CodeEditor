package com.example.codeeditor

import android.text.Spanned

/** Auto-indent, auto-close tanda kurung/kutip, dan auto-close tag HTML. Dipanggil dari InputFilter. */
object AutoEdit {
    class Result(val text: String, val cursor: Int)

    private const val INDENT = "  "
    private val VOID = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr"
    )
    private val CODE_EXT = setOf(
        "html", "htm", "php", "phtml", "css", "js", "mjs", "cjs", "ts", "jsx", "tsx", "json"
    )
    private val TAG_RE = Regex("""^<([a-zA-Z][a-zA-Z0-9-]*)(\s[^<>]*)?$""")

    fun handle(source: CharSequence, d: Spanned, ds: Int, de: Int, ext: String): Result? {
        if (source.length != 1) return null
        val ch = source[0]
        val isHtml = ext == "html" || ext == "htm" || ext == "php" || ext == "phtml"
        if (ch == '\n') return newline(d, ds, de, isHtml)
        if (ext !in CODE_EXT) return null
        if (ds != de) return null
        val next = if (ds < d.length) d[ds] else '\u0000'
        val prev = if (ds > 0) d[ds - 1] else '\u0000'
        when (ch) {
            '(', '[', '{' -> {
                if (next.isLetterOrDigit()) return null
                val closer = if (ch == '(') ')' else if (ch == '[') ']' else '}'
                return Result("" + ch + closer, ds + 1)
            }
            ')', ']', '}' -> {
                if (next == ch) return Result("", ds + 1)
            }
            '"', '\'', '`' -> {
                if (next == ch) return Result("", ds + 1)
                if (prev.isLetterOrDigit() || prev == '\\' || next.isLetterOrDigit()) return null
                if (ch == '`' && ext != "js" && ext != "mjs" && ext != "ts" && ext != "jsx" && ext != "tsx") return null
                return Result("" + ch + ch, ds + 1)
            }
            '>' -> {
                if (isHtml && (ext == "html" || ext == "htm" || !inPhpBlock(d, ds))) return closeTag(d, ds)
            }
        }
        return null
    }

    private fun newline(d: Spanned, ds: Int, de: Int, isHtml: Boolean): Result {
        var ls = ds
        while (ls > 0 && d[ls - 1] != '\n') ls--
        var ie = ls
        while (ie < ds && (d[ie] == ' ' || d[ie] == '\t')) ie++
        val indent = d.subSequence(ls, ie).toString()

        var p = ds - 1
        while (p >= ls && (d[p] == ' ' || d[p] == '\t')) p--
        val prev = if (p >= ls) d[p] else '\u0000'
        val next = if (de < d.length) d[de] else '\u0000'

        val open = prev == '{' || prev == '[' || prev == '('
        val htmlOpen = isHtml && prev == '>' && isOpenTagEnd(d, p)
        val between = (open && ((prev == '{' && next == '}') || (prev == '[' && next == ']') || (prev == '(' && next == ')'))) ||
            (htmlOpen && next == '<' && de + 1 < d.length && d[de + 1] == '/')

        if (between) {
            val mid = "\n" + indent + INDENT
            return Result(mid + "\n" + indent, ds + mid.length)
        }
        val text = "\n" + indent + (if (open || htmlOpen) INDENT else "")
        return Result(text, ds + text.length)
    }

    private fun isOpenTagEnd(d: Spanned, gt: Int): Boolean {
        var q = gt - 1
        while (q >= 0 && gt - q < 300 && d[q] != '<' && d[q] != '>') q--
        if (q < 0 || d[q] != '<') return false
        val seg = d.subSequence(q, gt + 1).toString()
        if (seg.startsWith("</") || seg.startsWith("<!") || seg.startsWith("<?") || seg.endsWith("/>")) return false
        val m = Regex("""^<([a-zA-Z][a-zA-Z0-9-]*)""").find(seg) ?: return false
        return m.groupValues[1].lowercase() !in VOID
    }

    private fun closeTag(d: Spanned, ds: Int): Result? {
        var q = ds - 1
        while (q >= 0 && ds - q < 300 && d[q] != '<' && d[q] != '>') q--
        if (q < 0 || d[q] != '<') return null
        val seg = d.subSequence(q, ds).toString()
        val m = TAG_RE.find(seg) ?: return null
        if (seg.endsWith("/")) return null
        val name = m.groupValues[1]
        if (name.lowercase() in VOID) return null
        val closing = "</$name>"
        if (ds + closing.length <= d.length && d.subSequence(ds, ds + closing.length).toString() == closing) return null
        return Result(">$closing", ds + 1)
    }

    private fun inPhpBlock(d: Spanned, pos: Int): Boolean {
        val s = d.subSequence(maxOf(0, pos - 5000), pos).toString()
        return s.lastIndexOf("<?") > s.lastIndexOf("?>")
    }
}
