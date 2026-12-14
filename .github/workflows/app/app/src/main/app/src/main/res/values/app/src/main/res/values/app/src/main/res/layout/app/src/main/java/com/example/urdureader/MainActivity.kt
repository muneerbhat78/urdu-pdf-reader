package com.example.urdureader

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var pageView: ImageView
    private lateinit var pageInfo: TextView
    private lateinit var btnPrev: Button
    private lateinit var btnNext: Button

    private var fd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var currentPage = 0

    // PdfRenderer allows only one open page at a time, so render on one thread.
    private val renderExecutor = Executors.newSingleThreadExecutor()

    private val pickPdf = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? -> uri?.let { openPdf(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        pageView = findViewById(R.id.pageView)
        pageInfo = findViewById(R.id.pageInfo)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)

        findViewById<Button>(R.id.btnOpen).setOnClickListener {
            pickPdf.launch(arrayOf("application/pdf"))
        }
        btnPrev.setOnClickListener { showPage(currentPage - 1) }
        btnNext.setOnClickListener { showPage(currentPage + 1) }
    }

    private fun openPdf(uri: Uri) {
        try {
            closeRenderer()
            fd = contentResolver.openFileDescriptor(uri, "r")
            renderer = PdfRenderer(fd!!)
            showPage(0)
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open PDF: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showPage(index: Int) {
        val r = renderer ?: return
        if (index < 0 || index >= r.pageCount) return
        currentPage = index
        pageInfo.text = "${index + 1} / ${r.pageCount}"

        // Render at 2x screen width so text stays sharp (and OCR-ready later).
        val targetWidth = resources.displayMetrics.widthPixels * 2

        renderExecutor.execute {
            val bitmap = try {
                r.openPage(index).use { page ->
                    val scale = targetWidth.toFloat() / page.width
                    val bmp = Bitmap.createBitmap(
                        targetWidth, (page.height * scale).toInt(), Bitmap.Config.ARGB_8888
                    )
                    bmp.eraseColor(Color.WHITE) // required, otherwise background is transparent
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                // Ignore stale results if the user already moved to another page.
                if (bitmap != null && index == currentPage) pageView.setImageBitmap(bitmap)
            }
        }
    }

    private fun closeRenderer() {
        renderer?.close()
        fd?.close()
        renderer = null
        fd = null
    }

    override fun onDestroy() {
        renderExecutor.shutdown()
        closeRenderer()
        super.onDestroy()
    }
}
