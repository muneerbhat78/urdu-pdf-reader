package com.example.urdureader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View

data class OcrWord(val text: String, val box: Rect)

class PageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var pageBitmap: Bitmap? = null
    private var words: List<OcrWord> = emptyList()
    private val drawMatrix = Matrix()

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.argb(220, 0, 120, 255)
    }

    fun setPage(bmp: Bitmap?) {
        pageBitmap = bmp
        words = emptyList()
        updateMatrix()
        invalidate()
    }

    fun setWords(list: List<OcrWord>) {
        words = list
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateMatrix()
    }

    // Fit the page inside the view, centered (same as fitCenter).
    private fun updateMatrix() {
        val bmp = pageBitmap ?: return
        if (width == 0 || height == 0) return
        val scale = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val dx = (width - bmp.width * scale) / 2f
        val dy = (height - bmp.height * scale) / 2f
        drawMatrix.reset()
        drawMatrix.postScale(scale, scale)
        drawMatrix.postTranslate(dx, dy)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = pageBitmap ?: return
        canvas.drawBitmap(bmp, drawMatrix, bitmapPaint)
        canvas.save()
        canvas.concat(drawMatrix)
        for (w in words) canvas.drawRect(w.box, boxPaint)
        canvas.restore()
    }
}
