package com.example.codeeditor

import android.text.Editable
import android.text.Spanned
import android.text.style.ForegroundColorSpan

/**
 * compute() jalan di thread terpisah dan menghasilkan span yang TIDAK saling tumpang tindih
 * (tiap karakter punya satu warna). applySpans() hanya menambah/menghapus span yang berubah,
 * jadi scroll dan edit tidak membuat ribuan span dipasang ulang.
 */
object Highlighter {
    private val KEYWORD = 0xFFCBA6F7.toInt()
    private val STRING = 0xFFA6E3A1.toInt()
    private val NUMBER = 0xFFFAB387.toInt()
    private val COMMENT = 0xFF6C7086.toInt()
    private val TAG = 0xFFF38BA8.toInt()
    private val ATTR = 0xFFF9E2AF.toInt()
    private val FUNC = 0xFF89B4FA.toInt()
    private val VAR = 0xFFF5C2E7.toInt()

    private const val MAX_SPANS = 5000

    private class Rule(val regex: Regex, val colors: IntArray)

    private class CancelledException : RuntimeException()

    private data class Key(val s: Int, val e: Int, val c: Int)

    private class Guarded(private val s: String, private val cancelled: () -> Boolean) : CharSequence {
        private var n = 0
        override val length: Int get() = s.length
        override fun get(index: Int): Char {
            n++
            if ((n and 0x3FFF) == 0 && cancelled()) throw CancelledException()
            return s[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = s.subSequence(startIndex, endIndex)
        override fun toString(): String = s
    }

    private fun whole(p: String, c: Int, opts: Set<RegexOption> = emptySet()) =
        Rule(Regex(p, opts), intArrayOf(c))

    private fun groups(p: String, vararg c: Int) =
        Rule(Regex(p), intArrayOf(0) + c)

    private val HTML = listOf(
        whole("""<!doctype[^>]*>""", KEYWORD, setOf(RegexOption.IGNORE_CASE)),
        whole("""</?[a-zA-Z][a-zA-Z0-9:-]*|/?>""", TAG),
        groups("""\s([a-zA-Z_:@][\w:.\-]*)(?==)""", ATTR),
        groups("""=\s*("[^"]*"|'[^']*')""", STRING),
        whole("""<!--[\s\S]*?-->""", COMMENT)
    )

    private val CSS = listOf(
        whole("""[.#][a-zA-Z_][\w-]*(?=[^;{}\n]*\{)""", TAG),
        groups("""([a-zA-Z-]+)\s*(?=:)""", ATTR),
        whole("""#[0-9a-fA-F]{3,8}\b|-?\b\d+(?:\.\d+)?(?:px|em|rem|%|vh|vw|vmin|vmax|s|ms|deg|fr)?""", NUMBER),
        whole("""@[a-zA-Z-]+""", KEYWORD),
        groups(
            """("[^"\\\n]*(?:\\.[^"\\\n]*)*"|'[^'\\\n]*(?:\\.[^'\\\n]*)*')|(/\*[\s\S]*?\*/)""",
            STRING, COMMENT
        )
    )

    private const val JS_KW =
        """\b(?:break|case|catch|class|const|continue|debugger|default|delete|do|else|export|extends|finally|for|function|if|import|in|instanceof|let|new|return|super|switch|this|throw|try|typeof|var|void|while|with|yield|async|await|of|from|null|true|false|undefined)\b"""

    private val JS = listOf(
        groups("""\b([a-zA-Z_$][\w$]*)(?=\()""", FUNC),
        whole("""\b\d+(?:\.\d+)?\b""", NUMBER),
        whole(JS_KW, KEYWORD),
        groups(
            """("[^"\\\n]*(?:\\.[^"\\\n]*)*"|'[^'\\\n]*(?:\\.[^'\\\n]*)*'|`[^`\\]*(?:\\[\s\S][^`\\]*)*`)|(//[^\n]*|/\*[\s\S]*?\*/)""",
            STRING, COMMENT
        )
    )

    private const val PHP_KW =
        """\b(?:abstract|and|array|as|break|case|catch|class|clone|const|continue|declare|default|do|echo|else|elseif|empty|endfor|endforeach|endif|endswitch|endwhile|extends|final|finally|fn|for|foreach|function|global|if|implements|include|include_once|instanceof|interface|isset|list|match|namespace|new|or|print|private|protected|public|require|require_once|return|static|switch|throw|trait|try|unset|use|var|while|xor|yield|null|true|false)\b"""

    private val PHP = listOf(
        groups("""\b([a-zA-Z_]\w*)(?=\()""", FUNC),
        whole("""\b\d+(?:\.\d+)?\b""", NUMBER),
        whole(PHP_KW, KEYWORD, setOf(RegexOption.IGNORE_CASE)),
        whole("""\$[a-zA-Z_]\w*""", VAR),
        whole("""<\?php|<\?=|<\?|\?>""", TAG),
        groups(
            """("[^"\\]*(?:\\[\s\S][^"\\]*)*"|'[^'\\]*(?:\\[\s\S][^'\\]*)*')|(//[^\n]*|#[^\n]*|/\*[\s\S]*?\*/)""",
            STRING, COMMENT
        )
    )

    private val JSON = listOf(
        whole("""-?\b\d+(?:\.\d+)?(?:[eE][+-]?\d+)?\b""", NUMBER),
        whole("""\b(?:true|false|null)\b""", KEYWORD),
        whole("""\x22[^\x22\\\n]*(?:\\.[^\x22\\\n]*)*\x22""", STRING),
        groups("""\x22[^\x22\\\n]*(?:\\.[^\x22\\\n]*)*\x22\s*(:)""", TAG)
    )

    private val SCRIPT_BLOCK = Regex("""<script[^>]*>([\s\S]*?)</script>""", RegexOption.IGNORE_CASE)
    private val STYLE_BLOCK = Regex("""<style[^>]*>([\s\S]*?)</style>""", RegexOption.IGNORE_CASE)
    private val PHP_BLOCK = Regex("""<\?(?:php|=)?[\s\S]*?(?:\?>|\z)""")

    /** Jalan di background thread. Return daftar [start, end, warna] tanpa tumpang tindih, atau null jika dibatalkan. */
    fun compute(text: String, ext: String, cancelled: () -> Boolean): List<IntArray>? {
        val colors = IntArray(text.length)
        try {
            when (ext) {
                "html", "htm" -> {
                    run(colors, text, HTML, 0, text.length, cancelled)
                    embedded(colors, text, cancelled)
                }
                "php", "phtml" -> {
                    run(colors, text, HTML, 0, text.length, cancelled)
                    embedded(colors, text, cancelled)
                    for (m in PHP_BLOCK.findAll(Guarded(text, cancelled))) {
                        run(colors, text, PHP, m.range.first, m.range.last + 1, cancelled)
                    }
                }
                "css" -> run(colors, text, CSS, 0, text.length, cancelled)
                "js", "mjs", "cjs", "ts", "jsx", "tsx" -> run(colors, text, JS, 0, text.length, cancelled)
                "json" -> run(colors, text, JSON, 0, text.length, cancelled)
            }
        } catch (e: CancelledException) {
            return null
        } catch (e: StackOverflowError) {
            // pakai hasil sebagian
        }
        val out = ArrayList<IntArray>()
        val n = text.length
        var i = 0
        while (i < n) {
            val c = colors[i]
            if (c == 0) {
                i++
                continue
            }
            var j = i + 1
            while (j < n && colors[j] == c) j++
            out.add(intArrayOf(i, j, c))
            if (out.size >= MAX_SPANS) break
            i = j
        }
        return out
    }

    private fun embedded(colors: IntArray, text: String, cancelled: () -> Boolean) {
        for (m in SCRIPT_BLOCK.findAll(Guarded(text, cancelled))) {
            val g = m.groups[1] ?: continue
            if (g.value.isNotEmpty()) run(colors, text, JS, g.range.first, g.range.last + 1, cancelled)
        }
        for (m in STYLE_BLOCK.findAll(Guarded(text, cancelled))) {
            val g = m.groups[1] ?: continue
            if (g.value.isNotEmpty()) run(colors, text, CSS, g.range.first, g.range.last + 1, cancelled)
        }
    }

    private fun run(
        colors: IntArray, text: String, rules: List<Rule>,
        start: Int, end: Int, cancelled: () -> Boolean
    ) {
        val raw = if (start == 0 && end == text.length) text else text.substring(start, end)
        val seg = Guarded(raw, cancelled)
        for (r in rules) {
            if (cancelled()) throw CancelledException()
            for (m in r.regex.findAll(seg)) {
                for (i in r.colors.indices) {
                    val c = r.colors[i]
                    if (c == 0) continue
                    val g = m.groups[i] ?: continue
                    if (g.value.isEmpty()) continue
                    colors.fill(c, start + g.range.first, start + g.range.last + 1)
                }
            }
        }
    }

    fun clear(e: Editable) {
        for (s in e.getSpans(0, e.length, ForegroundColorSpan::class.java)) e.removeSpan(s)
    }

    /** Jalan di UI thread. Hanya span yang berubah yang dihapus/ditambah. */
    fun applySpans(e: Editable, spans: List<IntArray>) {
        val len = e.length
        val wanted = HashSet<Key>(spans.size * 2)
        for (s in spans) {
            if (s[0] < s[1] && s[1] <= len) wanted.add(Key(s[0], s[1], s[2]))
        }
        val have = HashSet<Key>()
        for (sp in e.getSpans(0, len, ForegroundColorSpan::class.java)) {
            val k = Key(e.getSpanStart(sp), e.getSpanEnd(sp), sp.foregroundColor)
            if (wanted.contains(k) && have.add(k)) continue
            e.removeSpan(sp)
        }
        for (k in wanted) {
            if (!have.contains(k)) {
                e.setSpan(ForegroundColorSpan(k.c), k.s, k.e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
}
