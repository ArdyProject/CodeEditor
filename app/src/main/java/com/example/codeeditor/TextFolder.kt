package com.example.codeeditor

/**
 * Supaya editor tetap ringan:
 * - data URI base64 yang panjang (gambar/font inline) dilipat jadi placeholder pendek,
 *   dan dikembalikan utuh saat file disimpan.
 * - file dengan baris sangat panjang / ukuran besar dibuka mode baca-saja dalam bentuk terpotong.
 */
object TextFolder {
    private val DATA_URI = Regex("""(data:[\w/+.\-]+;base64,)([A-Za-z0-9+/=]{300,})""")
    private val TOKEN = Regex("""⟦blob#(\d+) [^⟧]*⟧""")

    class Result(val text: String, val blobs: List<String>)

    fun fold(src: String): Result {
        if (!src.contains("base64,")) return Result(src, emptyList())
        val blobs = ArrayList<String>()
        val sb = StringBuilder(src.length / 2)
        var last = 0
        for (m in DATA_URI.findAll(src)) {
            sb.append(src, last, m.range.first)
            val data = m.groupValues[2]
            sb.append(m.groupValues[1])
                .append("⟦blob#").append(blobs.size).append(' ')
                .append(data.length).append(" karakter⟧")
            blobs.add(data)
            last = m.range.last + 1
        }
        sb.append(src, last, src.length)
        return Result(sb.toString(), blobs)
    }

    fun unfold(text: String, blobs: List<String>): String {
        if (blobs.isEmpty()) return text
        return TOKEN.replace(text) { m ->
            val idx = m.groupValues[1].toIntOrNull()
            if (idx != null && idx >= 0 && idx < blobs.size) blobs[idx] else ""
        }
    }

    fun maxLineLength(s: String): Int {
        var max = 0
        var start = 0
        while (true) {
            val i = s.indexOf('\n', start)
            val end = if (i < 0) s.length else i
            if (end - start > max) max = end - start
            if (i < 0) break
            start = i + 1
        }
        return max
    }

    /** Versi ringan untuk mode baca-saja: baris dipotong 2000 karakter, total maks 400.000 karakter. */
    fun makeReadable(s: String): String {
        val lineLimit = 2000
        val totalLimit = 400_000
        val sb = StringBuilder()
        var start = 0
        while (true) {
            val i = s.indexOf('\n', start)
            val end = if (i < 0) s.length else i
            val len = end - start
            if (len > lineLimit) {
                sb.append(s, start, start + lineLimit).append(" …[+").append(len - lineLimit).append(" karakter disembunyikan]")
            } else {
                sb.append(s, start, end)
            }
            if (i < 0) break
            sb.append('\n')
            start = i + 1
            if (sb.length > totalLimit) {
                sb.append("\n…[file dipotong, hanya bagian awal yang ditampilkan]")
                break
            }
        }
        return sb.toString()
    }
}
