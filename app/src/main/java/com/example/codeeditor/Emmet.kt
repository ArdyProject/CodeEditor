package com.example.codeeditor

/** Emmet versi ringan: tag, #id, .class, [attr], {teks}, > + * ( ) dan $ penomoran. */
object Emmet {
    class Result(val text: String, val cursor: Int)
    class Found(val start: Int, val end: Int, val result: Result)

    private const val MARK = "\u0001"

    private val VOID = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr"
    )
    private val ALIAS = mapOf(
        "btn" to "button", "bq" to "blockquote", "fig" to "figure", "ifr" to "iframe",
        "opt" to "option", "adr" to "address", "art" to "article", "sect" to "section"
    )
    val KNOWN = setOf(
        "a", "article", "aside", "b", "blockquote", "body", "br", "button", "canvas", "code", "div",
        "em", "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6", "head", "header", "hr",
        "html", "i", "iframe", "img", "input", "label", "li", "link", "main", "meta", "nav", "ol",
        "option", "p", "pre", "script", "section", "select", "small", "span", "strong", "style",
        "table", "tbody", "td", "textarea", "th", "thead", "title", "tr", "ul", "video",
        "btn", "bq", "fig", "ifr", "opt", "art", "sect"
    )

    private val SPECIAL = mapOf(
        "link:css" to "<link rel=\"stylesheet\" href=\"${MARK}style.css\">",
        "script:src" to "<script src=\"$MARK\"></script>",
        "meta:vp" to "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">"
    )

    private val BOILER = listOf(
        "<!DOCTYPE html>", "<html lang=\"id\">", "<head>", "  <meta charset=\"UTF-8\">",
        "  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">",
        "  <title>Document</title>", "</head>", "<body>", "  $MARK", "</body>", "</html>"
    )

    private class El {
        var name = ""
        var group = false
        var id: String? = null
        val classes = ArrayList<String>()
        val attrs = ArrayList<Pair<String, String?>>()
        var text: String? = null
        var repeat = 1
        val children = ArrayList<El>()
    }

    private class Parser(val s: String) {
        var i = 0

        fun parseExpr(): List<El>? {
            val out = ArrayList<El>()
            while (true) {
                val t = parseTerm() ?: return null
                out.add(t)
                if (i < s.length && s[i] == '+') {
                    i++
                    continue
                }
                break
            }
            return out
        }

        private fun parseTerm(): El? {
            val f = parseFactor() ?: return null
            if (i < s.length && s[i] == '>') {
                i++
                val kids = parseExpr() ?: return null
                f.children.addAll(kids)
            }
            return f
        }

        private fun parseFactor(): El? {
            if (i >= s.length) return null
            val el: El
            if (s[i] == '(') {
                i++
                val kids = parseExpr() ?: return null
                if (i >= s.length || s[i] != ')') return null
                i++
                el = El()
                el.group = true
                el.children.addAll(kids)
            } else {
                el = parseElement() ?: return null
            }
            if (i < s.length && s[i] == '*') {
                i++
                val st = i
                while (i < s.length && s[i].isDigit()) i++
                if (st == i) return null
                el.repeat = (s.substring(st, i).toIntOrNull() ?: return null).coerceIn(1, 50)
            }
            return el
        }

        private fun ident(): String? {
            val st = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '-' || s[i] == '_' || s[i] == '$')) i++
            return if (i > st) s.substring(st, i) else null
        }

        private fun parseElement(): El? {
            val el = El()
            val st = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '-' || s[i] == ':' || s[i] == '$')) i++
            el.name = s.substring(st, i)
            var any = el.name.isNotEmpty()
            loop@ while (i < s.length) {
                when (s[i]) {
                    '#' -> {
                        i++
                        el.id = ident() ?: return null
                        any = true
                    }
                    '.' -> {
                        i++
                        el.classes.add(ident() ?: return null)
                        any = true
                    }
                    '[' -> {
                        val end = s.indexOf(']', i)
                        if (end < 0) return null
                        parseAttrs(s.substring(i + 1, end), el)
                        i = end + 1
                        any = true
                    }
                    '{' -> {
                        val end = s.indexOf('}', i)
                        if (end < 0) return null
                        el.text = s.substring(i + 1, end)
                        i = end + 1
                        any = true
                    }
                    else -> break@loop
                }
            }
            return if (any) el else null
        }

        private fun parseAttrs(src: String, el: El) {
            val tokens = ArrayList<String>()
            val cur = StringBuilder()
            var quote = '\u0000'
            for (c in src) {
                if (quote != '\u0000') {
                    cur.append(c)
                    if (c == quote) quote = '\u0000'
                } else if (c == '"' || c == '\'') {
                    quote = c
                    cur.append(c)
                } else if (c.isWhitespace()) {
                    if (cur.isNotEmpty()) {
                        tokens.add(cur.toString())
                        cur.setLength(0)
                    }
                } else {
                    cur.append(c)
                }
            }
            if (cur.isNotEmpty()) tokens.add(cur.toString())
            for (t in tokens) {
                val eq = t.indexOf('=')
                if (eq < 0) {
                    el.attrs.add(Pair(t, null))
                } else {
                    el.attrs.add(Pair(t.substring(0, eq), t.substring(eq + 1).trim('"', '\'')))
                }
            }
        }
    }

    private val NUM = Regex("\\$+")

    private fun num(s: String, idx: Int): String =
        if (!s.contains('$')) s else NUM.replace(s) { idx.toString().padStart(it.value.length, '0') }

    private class Gen {
        val lines = ArrayList<String>()
        var marked = false

        fun mk(): String {
            if (marked) return ""
            marked = true
            return MARK
        }

        fun list(items: List<El>, parent: String, depth: Int, idx: Int) {
            for (e in items) {
                for (n in 1..e.repeat) {
                    one(e, parent, depth, if (e.repeat > 1) n else idx)
                }
            }
        }

        private fun defaultName(parent: String): String = when (parent) {
            "ul", "ol" -> "li"
            "table", "tbody", "thead" -> "tr"
            "tr" -> "td"
            "select" -> "option"
            "p", "span", "a", "em", "strong", "button", "label" -> "span"
            else -> "div"
        }

        private fun one(e: El, parent: String, depth: Int, idx: Int) {
            if (e.group) {
                list(e.children, parent, depth, idx)
                return
            }
            val ind = "  ".repeat(depth)
            var name = e.name
            if (name.isEmpty()) {
                val t = e.text
                if (t != null && e.id == null && e.classes.isEmpty() && e.attrs.isEmpty()) {
                    lines.add(ind + num(t, idx))
                    return
                }
                name = defaultName(parent)
            }
            val tag = num(ALIAS[name] ?: name, idx)

            val attrs = ArrayList<String>()
            e.id?.let { attrs.add("id=\"" + num(it, idx) + "\"") }
            if (e.classes.isNotEmpty()) {
                attrs.add("class=\"" + e.classes.joinToString(" ") { c -> num(c, idx) } + "\"")
            }
            for ((k, v) in e.attrs) {
                val value = if (v == null || v.isEmpty()) mk() else num(v, idx)
                attrs.add("$k=\"$value\"")
            }
            val has = { k: String -> e.attrs.any { it.first == k } }
            when (tag) {
                "a" -> if (!has("href")) attrs.add("href=\"" + mk() + "\"")
                "img" -> {
                    if (!has("src")) attrs.add("src=\"" + mk() + "\"")
                    if (!has("alt")) attrs.add("alt=\"\"")
                }
                "input" -> if (!has("type")) attrs.add("type=\"text\"")
                "link" -> {
                    if (!has("rel")) attrs.add("rel=\"stylesheet\"")
                    if (!has("href")) attrs.add("href=\"" + mk() + "\"")
                }
            }

            val open = "<" + tag + (if (attrs.isEmpty()) "" else " " + attrs.joinToString(" ")) + ">"
            if (tag in VOID) {
                lines.add(ind + open)
                return
            }
            val txt = e.text?.let { num(it, idx) }
            if (e.children.isEmpty()) {
                lines.add(ind + open + (txt ?: mk()) + "</" + tag + ">")
            } else {
                lines.add(ind + open + (txt ?: ""))
                list(e.children, tag, depth + 1, idx)
                lines.add(ind + "</" + tag + ">")
            }
        }
    }

    private fun finish(lines: List<String>, baseIndent: String): Result {
        val joined = lines.joinToString("\n" + baseIndent)
        val m = joined.indexOf(MARK)
        return if (m >= 0) Result(joined.replace(MARK, ""), m) else Result(joined, joined.length)
    }

    fun expand(abbr: String, baseIndent: String): Result? {
        SPECIAL[abbr]?.let { return finish(listOf(it), baseIndent) }
        if (abbr == "!" || abbr == "html:5") return finish(BOILER, baseIndent)
        val p = Parser(abbr)
        val list = p.parseExpr() ?: return null
        if (p.i != abbr.length) return null
        val g = Gen()
        g.list(list, "", 0, 1)
        if (g.lines.isEmpty()) return null
        return finish(g.lines, baseIndent)
    }

    /** Cari abbreviation Emmet tepat sebelum kursor (hanya di area teks HTML). */
    fun find(text: CharSequence, cursor: Int, ext: String): Found? {
        if (ext != "html" && ext != "htm" && ext != "php" && ext != "phtml") return null
        val from = maxOf(0, cursor - 30000)
        val before = text.subSequence(from, cursor).toString()
        if (!Completion.isHtmlText(ext, before)) return null
        val line = before.substring(before.lastIndexOf('\n') + 1)
        val token = line.takeLastWhile { !it.isWhitespace() }
        if (token.isEmpty() || token.length > 120 || token.contains('<')) return null
        val c0 = token[0]
        if (!(c0.isLetter() || c0 == '.' || c0 == '#' || c0 == '!' || c0 == '(')) return null
        if (token.all { it.isLetterOrDigit() } && token !in KNOWN) return null
        val indent = line.takeWhile { it == ' ' || it == '\t' }
        val r = expand(token, indent) ?: return null
        return Found(cursor - token.length, cursor, r)
    }
}
