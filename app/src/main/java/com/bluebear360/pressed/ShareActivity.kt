package com.bluebear360.pressed

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileInputStream

/**
 * Opens when something is shared to Pressed. Builds the PDF, then asks
 * where to save it. Web links go through Android's print screen instead.
 */
class ShareActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var pageSizeSection: View
    private lateinit var createButton: Button
    private lateinit var openButton: Button
    private lateinit var shareButton: Button
    private lateinit var doneButton: Button
    private lateinit var webView: WebView

    private val main = Handler(Looper.getMainLooper())
    private var input: ShareInput? = null
    private var builtFile: File? = null
    private var savedUri: Uri? = null
    private var suggestedName = "Pressed.pdf"
    private var printStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_share)
        findViewById<View>(R.id.root).padForSystemBars()

        status = findViewById(R.id.status)
        progress = findViewById(R.id.progress)
        pageSizeSection = findViewById(R.id.page_size_section)
        createButton = findViewById(R.id.create)
        openButton = findViewById(R.id.open)
        shareButton = findViewById(R.id.share)
        doneButton = findViewById(R.id.done)
        webView = findViewById(R.id.web)

        findViewById<RadioGroup>(R.id.page_size).bindPageSize(Prefs(this))
        doneButton.setOnClickListener { finish() }
        openButton.setOnClickListener { openPdf() }
        shareButton.setOnClickListener { sharePdf() }

        val parsed = try {
            ShareInput.from(this, intent)
        } catch (e: UnsupportedFileException) {
            showError(e.message ?: "Pressed can't convert this.")
            return
        } catch (e: Exception) {
            showError("Pressed couldn't read what was shared.")
            return
        }
        if (parsed == null) {
            showError("Nothing was shared that Pressed can turn into a PDF.")
            return
        }

        input = parsed
        suggestedName = parsed.suggestedName
        status.text = parsed.summary
        pageSizeSection.visibility = if (parsed.usesPageSize) View.VISIBLE else View.GONE
        createButton.text = getString(if (parsed.usesPageSize) R.string.create_pdf else R.string.save_pdf)
        createButton.setOnClickListener {
            if (builtFile != null) askWhereToSave() else start()
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        webView.destroy()
        super.onDestroy()
    }

    private fun start() {
        val current = input ?: return
        val size = Prefs(this).pageSize
        val url = current.webUrl
        if (url != null) {
            printWebPage(url, size)
            return
        }

        setBusy(true, getString(R.string.creating))
        Thread {
            val out = File(cacheDir, "pressed-output.pdf")
            val error: String? = try {
                PdfBuilder(applicationContext, size).build(current.items, out)
                null
            } catch (e: UnsupportedFileException) {
                e.message
            } catch (e: OutOfMemoryError) {
                "This is too large to convert on this phone. Try fewer files at once."
            } catch (e: Throwable) {
                "Something went wrong (${e.javaClass.simpleName})."
            }
            main.post {
                if (isFinishing || isDestroyed) return@post
                setBusy(false, null)
                if (error != null) {
                    showError("Couldn't create the PDF. $error")
                } else {
                    builtFile = out
                    pageSizeSection.visibility = View.GONE
                    createButton.text = getString(R.string.save_pdf)
                    askWhereToSave()
                }
            }
        }.start()
    }

    private fun askWhereToSave() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_TITLE, suggestedName)
        try {
            startActivityForResult(intent, REQ_SAVE)
        } catch (e: ActivityNotFoundException) {
            showError("This phone has no app for choosing where to save files.")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SAVE) return
        val target = data?.data
        val file = builtFile
        if (resultCode != RESULT_OK || target == null || file == null) {
            status.text = getString(R.string.not_saved)
            return
        }

        setBusy(true, getString(R.string.saving))
        Thread {
            val ok = try {
                val out = contentResolver.openOutputStream(target, "w")
                    ?: throw IllegalStateException("no output stream")
                out.use { dst -> FileInputStream(file).use { src -> src.copyTo(dst) } }
                true
            } catch (e: Exception) {
                false
            }
            main.post {
                if (isFinishing || isDestroyed) return@post
                setBusy(false, null)
                if (ok) {
                    savedUri = target
                    file.delete()
                    builtFile = null
                    val name = ShareInput.displayName(this, target) ?: suggestedName
                    status.text = getString(R.string.saved_as, name)
                    createButton.visibility = View.GONE
                    openButton.visibility = View.VISIBLE
                    shareButton.visibility = View.VISIBLE
                } else {
                    status.text = getString(R.string.save_failed)
                }
            }
        }.start()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun printWebPage(url: String, size: PageSize) {
        setBusy(true, getString(R.string.loading_page))
        createButton.visibility = View.GONE
        pageSizeSection.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.settings.javaScriptEnabled = true
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                if (printStarted) return
                // Pages often finish loading more than once; wait for it to settle.
                main.removeCallbacksAndMessages(null)
                main.postDelayed({ launchPrint(size) }, 1500)
            }
        }
        webView.loadUrl(url)
    }

    private fun launchPrint(size: PageSize) {
        if (printStarted || isFinishing || isDestroyed) return
        printStarted = true
        val jobName = suggestedName.removeSuffix(".pdf")
        val attributes = PrintAttributes.Builder()
            .setMediaSize(
                if (size == PageSize.A4) PrintAttributes.MediaSize.ISO_A4
                else PrintAttributes.MediaSize.NA_LETTER
            )
            .build()
        val printManager = getSystemService(PRINT_SERVICE) as PrintManager
        printManager.print(jobName, webView.createPrintDocumentAdapter(jobName), attributes)
        setBusy(false, getString(R.string.web_hint))
    }

    private fun openPdf() {
        val uri = savedUri ?: return
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_viewer, Toast.LENGTH_LONG).show()
        } catch (e: SecurityException) {
            Toast.makeText(this, R.string.no_viewer, Toast.LENGTH_LONG).show()
        }
    }

    private fun sharePdf() {
        val uri = savedUri ?: return
        val intent = Intent(Intent.ACTION_SEND)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.share_pdf)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.share_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun setBusy(busy: Boolean, message: String?) {
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        createButton.isEnabled = !busy
        if (message != null) status.text = message
    }

    private fun showError(message: String) {
        status.text = message
        progress.visibility = View.GONE
        pageSizeSection.visibility = View.GONE
        createButton.visibility = View.GONE
        doneButton.visibility = View.VISIBLE
    }

    companion object {
        private const val REQ_SAVE = 2
    }
}
