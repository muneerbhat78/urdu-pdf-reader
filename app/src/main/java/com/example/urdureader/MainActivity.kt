package com.example.urdureader

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.googlecode.tesseract.android.TessBaseAPI
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var pageView: PageView
    private lateinit var pageInfo: TextView
    private lateinit var btnPrev: Button
    private lateinit var btnNext: Button
    private lateinit var btnOcr: Button
    private lateinit var btnDelete: Button

    private var fd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var currentUri: Uri? = null
    private var currentPage = 0
    private var currentBitmap: Bitmap? = null
    private var pendingDeleteIndex = -1

    // OCR results cached per page (only touched on the UI thread).
    private val ocrCache = HashMap<Int, List<OcrWord>>()

    // PdfRenderer allows only one open page at a time, so render on one thread.
    private val renderExecutor = Executors.newSingleThreadExecutor()
    private val ocrExecutor = Executors.newSingleThreadExecutor()
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val pickPdf = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? -> uri?.let { openPdf(it, 0) } }

    private val createEditedPdf = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { outUri: Uri? ->
        if (outUri != null) deletePageInto(outUri) else pendingDeleteIndex = -1
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        PDFBoxResourceLoader.init(applicationContext)

        pageView = findViewById(R.id.pageView)
        pageInfo = findViewById(R.id.pageInfo)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        btnOcr = findViewById(R.id.btnOcr)
        btnDelete = findViewById(R.id.btnDelete)

        findViewById<Button>(R.id.btnOpen).setOnClickListener {
            pickPdf.launch(arrayOf("application/pdf"))
        }
        btnPrev.setOnClickListener { showPage(currentPage - 1) }
        btnNext.setOnClickListener { showPage(currentPage + 1) }
        btnOcr.setOnClickListener { runOcr() }
        pageInfo.setOnClickListener { showJumpDialog() }
        btnDelete.setOnClickListener { confirmDelete() }
    }

    private fun openPdf(uri: Uri, startPage: Int) {
        try {
            closeRenderer()
            ocrCache.clear()
            fd = contentResolver.openFileDescriptor(uri, "r")
            val r = PdfRenderer(fd!!)
            renderer = r
            currentUri = uri
            showPage(startPage.coerceIn(0, r.pageCount - 1))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open PDF: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showPage(index: Int) {
        val r = renderer ?: return
        if (index < 0 || index >= r.pageCount) return
        currentPage = index
        pageInfo.text = "${index + 1} / ${r.pageCount}"

        // Render at 2x screen width so text stays sharp for OCR and zoom.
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

    // ---------- Jump to page ----------

    private fun showJumpDialog() {
        val r = renderer ?: return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1 - ${r.pageCount}"
        }
        AlertDialog.Builder(this)
            .setTitle("Go to page")
            .setView(input)
            .setPositiveButton("Go") { _, _ ->
                val n = input.text.toString().trim().toIntOrNull()
                if (n == null || n < 1 || n > r.pageCount) {
                    Toast.makeText(this, "Enter a page from 1 to ${r.pageCount}", Toast.LENGTH_SHORT).show()
                } else {
                    showPage(n - 1)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Delete page (saves an edited copy) ----------

    private fun confirmDelete() {
        val r = renderer
        val uri = currentUri
        if (r == null || uri == null) {
            Toast.makeText(this, "Open a PDF first", Toast.LENGTH_SHORT).show()
            return
        }
        if (r.pageCount <= 1) {
            Toast.makeText(this, "Cannot delete the only page", Toast.LENGTH_SHORT).show()
            return
        }
        val pageNo = currentPage + 1
        AlertDialog.Builder(this)
            .setTitle("Delete page $pageNo?")
            .setMessage("Your original file will not be changed. The book without this page is saved as a new copy.")
            .setPositiveButton("Delete & save copy") { _, _ ->
                pendingDeleteIndex = currentPage
                val base = displayName(uri).removeSuffix(".pdf").removeSuffix(".PDF")
                createEditedPdf.launch("${base}_edited.pdf")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun deletePageInto(outUri: Uri) {
        val src = currentUri
        val idx = pendingDeleteIndex
        pendingDeleteIndex = -1
        if (src == null || idx < 0) return

        Toast.makeText(this, "Saving copy...", Toast.LENGTH_SHORT).show()
        btnDelete.isEnabled = false

        ioExecutor.execute {
            var error: String? = null
            try {
                // Copy the source into the app cache so PDFBox can use temp files, not RAM.
                val tmp = File(cacheDir, "source.pdf")
                contentResolver.openInputStream(src)!!.use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                val doc = PDDocument.load(tmp, MemoryUsageSetting.setupTempFileOnly())
                try {
                    doc.removePage(idx)
                    contentResolver.openOutputStream(outUri, "w")!!.use { out -> doc.save(out) }
                } finally {
                    doc.close()
                    tmp.delete()
                }
            } catch (e: Throwable) {
                error = e.message ?: e.javaClass.simpleName
            }
            runOnUiThread {
                btnDelete.isEnabled = true
                if (error != null) {
                    Toast.makeText(this, "Delete failed: $error", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "Saved. Opening the edited copy.", Toast.LENGTH_LONG).show()
                    openPdf(outUri, idx)
                }
            }
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) return c.getString(0) ?: "book.pdf" }
        return "book.pdf"
    }

    // ---------- OCR ----------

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
        ioExecutor.shutdown()
        closeRenderer()
        super.onDestroy()
    }
}
