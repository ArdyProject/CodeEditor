package com.example.codeeditor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Editable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatEditText
import kotlin.math.abs

/** EditText dengan nomor baris (digambar di kiri) dan zoom font dua jari. */
class CodeEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.editTextStyle
) : AppCompatEditText(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val padOther = (12 * density).toInt()
    private val gutterPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gutterBgPaint = Paint()
    private var lineNos = IntArray(0)
    private var dirty = true
    private var gutterDigits = 0
    private var gutterWidth = 0f
    private var scaling = false

    private val minPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 8f, resources.displayMetrics)
    private val maxPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 30f, resources.displayMetrics)

    var onZoomFinished: ((Float) -> Unit)? = null

    var showLineNumbers: Boolean = true
        set(value) {
            field = value
            refreshGutter(true)
            invalidate()
        }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val f = detector.scaleFactor
            if (abs(f - 1f) < 0.03f) return false
            setTextSizePx((textSize * f).coerceIn(minPx, maxPx))
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            onZoomFinished?.invoke(textSize)
        }
    })

    init {
        gutterPaint.color = 0xFF6C7086.toInt()
        gutterPaint.textAlign = Paint.Align.RIGHT
        gutterPaint.typeface = android.graphics.Typeface.MONOSPACE
        gutterBgPaint.color = 0xFF181825.toInt()
    }

    // AppCompatEditText mengembalikan Editable? — kita paksa non-null agar kode lain tidak perlu "!!"
    override fun getText(): Editable =
        super.getText() ?: Editable.Factory.getInstance().newEditable("")

    fun setTextSizePx(px: Float) {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
        dirty = true
        refreshGutter(true)
    }

    /** Hitung ulang lebar gutter kalau jumlah digit nomor baris berubah. */
    fun refreshGutter(force: Boolean = false) {
        gutterPaint.textSize = textSize * 0.8f
        val lines = maxOf(layout?.lineCount ?: 1, 1)
        val digits = if (!showLineNumbers) 0 else maxOf(3, lines.toString().length)
        if (digits == gutterDigits && !force) return
        gutterDigits = digits
        if (digits == 0) {
            gutterWidth = 0f
            setPadding(padOther, padOther, padOther, padOther)
        } else {
            gutterWidth = gutterPaint.measureText("8") * digits + 10 * density
            setPadding((gutterWidth + 8 * density).toInt(), padOther, padOther, padOther)
        }
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        dirty = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        dirty = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!showLineNumbers || gutterDigits == 0) return
        val l = layout ?: return
        val txt = text ?: return

        if (dirty || lineNos.size < l.lineCount) {
            val n = l.lineCount
            if (lineNos.size < n) lineNos = IntArray(n + 64)
            var num = 0
            for (i in 0 until n) {
                val st = l.getLineStart(i)
                if (i == 0 || (st > 0 && st <= txt.length && txt[st - 1] == '\n')) {
                    num++
                    lineNos[i] = num
                } else {
                    lineNos[i] = 0
                }
            }
            dirty = false
        }

        val left = scrollX.toFloat()
        val top = scrollY.toFloat()
        canvas.drawRect(left, top, left + gutterWidth, top + height, gutterBgPaint)

        val first = l.getLineForVertical(scrollY)
        val last = minOf(l.getLineForVertical(scrollY + height), l.lineCount - 1)
        val x = left + gutterWidth - 6 * density
        val offsetY = extendedPaddingTop.toFloat()
        for (i in first..last) {
            if (i < lineNos.size && lineNos[i] > 0) {
                canvas.drawText(lineNos[i].toString(), x, offsetY + l.getLineBaseline(i), gutterPaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress || event.pointerCount > 1) {
            if (!scaling) {
                scaling = true
                val c = MotionEvent.obtain(event)
                c.action = MotionEvent.ACTION_CANCEL
                super.onTouchEvent(c)
                c.recycle()
            }
            return true
        }
        if (scaling) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                scaling = false
            }
            return true
        }
        return super.onTouchEvent(event)
    }
}
