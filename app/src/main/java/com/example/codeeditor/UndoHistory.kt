package com.example.codeeditor

import android.os.SystemClock

/** Riwayat undo/redo per tab. Ketikan beruntun digabung jadi satu langkah. */
class UndoHistory {
    class Edit(var start: Int, var old: String, var new: String, var time: Long)

    private val undo = ArrayList<Edit>()
    private val redo = ArrayList<Edit>()

    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()

    fun clear() {
        undo.clear()
        redo.clear()
    }

    fun record(start: Int, old: String, new: String) {
        if (old == new) return
        if (old.length > LIMIT || new.length > LIMIT) {
            clear()
            return
        }
        redo.clear()
        val now = SystemClock.uptimeMillis()
        val last = undo.lastOrNull()
        if (last != null && now - last.time < MERGE_MS) {
            // penggantian berantai (komposisi keyboard): "a" -> "ab"
            if (start == last.start && old == last.new && last.new.length + new.length < LIMIT) {
                last.new = new
                last.time = now
                return
            }
            // mengetik berurutan
            if (old.isEmpty() && last.old.isEmpty() && start == last.start + last.new.length &&
                !new.contains('\n') && last.new.length + new.length < LIMIT
            ) {
                last.new += new
                last.time = now
                return
            }
            // backspace berurutan
            if (new.isEmpty() && last.new.isEmpty() && start + old.length == last.start &&
                last.old.length + old.length < LIMIT
            ) {
                last.start = start
                last.old = old + last.old
                last.time = now
                return
            }
        }
        undo.add(Edit(start, old, new, now))
        if (undo.size > MAX_STEPS) undo.removeAt(0)
    }

    fun popUndo(): Edit? {
        if (undo.isEmpty()) return null
        val e = undo.removeAt(undo.size - 1)
        redo.add(e)
        return e
    }

    fun popRedo(): Edit? {
        if (redo.isEmpty()) return null
        val e = redo.removeAt(redo.size - 1)
        undo.add(e)
        return e
    }

    companion object {
        private const val LIMIT = 50_000
        private const val MAX_STEPS = 300
        private const val MERGE_MS = 1500L
    }
}
