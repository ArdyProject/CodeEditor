package com.example.codeeditor

/** Saran autocomplete: kamus per bahasa + kata yang sudah ada di file. */
object Completion {
    enum class Kind { HTML_TAG, HTML_ATTR, CSS_PROP, CSS_VALUE, JS, PHP }

    class Item(val label: String, val insert: String, val back: Int = 0)
    class Suggestion(val start: Int, val end: Int, val items: List<Item>)

    private const val MAX_ITEMS = 10

    private val HTML_TAGS = arrayOf(
        "a", "abbr", "address", "article", "aside", "audio", "b", "blockquote", "body", "br", "button",
        "canvas", "caption", "code", "col", "div", "dl", "dt", "dd", "em", "fieldset", "figcaption",
        "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6", "head", "header", "hr", "html",
        "i", "iframe", "img", "input", "label", "legend", "li", "link", "main", "meta", "nav",
        "noscript", "ol", "option", "p", "pre", "script", "section", "select", "small", "source",
        "span", "strong", "style", "sub", "summary", "sup", "table", "tbody", "td", "template",
        "textarea", "tfoot", "th", "thead", "title", "tr", "ul", "video"
    )

    private val HTML_ATTRS = arrayOf(
        "class", "id", "style", "href", "src", "alt", "title", "type", "name", "value", "placeholder",
        "rel", "target", "action", "method", "for", "lang", "charset", "content", "width", "height",
        "onclick", "oninput", "onchange", "onsubmit", "disabled", "checked", "selected", "required",
        "readonly", "hidden", "role", "tabindex", "autofocus", "min", "max", "step", "maxlength",
        "pattern", "aria-label", "data-id", "colspan", "rowspan", "defer", "async", "autoplay",
        "controls", "loop", "multiple"
    )

    private val CSS_PROPS = arrayOf(
        "align-items", "align-content", "align-self", "animation", "background", "background-color",
        "background-image", "background-position", "background-repeat", "background-size", "border",
        "border-bottom", "border-collapse", "border-color", "border-radius", "border-style",
        "border-top", "border-width", "bottom", "box-shadow", "box-sizing", "color", "content",
        "cursor", "display", "flex", "flex-direction", "flex-grow", "flex-shrink", "flex-wrap",
        "float", "font", "font-family", "font-size", "font-style", "font-weight", "gap", "grid",
        "grid-template-columns", "grid-template-rows", "height", "justify-content", "left",
        "letter-spacing", "line-height", "list-style", "margin", "margin-bottom", "margin-left",
        "margin-right", "margin-top", "max-height", "max-width", "min-height", "min-width", "opacity",
        "outline", "overflow", "overflow-x", "overflow-y", "padding", "padding-bottom",
        "padding-left", "padding-right", "padding-top", "pointer-events", "position", "right",
        "text-align", "text-decoration", "text-overflow", "text-transform", "top", "transform",
        "transition", "user-select", "vertical-align", "visibility", "white-space", "width",
        "word-break", "z-index"
    )

    private val CSS_VALUES = arrayOf(
        "absolute", "auto", "block", "bold", "border-box", "center", "column", "fixed", "flex",
        "grid", "hidden", "inherit", "inline", "inline-block", "inline-flex", "italic", "left",
        "none", "normal", "nowrap", "pointer", "relative", "right", "row", "scroll", "solid",
        "space-between", "space-around", "sticky", "transparent", "underline", "uppercase", "wrap"
    )

    private val JS_WORDS = arrayOf(
        "addEventListener", "async", "await", "break", "case", "catch", "class", "classList", "clearInterval",
        "clearTimeout", "console", "const", "continue", "createElement", "dataset", "default", "document",
        "else", "export", "extends", "false", "fetch", "filter", "finally", "for", "forEach", "function",
        "getAttribute", "getElementById", "if", "import", "includes", "indexOf", "innerHTML", "JSON",
        "length", "let", "localStorage", "map", "Math", "new", "null", "Number", "Object", "parseFloat",
        "parseInt", "preventDefault", "Promise", "push", "querySelector", "querySelectorAll", "reduce",
        "removeEventListener", "return", "sessionStorage", "setAttribute", "setInterval", "setTimeout",
        "slice", "split", "String", "stringify", "switch", "textContent", "this", "throw", "true", "try",
        "typeof", "undefined", "value", "var", "while", "window"
    )

    private val PHP_WORDS = arrayOf(
        "array", "array_filter", "array_map", "array_merge", "break", "case", "catch", "class", "continue",
        "count", "date", "echo", "else", "elseif", "empty", "explode", "false", "file_get_contents",
        "file_put_contents", "for", "foreach", "function", "header", "htmlspecialchars", "if", "implode",
        "in_array", "include", "isset", "json_decode", "json_encode", "namespace", "new", "null",
        "preg_match", "print", "private", "protected", "public", "require", "return", "session_start",
        "static", "str_replace", "strlen", "switch", "throw", "time", "true", "try", "use", "while",
        "\$_GET", "\$_POST", "\$_SESSION", "\$_SERVER"
    )

    private val WORD_RE = Regex("[A-Za-z_$][A-Za-z0-9_$]{2,}")

    fun suggest(text: CharSequence, cursor: Int, ext: String): Suggestion? {
        val from = maxOf(0, cursor - 30000)
        val before = text.subSequence(from, cursor).toString()
        val kind = kindOf(ext, before) ?: return null

        var i = before.length
        while (i > 0 && isWordChar(before[i - 1], kind)) i--
        val prefix = before.substring(i)
        val minLen = if (kind == Kind.HTML_TAG) 1 else 2
        if (prefix.length < minLen) return null

        val dict = when (kind) {
            Kind.HTML_TAG -> HTML_TAGS
            Kind.HTML_ATTR -> HTML_ATTRS
            Kind.CSS_PROP -> CSS_PROPS
            Kind.CSS_VALUE -> CSS_VALUES
            Kind.JS -> JS_WORDS
            Kind.PHP -> PHP_WORDS
        }
        val out = ArrayList<Item>()
        val seen = HashSet<String>()
        for (w in dict) {
            if (w.length > prefix.length && w.startsWith(prefix, ignoreCase = true)) {
                out.add(makeItem(kind, w))
                seen.add(w)
                if (out.size >= MAX_ITEMS) break
            }
        }
        if (out.size < MAX_ITEMS && (kind == Kind.JS || kind == Kind.PHP)) {
            for (m in WORD_RE.findAll(before)) {
                val w = m.value
                if (w.length > prefix.length && w.startsWith(prefix) && seen.add(w)) {
                    out.add(Item(w, w))
                    if (out.size >= MAX_ITEMS) break
                }
            }
        }
        if (out.isEmpty()) return null
        return Suggestion(from + i, cursor, out)
    }

    private fun makeItem(kind: Kind, w: String): Item = when (kind) {
        Kind.HTML_ATTR -> Item(w, "$w=\"\"", 1)
        Kind.CSS_PROP -> Item(w, "$w: ")
        else -> Item(w, w)
    }

    private fun isWordChar(c: Char, kind: Kind): Boolean {
        if (c.isLetterOrDigit() || c == '_') return true
        if (c == '-' && (kind == Kind.HTML_TAG || kind == Kind.HTML_ATTR || kind == Kind.CSS_PROP || kind == Kind.CSS_VALUE)) return true
        if (c == '$' && (kind == Kind.PHP || kind == Kind.JS)) return true
        return false
    }

    private fun kindOf(ext: String, before: String): Kind? = when (ext) {
        "css" -> cssKind(before)
        "js", "mjs", "cjs", "ts", "jsx", "tsx" -> Kind.JS
        "html", "htm" -> htmlKind(before)
        "php", "phtml" -> if (before.lastIndexOf("<?") > before.lastIndexOf("?>")) Kind.PHP else htmlKind(before)
        else -> null
    }

    private fun cssKind(before: String): Kind? {
        val ob = before.lastIndexOf('{')
        val cb = before.lastIndexOf('}')
        if (ob <= cb) return null
        val seg = before.substring(maxOf(ob, before.lastIndexOf(';')) + 1)
        return if (seg.contains(':')) Kind.CSS_VALUE else Kind.CSS_PROP
    }

    private fun htmlKind(before: String): Kind? {
        val ls = before.lastIndexOf("<script")
        if (ls > before.lastIndexOf("</script") && before.indexOf('>', ls) >= 0) return Kind.JS
        val lt = before.lastIndexOf("<style")
        if (lt > before.lastIndexOf("</style")) {
            val gt = before.indexOf('>', lt)
            if (gt >= 0) return cssKind(before.substring(gt + 1))
        }
        val a = before.lastIndexOf('<')
        val g = before.lastIndexOf('>')
        if (a > g) {
            val seg = before.substring(a + 1)
            if (seg.any { it.isWhitespace() }) {
                if (seg.count { it == '"' } % 2 == 1) return null
                return Kind.HTML_ATTR
            }
            return Kind.HTML_TAG
        }
        return null
    }

    /** True kalau kursor ada di area teks HTML biasa (bukan di dalam tag, script, style, atau blok PHP). */
    fun isHtmlText(ext: String, before: String): Boolean {
        if ((ext == "php" || ext == "phtml") && before.lastIndexOf("<?") > before.lastIndexOf("?>")) return false
        val ls = before.lastIndexOf("<script")
        if (ls > before.lastIndexOf("</script")) return false
        val lt = before.lastIndexOf("<style")
        if (lt > before.lastIndexOf("</style")) return false
        return before.lastIndexOf('<') <= before.lastIndexOf('>')
    }
}
