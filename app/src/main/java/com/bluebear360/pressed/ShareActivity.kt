package com.bluebear360.pressed

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.Size
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileInputStream
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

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
    private lateinit var sortButton: Button
    private lateinit var sortSection: View
    private lateinit var sortList: LinearLayout
    private lateinit var sortDone: Button

    private val main = Handler(Looper.getMainLooper())
    private var input: ShareInput? = null
    private var builtFile: File? = null
    private var savedUri: Uri? = null
    private var suggestedName = "Pressed.pdf"
    private var printStarted = false

    /** The shared files in the order they'll go into the PDF. */
    private val items = mutableListOf<Item>()
    private var sortedOnce = false
    private var createAfterSort = false
    private val thumbs = HashMap<Uri, Bitmap?>()
    private val thumbLoader: ExecutorService = Executors.newSingleThreadExecutor()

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
        sortButton = findViewById(R.id.sort)
        sortSection = findViewById(R.id.sort_section)
        sortList = findViewById(R.id.sort_list)
        sortDone = findViewById(R.id.sort_done)

        sortButton.setOnClickListener { openSorter(createAfter = false) }
        sortDone.setOnClickListener { closeSorter() }
        findViewById<Button>(R.id.sort_name).setOnClickListener {
            items.sortWith(Comparator { a, b -> naturalCompare(a.displayName() ?: "", b.displayName() ?: "") })
            renderSortList()
        }
        findViewById<Button>(R.id.sort_reverse).setOnClickListener {
            items.reverse()
            renderSortList()
        }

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
        items.addAll(parsed.items)
        sortButton.visibility = if (items.size > 1) View.VISIBLE else View.GONE
        suggestedName = parsed.suggestedName
        status.text = parsed.summary
        pageSizeSection.visibility = if (parsed.usesPageSize) View.VISIBLE else View.GONE
        createButton.text = getString(if (parsed.usesPageSize) R.string.create_pdf else R.string.save_pdf)
        createButton.setOnClickListener {
            when {
                builtFile != null -> askWhereToSave()
                shouldOfferSort() -> showSortPrompt()
                else -> start()
            }
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        thumbLoader.shutdownNow()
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
        sortButton.visibility = View.GONE
        val ordered = items.toList()
        Thread {
            val out = File(cacheDir, "pressed-output.pdf")
            val error: String? = try {
                PdfBuilder(applicationContext, size).build(ordered, out)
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
        sortButton.visibility = View.GONE
        sortSection.visibility = View.GONE
        doneButton.visibility = View.VISIBLE
    }

    // ---- Sorting ----

    private fun shouldOfferSort(): Boolean =
        items.size > 1 && !sortedOnce && input?.webUrl == null && Prefs(this).askToSort

    private fun showSortPrompt() {
        AlertDialog.Builder(this)
            .setTitle(R.string.sort_prompt_title)
            .setMessage(getString(R.string.sort_prompt_body, items.size))
            .setPositiveButton(R.string.sort_pages) { _, _ -> openSorter(createAfter = true) }
            .setNegativeButton(R.string.keep_order) { _, _ -> start() }
            .setNeutralButton(R.string.dont_ask) { _, _ ->
                Prefs(this).askToSort = false
                start()
            }
            .show()
    }

    private fun openSorter(createAfter: Boolean) {
        createAfterSort = createAfter
        status.text = getString(R.string.sort_hint)
        pageSizeSection.visibility = View.GONE
        createButton.visibility = View.GONE
        sortButton.visibility = View.GONE
        doneButton.visibility = View.GONE
        sortDone.text = getString(if (createAfter) R.string.sort_done_create else R.string.sort_done)
        sortSection.visibility = View.VISIBLE
        renderSortList()
    }

    private fun closeSorter() {
        sortedOnce = true
        sortSection.visibility = View.GONE
        status.text = getString(
            R.string.sorted_summary,
            input?.summary ?: "",
            items.mapIndexed { i, item -> "${i + 1}. ${item.displayName() ?: "Text"}" }.joinToString("  "),
        )
        pageSizeSection.visibility = View.VISIBLE
        createButton.visibility = View.VISIBLE
        sortButton.visibility = View.VISIBLE
        doneButton.visibility = View.VISIBLE
        if (createAfterSort) start()
    }

    private fun renderSortList() {
        sortList.removeAllViews()
        items.forEachIndexed { index, item ->
            val row = layoutInflater.inflate(R.layout.item_sort_row, sortList, false)
            val name = item.displayName() ?: "Text"
            row.findViewById<TextView>(R.id.name).text = "${index + 1}. $name"

            val up = row.findViewById<ImageButton>(R.id.up)
            val down = row.findViewById<ImageButton>(R.id.down)
            up.isEnabled = index > 0
            down.isEnabled = index < items.size - 1
            up.imageAlpha = if (up.isEnabled) 255 else 60
            down.imageAlpha = if (down.isEnabled) 255 else 60
            up.contentDescription = getString(R.string.move_up) + ": " + name
            down.contentDescription = getString(R.string.move_down) + ": " + name
            up.setOnClickListener { move(index, index - 1) }
            down.setOnClickListener { move(index, index + 1) }

            val thumb = row.findViewById<ImageView>(R.id.thumb)
            val badge = row.findViewById<TextView>(R.id.badge)
            when (item) {
                is Item.Image -> loadThumb(item.uri, thumb)
                is Item.Pdf -> badge.text = "PDF"
                is Item.TextFile -> badge.text = "TXT"
                is Item.PlainText -> badge.text = "TXT"
            }
            sortList.addView(row)
        }
    }

    private fun move(from: Int, to: Int) {
        if (to < 0 || to >= items.size) return
        Collections.swap(items, from, to)
        renderSortList()
        // Keep focus on the moved file's arrow for keyboard and TalkBack users.
        sortList.getChildAt(to)?.findViewById<View>(if (to < from) R.id.up else R.id.down)?.let {
            if (it.isEnabled) it.requestFocus()
        }
    }

    private fun loadThumb(uri: Uri, view: ImageView) {
        if (thumbs.containsKey(uri)) {
            view.setImageBitmap(thumbs[uri])
            return
        }
        view.tag = uri
        thumbLoader.execute {
            val bmp = makeThumb(uri)
            main.post {
                thumbs[uri] = bmp
                if (view.tag == uri) view.setImageBitmap(bmp)
            }
        }
    }

    private fun makeThumb(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                return contentResolver.loadThumbnail(uri, Size(160, 160), null)
            } catch (e: Exception) {
                // Fall through to decoding it ourselves.
            }
        }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0) return null
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 160) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        private const val REQ_SAVE = 2
    }
}
