package com.example.urdureader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

data class OcrWord(val text: String, val box: Rect)

class PageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var pageBitmap: Bitmap? = null
    private var words: List<OcrWord> = emptyList()

    private val baseMatrix = Matrix()   // fits the page inside the view
    private val userMatrix = Matrix()   // zoom and pan from the user
    private val drawMatrix = Matrix()   // base + user
    private val values = FloatArray(9)

    private val maxZoom = 4f

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.argb(220, 0, 120, 255)
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val current = userScale()
                val target = (current * detector.scaleFactor).coerceIn(1f, maxZoom)
                val factor = target / current
                userMatrix.postScale(factor, factor, detector.focusX, detector.focusY)
                applyMatrices()
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float
            ): Boolean {
                userMatrix.postTranslate(-distanceX, -distanceY)
                applyMatrices()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (userScale() > 1.01f) {
                    userMatrix.reset()
                } else {
                    userMatrix.postScale(2.5f, 2.5f, e.x, e.y)
                }
                applyMatrices()
                return true
            }
        }
    )

    fun setPage(bmp: Bitmap?) {
        pageBitmap = bmp
        words = emptyList()
        userMatrix.reset()
        updateBaseMatrix()
        applyMatrices()
    }

    fun setWords(list: List<OcrWord>) {
        words = list
        invalidate()
    }

    private fun userScale(): Float {
        userMatrix.getValues(values)
        return values[Matrix.MSCALE_X]
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateBaseMatrix()
        applyMatrices()
    }

    // Fit the page inside the view, centered.
    private fun updateBaseMatrix() {
        val bmp = pageBitmap ?: return
        if (width == 0 || height == 0) return
        val scale = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val dx = (width - bmp.width * scale) / 2f
        val dy = (height - bmp.height * scale) / 2f
        baseMatrix.reset()
        baseMatrix.postScale(scale, scale)
        baseMatrix.postTranslate(dx, dy)
    }

    // Keep the page from being dragged out of view.
    private fun clampPan() {
        val bmp = pageBitmap ?: return
        if (width == 0 || height == 0) return
        val m = Matrix(baseMatrix)
        m.postConcat(userMatrix)
        val r = RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
        m.mapRect(r)

        var dx = 0f
        var dy = 0f
        if (r.width() <= width) {
            dx = (width - r.width()) / 2f - r.left
        } else {
            if (r.left > 0f) dx = -r.left
            else if (r.right < width) dx = width - r.right
        }
        if (r.height() <= height) {
            dy = (height - r.height()) / 2f - r.top
        } else {
            if (r.top > 0f) dy = -r.top
            else if (r.bottom < height) dy = height - r.bottom
        }
        userMatrix.postTranslate(dx, dy)
    }

    private fun applyMatrices() {
        clampPan()
        drawMatrix.set(baseMatrix)
        drawMatrix.postConcat(userMatrix)
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) gestureDetector.onTouchEvent(event)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = pageBitmap ?: return
        canvas.save()
        canvas.concat(drawMatrix)
        canvas.drawBitmap(bmp, 0f, 0f, bitmapPaint)

        drawMatrix.getValues(values)
        val total = values[Matrix.MSCALE_X]
        boxPaint.strokeWidth = 3f / (if (total > 0f) total else 1f)
        for (w in words) canvas.drawRect(w.box, boxPaint)
        canvas.restore()
    }
}
