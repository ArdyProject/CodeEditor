package com.example.codeeditor

import android.text.Editable
import android.text.Spanned
import android.text.style.ForegroundColorSpan

object Highlighter {
    private val KEYWORD = 0xFFCBA6F7.toInt()
    private val STRING = 0xFFA6E3A1.toInt()
    private val NUMBER = 0xFFFAB387.toInt()
    private val COMMENT = 0xFF6C7086.toInt()
    private val TAG = 0xFFF38BA8.toInt()
    private val ATTR = 0xFFF9E2AF.toInt()
    private val FUNC = 0xFF89B4FA.toInt()
    private val VAR = 0xFFF5C2E7.toInt()

    private class Rule(val regex: Regex, val colors: IntArray)

    // warna untuk seluruh match
    private fun whole(p: String, c: Int, opts: Set<RegexOption> = emptySet()) =
        Rule(Regex(p, opts), intArrayOf(c))

    // warna per grup (grup 1, 2, ...)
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
        whole("""[.#][a-zA-Z_][\w-]*(?=[^;{}]*\{)""", TAG),
        groups("""([a-zA-Z-]+)\s*(?=:)""", ATTR),
        whole("""#[0-9a-fA-F]{3,8}\b|-?\b\d+(?:\.\d+)?(?:px|em|rem|%|vh|vw|vmin|vmax|s|ms|deg|fr)?""", NUMBER),
        whole("""@[a-zA-Z-]+""", KEYWORD),
        groups("""("(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*')|(/\*[\s\S]*?\*/)""", STRING, COMMENT)
    )

    private const val JS_KW =
        """\b(?:break|case|catch|class|const|continue|debugger|default|delete|do|else|export|extends|finally|for|function|if|import|in|instanceof|let|new|return|super|switch|this|throw|try|typeof|var|void|while|with|yield|async|await|of|from|null|true|false|undefined)\b"""

    private val JS = listOf(
        groups("""\b([a-zA-Z_$][\w$]*)(?=\()""", FUNC),
        whole("""\b\d+(?:\.\d+)?\b""", NUMBER),
        whole(JS_KW, KEYWORD),
        groups("""("(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|`(?:\\.|[^`\\])*`)|(//[^\n]*|/\*[\s\S]*?\*/)""", STRING, COMMENT)
    )

    private const val PHP_KW =
        """\b(?:abstract|and|array|as|break|case|catch|class|clone|const|continue|declare|default|do|echo|else|elseif|empty|endfor|endforeach|endif|endswitch|endwhile|extends|final|finally|fn|for|foreach|function|global|if|implements|include|include_once|instanceof|interface|isset|list|match|namespace|new|or|print|private|protected|public|require|require_once|return|static|switch|throw|trait|try|unset|use|var|while|xor|yield|null|true|false)\b"""

    private val PHP = listOf(
        groups("""\b([a-zA-Z_]\w*)(?=\()""", FUNC),
        whole("""\b\d+(?:\.\d+)?\b""", NUMBER),
        whole(PHP_KW, KEYWORD, setOf(RegexOption.IGNORE_CASE)),
        whole("""\$[a-zA-Z_]\w*""", VAR),
        whole("""<\?php|<\?=|<\?|\?>""", TAG),
        groups("""("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*')|(//[^\n]*|#[^\n]*|/\*[\s\S]*?\*/)""", STRING, COMMENT)
    )

    private val JSON = listOf(
        whole("""-?\b\d+(?:\.\d+)?(?:[eE][+-]?\d+)?\b""", NUMBER),
        whole("""\b(?:true|false|null)\b""", KEYWORD),
        whole("""\x22(?:\\.|[^\x22\\\n])*\x22""", STRING),
        groups("""\x22(?:\\.|[^\x22\\\n])*\x22\s*(:)""", TAG)
    )

    private val SCRIPT_BLOCK = Regex("""<script[^>]*>([\s\S]*?)</script>""", RegexOption.IGNORE_CASE)
    private val STYLE_BLOCK = Regex("""<style[^>]*>([\s\S]*?)</style>""", RegexOption.IGNORE_CASE)
    private val PHP_BLOCK = Regex("""<\?(?:php|=)?[\s\S]*?(?:\?>|\z)""")

    fun apply(e: Editable, ext: String) {
        for (s in e.getSpans(0, e.length, ForegroundColorSpan::class.java)) e.removeSpan(s)
        val text = e.toString()
        when (ext) {
            "html", "htm" -> {
                run(e, text, HTML, 0, text.length)
                embedded(e, text)
            }
            "php", "phtml" -> {
                run(e, text, HTML, 0, text.length)
                embedded(e, text)
                for (m in PHP_BLOCK.findAll(text)) {
                    run(e, text, PHP, m.range.first, m.range.last + 1)
                }
            }
            "css" -> run(e, text, CSS, 0, text.length)
            "js", "mjs", "cjs", "ts", "jsx", "tsx" -> run(e, text, JS, 0, text.length)
            "json" -> run(e, text, JSON, 0, text.length)
        }
    }

    private fun embedded(e: Editable, text: String) {
        for (m in SCRIPT_BLOCK.findAll(text)) {
            val g = m.groups[1] ?: continue
            if (g.value.isNotEmpty()) run(e, text, JS, g.range.first, g.range.last + 1)
        }
        for (m in STYLE_BLOCK.findAll(text)) {
            val g = m.groups[1] ?: continue
            if (g.value.isNotEmpty()) run(e, text, CSS, g.range.first, g.range.last + 1)
        }
    }

    private fun run(e: Editable, text: String, rules: List<Rule>, start: Int, end: Int) {
        val seg = if (start == 0 && end == text.length) text else text.substring(start, end)
        for (r in rules) {
            for (m in r.regex.findAll(seg)) {
                for (i in r.colors.indices) {
                    val c = r.colors[i]
                    if (c == 0) continue
                    val g = m.groups[i] ?: continue
                    if (g.value.isEmpty()) continue
                    e.setSpan(
                        ForegroundColorSpan(c),
                        start + g.range.first,
                        start + g.range.last + 1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
            }
        }
    }
}
