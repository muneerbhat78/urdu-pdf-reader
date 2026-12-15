package com.example.urdureader

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var pageView: PageView
    private lateinit var pageInfo: TextView
    private lateinit var btnPrev: Button
    private lateinit var btnNext: Button
    private lateinit var btnOcr: Button

    private var fd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var currentPage = 0
    private var currentBitmap: Bitmap? = null

    // OCR results cached per page (only touched on the UI thread).
    private val ocrCache = HashMap<Int, List<OcrWord>>()

    // PdfRenderer allows only one open page at a time, so render on one thread.
    private val renderExecutor = Executors.newSingleThreadExecutor()
    private val ocrExecutor = Executors.newSingleThreadExecutor()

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
        btnOcr = findViewById(R.id.btnOcr)

        findViewById<Button>(R.id.btnOpen).setOnClickListener {
            pickPdf.launch(arrayOf("application/pdf"))
        }
        btnPrev.setOnClickListener { showPage(currentPage - 1) }
        btnNext.setOnClickListener { showPage(currentPage + 1) }
        btnOcr.setOnClickListener { runOcr() }
    }

    private fun openPdf(uri: Uri) {
        try {
            closeRenderer()
            ocrCache.clear()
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

        // Render at 2x screen width so text stays sharp for OCR.
        val targetWidth = resources.displayMetrics.widthPixels * 2

        renderExecutor.execute {
            val bitmap = try {
                r.openPage(index).use { page ->
                    val scale = targetWidth.toFloat() / page.width
                    val bmp = Bitmap.createBitmap(
                        targetWidth, (page.height * scale).toInt(), Bitmap.Config.ARGB_8888
                    )
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                // Ignore stale results if the user already moved to another page.
                if (bitmap != null && index == currentPage) {
                    currentBitmap = bitmap
                    pageView.setPage(bitmap)
                    ocrCache[index]?.let { pageView.setWords(it) }
                }
            }
        }
    }

    private fun runOcr() {
        val bmp = currentBitmap
        if (bmp == null) {
            Toast.makeText(this, "Open a PDF first", Toast.LENGTH_SHORT).show()
            return
        }
        val index = currentPage
        ocrCache[index]?.let {
            pageView.setWords(it)
            return
        }

        btnOcr.isEnabled = false
        btnOcr.text = "Reading..."

        ocrExecutor.execute {
            var words: List<OcrWord> = emptyList()
            var error: String? = null
            try {
                words = recognize(bmp)
            } catch (e: Throwable) {
                error = e.message ?: e.javaClass.simpleName
            }
            runOnUiThread {
                btnOcr.isEnabled = true
                btnOcr.text = "Find words"
                if (error != null) {
                    Toast.makeText(this, "OCR failed: $error", Toast.LENGTH_LONG).show()
                } else {
                    ocrCache[index] = words
                    if (index == currentPage) pageView.setWords(words)
                    Toast.makeText(this, "Found ${words.size} words", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // Copies the Urdu model out of assets on first use, then runs Tesseract.
    private fun recognize(bmp: Bitmap): List<OcrWord> {
        val tessDir = File(filesDir, "tessdata")
        if (!tessDir.exists()) tessDir.mkdirs()
        val model = File(tessDir, "urd.traineddata")
        if (!model.exists()) {
            val tmp = File(tessDir, "urd.traineddata.tmp")
            assets.open("urd.traineddata").use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            tmp.renameTo(model)
        }

        val tess = TessBaseAPI()
        try {
            if (!tess.init(filesDir.absolutePath, "urd")) {
                throw IllegalStateException("Could not load Urdu model")
            }
            tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
            tess.setImage(bmp)
                        val fullText = tess.getUTF8Text() // runs the recognition
            if (fullText.isNullOrBlank()) return emptyList()

            val result = ArrayList<OcrWord>()
            val iter = tess.resultIterator
            if (iter != null) {
                iter.begin()
                do {
                    val text = iter.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                    val box = iter.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                    if (!text.isNullOrBlank() && box != null) {
                        result.add(OcrWord(text.trim(), box))
                    }
                } while (iter.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
                iter.delete()
            }
            return result
        } finally {
            tess.recycle()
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
        ocrExecutor.shutdown()
        closeRenderer()
        super.onDestroy()
    }
}
