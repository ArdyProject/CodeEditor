package com.example.codeeditor

/**
 * Format kode ringan tanpa library.
 * - CSS dan JSON: dirapikan penuh (satu deklarasi per baris, indentasi, spasi).
 * - HTML dan JS/TS: hanya indentasi ulang (isi dan pemenggalan baris tidak diubah).
 */
object Formatter {
    private const val IND = "  "

    private val VOID = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr"
    )
    private val TAG_RE = Regex("""<(/?)([a-zA-Z][a-zA-Z0-9:-]*)((?:"[^"]*"|'[^']*'|[^<>"'])*?)(/?)>""")
    private val COMMENT_RE = Regex("""<!--[\s\S]*?-->""")
    private val LEADING_CLOSE = Regex("""^(?:</[a-zA-Z][a-zA-Z0-9:-]*\s*>\s*)+""")
    private val WS = Regex("\\s+")

    fun supports(ext: String): Boolean = when (ext) {
        "html", "htm", "css", "js", "mjs", "cjs", "ts", "jsx", "tsx", "json" -> true
        else -> false
    }

    fun format(ext: String, text: String): String? {
        val crlf = text.contains("\r\n")
        val src = if (crlf) text.replace("\r\n", "\n") else text
        val out: String? = when (ext) {
            "css" -> formatCss(src)
            "json" -> formatJson(src)
            "js", "mjs", "cjs", "ts", "jsx", "tsx" -> reindentBrackets(src, false)
            "html", "htm" -> reindentHtml(src)
            else -> null
        }
        if (out == null) return null
        return if (crlf) out.replace("\n", "\r\n") else out
    }

    /** Perkirakan posisi kursor setelah teks berubah. */
    fun mapCursor(old: String, new: String, pos: Int): Int {
        val p = pos.coerceIn(0, old.length)
        val oldLines = old.count { it == '\n' }
        val newLines = new.count { it == '\n' }
        if (oldLines == newLines) {
            val ln = old.substring(0, p).count { it == '\n' }
            val oldStart = if (p == 0) 0 else old.lastIndexOf('\n', p - 1) + 1
            val col = p - oldStart
            val oldIndent = old.substring(oldStart).takeWhile { it == ' ' || it == '\t' }.length
            var idx = 0
            repeat(ln) { idx = new.indexOf('\n', idx) + 1 }
            val newEndRaw = new.indexOf('\n', idx)
            val newEnd = if (newEndRaw < 0) new.length else newEndRaw
            val newIndent = new.substring(idx).takeWhile { it == ' ' || it == '\t' }.length
            val newCol = if (col <= oldIndent) newIndent else col - oldIndent + newIndent
            return minOf(idx + newCol, newEnd)
        }
        if (old.isEmpty()) return 0
        return (p.toLong() * new.length / old.length).toInt().coerceIn(0, new.length)
    }

    // ---------------- CSS ----------------

    private fun normalizeDecl(t: String): String {
        if (t.startsWith("@")) return t
        val idx = t.indexOf(':')
        if (idx <= 0) return t
        return t.substring(0, idx).trim() + ": " + t.substring(idx + 1).trim()
    }

    private fun formatCss(s: String): String {
        val out = StringBuilder()
        val buf = StringBuilder()
        var depth = 0
        var paren = 0
        var i = 0

        fun flush(terminator: String) {
            val t = buf.toString().trim()
            buf.setLength(0)
            if (t.isEmpty()) return
            out.append(IND.repeat(depth)).append(normalizeDecl(t)).append(terminator).append('\n')
        }

        while (i < s.length) {
            val c = s[i]
            if (c == '/' && i + 1 < s.length && s[i + 1] == '*') {
                val e = s.indexOf("*/", i + 2)
                val end = if (e < 0) s.length else e + 2
                if (buf.toString().isBlank()) {
                    out.append(IND.repeat(depth)).append(s.substring(i, end).trim()).append('\n')
                } else {
                    buf.append(s, i, end)
                }
                i = end
            } else if (c == '"' || c == '\'') {
                var j = i + 1
                while (j < s.length && s[j] != c) {
                    if (s[j] == '\\') j++
                    j++
                }
                val end = minOf(j + 1, s.length)
                buf.append(s, i, end)
                i = end
            } else if (c == '(') {
                paren++
                buf.append(c)
                i++
            } else if (c == ')') {
                if (paren > 0) paren--
                buf.append(c)
                i++
            } else if (c == '{' && paren == 0) {
                val t = buf.toString().trim().replace(WS, " ")
                buf.setLength(0)
                out.append(IND.repeat(depth)).append(if (t.isEmpty()) "{" else "$t {").append('\n')
                depth++
                i++
            } else if (c == '}' && paren == 0) {
                flush(";")
                depth = maxOf(0, depth - 1)
                out.append(IND.repeat(depth)).append("}\n")
                if (depth == 0) out.append('\n')
                i++
            } else if (c == ';' && paren == 0) {
                flush(";")
                i++
            } else if (c.isWhitespace()) {
                if (buf.isNotEmpty() && buf[buf.length - 1] != ' ') buf.append(' ')
                i++
            } else {
                buf.append(c)
                i++
            }
        }
        flush(";")
        return out.toString().trimEnd().replace(Regex("\n{3,}"), "\n\n") + "\n"
    }

    // ---------------- JSON ----------------

    private fun formatJson(s: String): String? {
        val out = StringBuilder()
        var depth = 0
        var i = 0
        fun nl() {
            out.append('\n').append(IND.repeat(depth))
        }
        while (i < s.length) {
            val c = s[i]
            if (c == '"') {
                val st = i
                i++
                while (i < s.length && s[i] != '"') {
                    if (s[i] == '\\') i++
                    i++
                }
                i = minOf(i + 1, s.length)
                out.append(s, st, i)
                continue
            }
            if (c.isWhitespace()) {
                i++
                continue
            }
            if (c == '{' || c == '[') {
                var j = i + 1
                while (j < s.length && s[j].isWhitespace()) j++
                if (j < s.length && (s[j] == '}' || s[j] == ']')) {
                    out.append(c).append(s[j])
                    i = j + 1
                    continue
                }
                out.append(c)
                depth++
                nl()
            } else if (c == '}' || c == ']') {
                depth--
                if (depth < 0) return null
                nl()
                out.append(c)
            } else if (c == ',') {
                out.append(',')
                nl()
            } else if (c == ':') {
                out.append(": ")
            } else {
                out.append(c)
            }
            i++
        }
        if (depth != 0) return null
        return out.toString().trim() + "\n"
    }

    // ---------------- Indentasi ulang berbasis kurung (JS/TS, isi <script>/<style>) ----------------

    private class Tracker {
        var depth = 0
        var inBlock = false
        var inTemplate = false
        fun reset() {
            depth = 0
            inBlock = false
            inTemplate = false
        }
    }

    private fun skipString(line: String, start: Int): Int {
        val q = line[start]
        var i = start + 1
        while (i < line.length) {
            val c = line[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (c == q) return i + 1
            i++
        }
        return line.length
    }

    private fun scanBrackets(line: String, t: Tracker, cssMode: Boolean) {
        var i = 0
        val n = line.length
        while (i < n) {
            val c = line[i]
            if (t.inBlock) {
                val e = line.indexOf("*/", i)
                if (e < 0) return
                t.inBlock = false
                i = e + 2
                continue
            }
            if (t.inTemplate) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == '`') t.inTemplate = false
                i++
                continue
            }
            when (c) {
                '/' -> {
                    if (i + 1 < n && line[i + 1] == '*') {
                        t.inBlock = true
                        i += 2
                    } else if (!cssMode && i + 1 < n && line[i + 1] == '/') {
                        return
                    } else {
                        i++
                    }
                }
                '"', '\'' -> i = skipString(line, i)
                '`' -> {
                    if (!cssMode) t.inTemplate = true
                    i++
                }
                '{', '[', '(' -> {
                    t.depth++
                    i++
                }
                '}', ']', ')' -> {
                    t.depth = maxOf(0, t.depth - 1)
                    i++
                }
                else -> i++
            }
        }
    }

    private fun leadingClosers(trimmed: String): Int =
        trimmed.takeWhile { it == '}' || it == ')' || it == ']' }.length

    private fun reindentBrackets(src: String, cssMode: Boolean): String {
        val t = Tracker()
        val sb = StringBuilder()
        val lines = src.split("\n")
        for ((n, raw) in lines.withIndex()) {
            if (n > 0) sb.append('\n')
            if (t.inBlock) {
                val tr = raw.trim()
                if (tr.startsWith("*")) sb.append(IND.repeat(t.depth)).append(' ').append(tr) else sb.append(raw)
                scanBrackets(raw, t, cssMode)
                continue
            }
            if (t.inTemplate) {
                sb.append(raw)
                scanBrackets(raw, t, cssMode)
                continue
            }
            val tr = raw.trim()
            if (tr.isEmpty()) continue
            sb.append(IND.repeat(maxOf(0, t.depth - leadingClosers(tr)))).append(tr)
            scanBrackets(tr, t, cssMode)
        }
        return sb.toString()
    }

    // ---------------- Indentasi ulang HTML ----------------

    private class HtmlState {
        var depth = 0
        var mode = 0 // 0 normal, 1 komentar, 2 pre/textarea, 3 script, 4 style
        var rawEnd = ""
        var multi = false
        var multiInc = false
        val tracker = Tracker()
    }

    private fun scanTags(text: String, st: HtmlState) {
        val clean = COMMENT_RE.replace(text) { " ".repeat(it.value.length) }
        var rawOpen: String? = null
        for (m in TAG_RE.findAll(clean)) {
            val closing = m.groupValues[1] == "/"
            val name = m.groupValues[2].lowercase()
            val selfClose = m.groupValues[4] == "/"
            if (name == "pre" || name == "textarea") {
                if (!closing && !selfClose) rawOpen = name
                else if (closing && rawOpen == name) rawOpen = null
                continue
            }
            if (closing) {
                st.depth = maxOf(0, st.depth - 1)
                if (rawOpen == name) rawOpen = null
                continue
            }
            if (name in VOID || selfClose) continue
            st.depth++
            if (name == "script" || name == "style") rawOpen = name
        }
        if (clean.contains("<!--")) {
            st.mode = 1
            return
        }
        val ro = rawOpen
        if (ro != null) {
            when (ro) {
                "script" -> {
                    st.mode = 3
                    st.tracker.reset()
                }
                "style" -> {
                    st.mode = 4
                    st.tracker.reset()
                }
                else -> {
                    st.mode = 2
                    st.rawEnd = "</$ro"
                }
            }
            return
        }
        val lt = clean.lastIndexOf('<')
        val gt = clean.lastIndexOf('>')
        if (lt > gt && lt + 1 < clean.length && clean[lt + 1].isLetter()) {
            val nm = Regex("""^<([a-zA-Z][a-zA-Z0-9:-]*)""").find(clean.substring(lt))
            val name = nm?.groupValues?.get(1)?.lowercase() ?: ""
            if (name.isNotEmpty() && name !in VOID) {
                st.depth++
                st.multiInc = true
            } else {
                st.multiInc = false
            }
            st.multi = true
        }
    }

    private fun reindentHtml(src: String): String {
        val st = HtmlState()
        val sb = StringBuilder()
        val lines = src.split("\n")
        for ((n, raw) in lines.withIndex()) {
            if (n > 0) sb.append('\n')

            if (st.mode == 1) {
                sb.append(raw)
                if (raw.contains("-->")) st.mode = 0
                continue
            }
            if (st.mode == 2) {
                sb.append(raw)
                if (raw.contains(st.rawEnd, ignoreCase = true)) st.mode = 0
                continue
            }
            if (st.mode == 3 || st.mode == 4) {
                val closeTag = if (st.mode == 3) "</script" else "</style"
                val css = st.mode == 4
                val idx = raw.indexOf(closeTag, ignoreCase = true)
                val tr = st.tracker
                if (idx < 0) {
                    if (tr.inBlock || tr.inTemplate) {
                        sb.append(raw)
                        scanBrackets(raw, tr, css)
                    } else {
                        val t = raw.trim()
                        if (t.isNotEmpty()) {
                            sb.append(IND.repeat(st.depth + maxOf(0, tr.depth - leadingClosers(t)))).append(t)
                            scanBrackets(t, tr, css)
                        }
                    }
                } else {
                    val t = raw.trim()
                    if (t.startsWith(closeTag, ignoreCase = true)) {
                        st.depth = maxOf(0, st.depth - 1)
                        sb.append(IND.repeat(st.depth)).append(t)
                    } else {
                        sb.append(IND.repeat(st.depth)).append(t)
                        st.depth = maxOf(0, st.depth - 1)
                    }
                    st.mode = 0
                }
                continue
            }

            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue

            if (st.multi) {
                sb.append(IND.repeat(st.depth)).append(trimmed)
                val gt = trimmed.indexOf('>')
                if (gt >= 0) {
                    st.multi = false
                    if (st.multiInc && gt > 0 && trimmed[gt - 1] == '/') st.depth = maxOf(0, st.depth - 1)
                    scanTags(trimmed.substring(gt + 1), st)
                }
                continue
            }

            val lm = LEADING_CLOSE.find(trimmed)
            val lead = if (lm == null) 0 else Regex("</").findAll(lm.value).count()
            sb.append(IND.repeat(maxOf(0, st.depth - lead))).append(trimmed)
            scanTags(trimmed, st)
        }
        return sb.toString()
    }
}
