package com.bluebear360.pressed

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.DocumentsContract
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Opens when something is shared to Pressed (or picked on the home screen).
 * Everything happens in a bottom sheet over the app you shared from:
 * edit pages → create → preview → save → open or share.
 */
class ShareActivity : AppCompatActivity() {

    private enum class Mode { LOADING, EDIT, WORKING, PREVIEW, DONE, WEB, MESSAGE }

    private lateinit var dialog: BottomSheetDialog
    private lateinit var sheet: View
    private lateinit var status: TextView
    private lateinit var loading: CircularProgressIndicator
    private lateinit var editor: View
    private lateinit var working: View
    private lateinit var previewSection: View
    private lateinit var doneSection: View
    private lateinit var messageSection: View
    private lateinit var webView: WebView
    private lateinit var fileName: TextInputEditText
    private lateinit var optionsButton: MaterialButton
    private lateinit var pageCount: TextView
    private lateinit var pagesList: RecyclerView
    private lateinit var previewList: RecyclerView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var progressText: TextView
    private lateinit var primary: MaterialButton
    private lateinit var secondary: MaterialButton

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var thumbs: ThumbLoader
    private lateinit var options: Options

    private var imported: Imported? = null
    private val entries = mutableListOf<PageEntry>()
    private var pagesAdapter: PagesAdapter? = null
    private var output: File? = null
    private var savedUri: Uri? = null
    private var savedName: String = ""
    private val cancelled = AtomicBoolean(false)
    private var printStarted = false
    private var mode = Mode.LOADING

    private val saveAs = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri == null) {
            say(getString(R.string.not_saved))
        } else {
            writeTo(uri, keepAccess = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        options = prefs.options
        thumbs = ThumbLoader(this)

        sheet = LayoutInflater.from(this).inflate(R.layout.sheet_share, null, false)
        bindViews()

        dialog = BottomSheetDialog(this)
        dialog.setContentView(sheet)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener { if (!isFinishing) finish() }
        dialog.behavior.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
            isDraggable = false
        }
        dialog.setOnShowListener {
            // Use most of the screen height so the page grid has room.
            val container = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            container?.layoutParams?.let {
                it.height = (resources.displayMetrics.heightPixels * 0.92f).toInt()
                container.layoutParams = it
            }
        }
        dialog.show()

        setMode(Mode.LOADING, getString(R.string.reading))
        val intentCopy = intent
        Thread {
            val result = try {
                Importer(applicationContext).read(intentCopy)
            } catch (e: Throwable) {
                null
            }
            main.post { if (!isFinishing && !isDestroyed) onImported(result) }
        }.start()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        cancelled.set(true)
        thumbs.shutdown()
        webView.destroy()
        if (dialog.isShowing) dialog.dismiss()
        // Clean up this screen's own copies of shared files.
        imported?.entries?.filterIsInstance<PageEntry.PdfPage>()?.map { it.file }?.distinct()?.forEach { it.delete() }
        output?.delete()
        super.onDestroy()
    }

    private fun bindViews() {
        status = sheet.findViewById(R.id.status)
        loading = sheet.findViewById(R.id.loading)
        editor = sheet.findViewById(R.id.editor)
        working = sheet.findViewById(R.id.working)
        previewSection = sheet.findViewById(R.id.preview_section)
        doneSection = sheet.findViewById(R.id.done_section)
        messageSection = sheet.findViewById(R.id.message_section)
        webView = sheet.findViewById(R.id.web)
        fileName = sheet.findViewById(R.id.file_name)
        optionsButton = sheet.findViewById(R.id.options)
        pageCount = sheet.findViewById(R.id.page_count)
        pagesList = sheet.findViewById(R.id.pages)
        previewList = sheet.findViewById(R.id.preview)
        progress = sheet.findViewById(R.id.progress)
        progressText = sheet.findViewById(R.id.progress_text)
        primary = sheet.findViewById(R.id.primary)
        secondary = sheet.findViewById(R.id.secondary)

        sheet.findViewById<ImageButton>(R.id.close).setOnClickListener { dialog.dismiss() }
        sheet.findViewById<MaterialButton>(R.id.cancel).setOnClickListener {
            cancelled.set(true)
            progressText.text = getString(R.string.cancelling)
        }
        sheet.findViewById<MaterialButton>(R.id.sort_name).setOnClickListener { pagesAdapter?.sortByName() }
        sheet.findViewById<MaterialButton>(R.id.reverse).setOnClickListener { pagesAdapter?.reverse() }
        sheet.findViewById<MaterialButton>(R.id.back_to_edit).setOnClickListener { backToEdit() }
        sheet.findViewById<MaterialButton>(R.id.open).setOnClickListener { savedUri?.let { openPdf(it) } }
        sheet.findViewById<MaterialButton>(R.id.share).setOnClickListener { savedUri?.let { sharePdf(it) } }
        optionsButton.setOnClickListener { showOptions() }
        updateOptionsButton()
    }

    // ---- Modes ----

    private fun setMode(newMode: Mode, message: String? = null) {
        mode = newMode
        loading.visibility = if (newMode == Mode.LOADING) View.VISIBLE else View.GONE
        editor.visibility = if (newMode == Mode.EDIT) View.VISIBLE else View.GONE
        working.visibility = if (newMode == Mode.WORKING) View.VISIBLE else View.GONE
        previewSection.visibility = if (newMode == Mode.PREVIEW) View.VISIBLE else View.GONE
        doneSection.visibility = if (newMode == Mode.DONE) View.VISIBLE else View.GONE
        webView.visibility = if (newMode == Mode.WEB) View.VISIBLE else View.GONE
        messageSection.visibility = if (newMode == Mode.MESSAGE) View.VISIBLE else View.GONE
        if (message != null) say(message)

        secondary.visibility = View.GONE
        primary.visibility = View.VISIBLE
        primary.isEnabled = true
        when (newMode) {
            Mode.LOADING, Mode.WORKING -> primary.visibility = View.GONE
            Mode.EDIT -> setPrimary(R.string.create_pdf) { onCreatePressed() }
            Mode.PREVIEW -> {
                val folder = prefs.quickFolder
                if (folder != null) {
                    setPrimary(getString(R.string.save_to, prefs.quickFolderName ?: "folder")) { save(quick = true) }
                    setSecondary(R.string.save_as) { save(quick = false) }
                } else {
                    setPrimary(R.string.save_pdf) { save(quick = false) }
                }
            }
            Mode.DONE, Mode.MESSAGE -> setPrimary(R.string.done) { dialog.dismiss() }
            Mode.WEB -> setPrimary(R.string.done) { dialog.dismiss() }
        }
    }

    /** Shows a line under the title, or hides it when there is nothing to say. */
    private fun say(text: CharSequence) {
        status.text = text
        status.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun setPrimary(textRes: Int, action: () -> Unit) = setPrimary(getString(textRes), action)

    private fun setPrimary(text: String, action: () -> Unit) {
        primary.text = text
        primary.setOnClickListener { action() }
    }

    private fun setSecondary(textRes: Int, action: () -> Unit) {
        secondary.visibility = View.VISIBLE
        secondary.text = getString(textRes)
        secondary.setOnClickListener { action() }
    }

    // ---- After reading what was shared ----

    private fun onImported(result: Imported?) {
        if (result == null) {
            showMessage(getString(R.string.read_failed))
            return
        }
        imported = result
        fileName.setText(result.suggestedName)

        val url = result.webUrl
        if (url != null) {
            loadWebPage(url)
            return
        }

        if (result.entries.isEmpty()) {
            val office = result.office.firstOrNull()
            if (office != null) {
                showMessage(getString(R.string.office_message, office.name))
                sheet.findViewById<MaterialButton>(R.id.open_in_app).apply {
                    visibility = View.VISIBLE
                    setOnClickListener { openInDocumentApp(office) }
                }
            } else {
                val why = if (result.skipped.isEmpty()) "" else "\n\n" + result.skipped.joinToString("\n")
                showMessage(getString(R.string.nothing_to_convert) + why)
            }
            return
        }

        showEditor(result)
    }

    private fun showEditor(result: Imported) {
        entries.clear()
        entries.addAll(result.entries)
        val thumbPx = (128 * resources.displayMetrics.density).toInt()
        val adapter = PagesAdapter(entries, thumbs, thumbPx) { updatePageCount() }
        pagesAdapter = adapter
        val columns = maxOf(2, (resources.displayMetrics.widthPixels / resources.displayMetrics.density / 120).toInt())
        pagesList.layoutManager = GridLayoutManager(this, columns)
        pagesList.adapter = adapter
        adapter.attachDrag(pagesList)

        val notes = mutableListOf<String>()
        if (result.office.isNotEmpty()) notes.add(getString(R.string.office_skipped, result.office.joinToString { it.name }))
        if (result.skipped.isNotEmpty()) notes.add(getString(R.string.skipped, result.skipped.joinToString()))
        setMode(Mode.EDIT, notes.joinToString("\n"))
        updatePageCount()
    }

    private fun showMessage(text: String) {
        sheet.findViewById<TextView>(R.id.message).text = text
        setMode(Mode.MESSAGE, "")
    }

    private fun updatePageCount() {
        pageCount.text = resources.getQuantityString(R.plurals.pages, entries.size, entries.size)
        val many = entries.size > 1
        sheet.findViewById<View>(R.id.sort_name).visibility = if (many) View.VISIBLE else View.GONE
        sheet.findViewById<View>(R.id.reverse).visibility = if (many) View.VISIBLE else View.GONE
    }

    private fun updateOptionsButton() {
        optionsButton.text = options.summary()
        optionsButton.contentDescription = getString(R.string.page_options) + ": " + options.summary()
    }

    // ---- Options ----

    private fun showOptions() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_options, null, false)
        val size = view.findViewById<MaterialButtonToggleGroup>(R.id.size_group)
        val fit = view.findViewById<MaterialButtonToggleGroup>(R.id.fit_group)
        val perPage = view.findViewById<MaterialButtonToggleGroup>(R.id.per_page_group)
        val margins = view.findViewById<MaterialButtonToggleGroup>(R.id.margin_group)
        val smaller = view.findViewById<MaterialSwitch>(R.id.smaller)
        val password = view.findViewById<TextInputEditText>(R.id.password)

        size.check(if (options.pageSize == PageSize.A4) R.id.size_a4 else R.id.size_letter)
        fit.check(if (options.fit == FitMode.FILL) R.id.fit_fill else R.id.fit_fit)
        perPage.check(
            when (options.perPage) {
                2 -> R.id.per_2
                4 -> R.id.per_4
                else -> R.id.per_1
            }
        )
        margins.check(
            when (options.margins) {
                Margins.NONE -> R.id.margin_none
                Margins.SMALL -> R.id.margin_small
                Margins.NORMAL -> R.id.margin_normal
            }
        )
        smaller.isChecked = options.smaller
        password.setText(options.password)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.page_options)
            .setView(view)
            .setPositiveButton(R.string.apply) { _, _ ->
                options = Options(
                    pageSize = if (size.checkedButtonId == R.id.size_a4) PageSize.A4 else PageSize.LETTER,
                    fit = if (fit.checkedButtonId == R.id.fit_fill) FitMode.FILL else FitMode.FIT,
                    margins = when (margins.checkedButtonId) {
                        R.id.margin_none -> Margins.NONE
                        R.id.margin_small -> Margins.SMALL
                        else -> Margins.NORMAL
                    },
                    perPage = when (perPage.checkedButtonId) {
                        R.id.per_2 -> 2
                        R.id.per_4 -> 4
                        else -> 1
                    },
                    smaller = smaller.isChecked,
                    password = password.text?.toString() ?: "",
                )
                prefs.options = options
                updateOptionsButton()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---- Creating ----

    private fun onCreatePressed() {
        val adapter = pagesAdapter ?: return
        if (entries.size > 1 && !adapter.reordered && prefs.askToSort) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.sort_prompt_title)
                .setMessage(resources.getQuantityString(R.plurals.sort_prompt_body, entries.size, entries.size))
                .setPositiveButton(R.string.sort_pages) { _, _ ->
                    say(getString(R.string.drag_hint))
                    pagesList.smoothScrollToPosition(0)
                }
                .setNegativeButton(R.string.keep_order) { _, _ -> build() }
                .setNeutralButton(R.string.dont_ask) { _, _ ->
                    prefs.askToSort = false
                    build()
                }
                .show()
        } else {
            build()
        }
    }

    private fun build() {
        val snapshot = entries.toList()
        val opts = options
        val single = imported?.singlePdf
        cancelled.set(false)
        progress.isIndeterminate = false
        progress.max = snapshot.size
        progress.progress = 0
        progressText.text = getString(R.string.progress, 0, snapshot.size)
        setMode(Mode.WORKING, getString(R.string.creating))

        val out = File(cacheDir, "out-${System.currentTimeMillis()}.pdf")
        output?.let {
            thumbs.forget(it)
            it.delete()
        }
        Thread {
            val error: String? = try {
                if (single != null && isUntouched(snapshot, single)) {
                    // The PDF wasn't changed: keep the original exactly.
                    single.copyTo(out, overwrite = true)
                } else {
                    PdfMaker(applicationContext, opts).make(snapshot, out, cancelled) { done, total ->
                        main.post {
                            progress.setProgressCompat(done, true)
                            progressText.text = getString(R.string.progress, done, total)
                        }
                    }
                }
                null
            } catch (e: CancelledException) {
                ""
            } catch (e: UnsupportedFileException) {
                e.message
            } catch (e: OutOfMemoryError) {
                getString(R.string.too_large)
            } catch (e: Throwable) {
                getString(R.string.went_wrong, e.javaClass.simpleName)
            }
            val pages = if (error == null) countPages(out) else 0
            main.post {
                if (isFinishing || isDestroyed) return@post
                when {
                    error == null -> showPreview(out, pages)
                    error.isEmpty() -> {
                        out.delete()
                        setMode(Mode.EDIT, getString(R.string.cancelled))
                    }
                    else -> {
                        out.delete()
                        setMode(Mode.EDIT, getString(R.string.create_failed, error))
                    }
                }
            }
        }.start()
    }

    private fun isUntouched(list: List<PageEntry>, file: File): Boolean {
        val pages = list.filterIsInstance<PageEntry.PdfPage>()
        if (pages.size != list.size || pages.isEmpty()) return false
        return pages.all { it.file == file && it.rotation == 0 } &&
            pages.size == pages[0].pageCount &&
            pages.withIndex().all { (i, p) -> p.pageIndex == i }
    }

    private fun countPages(file: File): Int = try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            val r = PdfRenderer(pfd)
            val n = r.pageCount
            r.close()
            n
        }
    } catch (e: Exception) {
        0
    }

    private fun showPreview(file: File, pages: Int) {
        output = file
        val size = Formatter.formatShortFileSize(this, file.length())
        val sizePx = (resources.displayMetrics.heightPixels * 0.5f).toInt()
        previewList.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        previewList.adapter = PreviewAdapter(file, pages, thumbs, sizePx)
        previewList.onFlingListener = null
        PagerSnapHelper().attachToRecyclerView(previewList)
        val lock = if (options.password.isNotEmpty()) " · " + getString(R.string.password_on_save) else ""
        setMode(Mode.PREVIEW, resources.getQuantityString(R.plurals.preview_info, pages, pages, size) + lock)
    }

    private fun backToEdit() {
        setMode(Mode.EDIT, "")
    }

    // ---- Saving ----

    private fun currentName(): String {
        val typed = fileName.text?.toString()?.let { Importer.cleanName(it) }
        return (if (typed.isNullOrBlank()) imported?.suggestedName ?: "Pressed" else typed) + ".pdf"
    }

    private fun save(quick: Boolean) {
        val name = currentName()
        if (!quick) {
            saveAs.launch(name)
            return
        }
        val tree = prefs.quickFolder?.let(Uri::parse) ?: return save(quick = false)
        try {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val doc = DocumentsContract.createDocument(contentResolver, parent, "application/pdf", name)
                ?: throw IllegalStateException("no document")
            writeTo(doc, keepAccess = false)
        } catch (e: Exception) {
            // The folder may have been deleted or access removed.
            prefs.quickFolder = null
            prefs.quickFolderName = null
            Toast.makeText(this, R.string.quick_folder_lost, Toast.LENGTH_LONG).show()
            saveAs.launch(name)
        }
    }

    private fun writeTo(target: Uri, keepAccess: Boolean) {
        val file = output ?: return
        val password = options.password
        primary.isEnabled = false
        secondary.isEnabled = false
        say(getString(R.string.saving))
        Thread {
            var locked: File? = null
            val ok = try {
                val source = if (password.isNotEmpty()) {
                    File(cacheDir, "locked-${System.nanoTime()}.pdf").also {
                        locked = it
                        PdfMaker.protect(file, it, password)
                    }
                } else {
                    file
                }
                val out = contentResolver.openOutputStream(target, "w") ?: throw IllegalStateException("no stream")
                out.use { dst -> FileInputStream(source).use { src -> src.copyTo(dst) } }
                true
            } catch (e: Throwable) {
                false
            } finally {
                locked?.delete()
            }
            main.post {
                if (isFinishing || isDestroyed) return@post
                primary.isEnabled = true
                secondary.isEnabled = true
                if (!ok) {
                    say(getString(R.string.save_failed))
                    return@post
                }
                if (keepAccess) {
                    try {
                        contentResolver.takePersistableUriPermission(
                            target,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                        )
                    } catch (e: Exception) {
                        // Not every location allows it; the PDF is still saved.
                    }
                }
                savedUri = target
                savedName = Importer.displayName(this, target) ?: currentName()
                prefs.addRecent(RecentPdf(target.toString(), savedName, System.currentTimeMillis()))
                sheet.findViewById<TextView>(R.id.done_text).text = getString(R.string.saved_as, savedName)
                setMode(Mode.DONE, "")
            }
        }.start()
    }

    private fun openPdf(uri: Uri) {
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

    private fun sharePdf(uri: Uri) {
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

    private fun openInDocumentApp(file: OfficeFile) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(file.uri, file.type ?: "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.open_in_doc_app)))
            dialog.dismiss()
        } catch (e: Exception) {
            Toast.makeText(this, R.string.no_doc_app, Toast.LENGTH_LONG).show()
        }
    }

    // ---- Web pages ----

    private var webUrl: String = ""
    private var webDone = false

    /** Loads the page in the sheet, then turns it into PDF pages for the editor. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun loadWebPage(url: String) {
        webUrl = url
        setMode(Mode.WEB, getString(R.string.loading_page_url, url))
        primary.visibility = View.GONE
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                if (webDone) return
                // Pages often finish loading more than once; wait for it to settle.
                main.removeCallbacks(renderWeb)
                main.postDelayed(renderWeb, 1500)
            }
        }
        webView.loadUrl(url)
        // Some pages never report that they finished; don't wait forever.
        main.postDelayed(renderWeb, 25_000)
    }

    private val renderWeb = Runnable { renderWebPage() }

    private fun renderWebPage() {
        if (webDone || isFinishing || isDestroyed) return
        webDone = true
        main.removeCallbacks(renderWeb)
        say(getString(R.string.making_web_pdf))

        val title = webView.title?.takeIf { it.isNotBlank() && !it.startsWith("http") }
        val name = title ?: Uri.parse(webUrl).host ?: "Web page"
        val out = File(cacheDir, "src-web-${System.nanoTime()}.pdf")
        val adapter = webView.createPrintDocumentAdapter(name)
        try {
            android.print.PdfPrinter.write(adapter, printAttributes(), out) { ok ->
                if (isFinishing || isDestroyed) return@write
                val pages = if (ok) countPages(out) else 0
                if (pages > 0) {
                    val file = out
                    val list = (0 until pages).map { PageEntry.PdfPage(System.nanoTime() + it, name, file, it, pages) }
                    val result = Imported(list, null, emptyList(), emptyList(), Importer.fileStem(title ?: imported?.suggestedName), file)
                    imported = result
                    fileName.setText(result.suggestedName)
                    showEditor(result)
                } else {
                    out.delete()
                    fallBackToPrintScreen()
                }
            }
        } catch (e: Throwable) {
            // This phone doesn't allow making the PDF directly.
            out.delete()
            fallBackToPrintScreen()
        }
    }

    private fun printAttributes(): PrintAttributes = PrintAttributes.Builder()
        .setMediaSize(
            if (options.pageSize == PageSize.A4) PrintAttributes.MediaSize.ISO_A4
            else PrintAttributes.MediaSize.NA_LETTER
        )
        .setResolution(PrintAttributes.Resolution("pdf", "PDF", 300, 300))
        .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
        .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
        .build()

    /** Older route: Android's print screen, where the person picks "Save as PDF". */
    private fun fallBackToPrintScreen() {
        if (printStarted || isFinishing || isDestroyed) return
        printStarted = true
        val jobName = currentName().removeSuffix(".pdf")
        val printManager = getSystemService(PRINT_SERVICE) as PrintManager
        printManager.print(jobName, webView.createPrintDocumentAdapter(jobName), printAttributes())
        say(getString(R.string.web_hint))
        setPrimary(R.string.done) { dialog.dismiss() }
        primary.visibility = View.VISIBLE
    }
}
