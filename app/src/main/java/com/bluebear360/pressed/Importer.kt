package com.bluebear360.pressed

import android.content.Context
import android.content.Intent
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** An office document that was shared; Pressed hands these to a document app. */
data class OfficeFile(val uri: Uri, val name: String, val type: String?)

/** Everything that was shared, sorted into pages Pressed can work with. */
class Imported(
    val entries: List<PageEntry>,
    val webUrl: String?,
    val office: List<OfficeFile>,
    val skipped: List<String>,
    val suggestedName: String,
    /** Set when exactly one PDF was shared, so it can be saved unchanged. */
    val singlePdf: File?,
)

/** Reads a share intent. Copies shared PDFs into the cache. Runs off the main thread. */
class Importer(private val context: Context) {

    private var nextId = 1L

    fun read(intent: Intent): Imported {
        val uris = collectUris(intent)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()

        if (uris.isEmpty()) {
            if (text.isNullOrEmpty()) {
                return Imported(emptyList(), null, emptyList(), emptyList(), fileStem(null), null)
            }
            val urls = URL_REGEX.findAll(text).map { it.value.trimEnd('.', ',', ')', '"', '\'') }.toList()
            if (urls.size == 1 && text.replace(urls[0], "").trim().length < 120) {
                val url = urls[0]
                val title = subject?.takeIf { it.isNotBlank() } ?: Uri.parse(url).host
                return Imported(emptyList(), url, emptyList(), emptyList(), fileStem(title), null)
            }
            val entry = PageEntry.Text(nextId++, subject?.takeIf { it.isNotBlank() } ?: "Shared text", text)
            return Imported(listOf(entry), null, emptyList(), emptyList(), fileStem(subject), null)
        }

        val entries = ArrayList<PageEntry>()
        val office = ArrayList<OfficeFile>()
        val skipped = ArrayList<String>()
        val pdfFiles = ArrayList<File>()
        var firstName: String? = null
        val hint = if (uris.size == 1) intent.type else null

        uris.forEachIndexed { index, uri ->
            val name = displayName(context, uri) ?: "File ${index + 1}"
            if (firstName == null) firstName = name
            val type = try {
                context.contentResolver.getType(uri)
            } catch (e: Exception) {
                null
            } ?: hint
            val t = (type ?: "").lowercase(Locale.ROOT)
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

            try {
                when {
                    t == "application/pdf" || ext == "pdf" -> {
                        val file = File(context.cacheDir, "src-${System.nanoTime()}.pdf")
                        copy(uri, file)
                        val count = pageCount(file)
                            ?: throw UnsupportedFileException("$name (password-protected or damaged)")
                        pdfFiles.add(file)
                        for (i in 0 until count) entries.add(PageEntry.PdfPage(nextId++, name, file, i, count))
                    }
                    t.startsWith("image/") || ext in IMAGE_EXT -> entries.add(PageEntry.Photo(nextId++, name, uri))
                    t.startsWith("text/") || ext in TEXT_EXT -> entries.add(PageEntry.Text(nextId++, name, readText(uri)))
                    ext in OFFICE_EXT || OFFICE_TYPES.any { t.contains(it) } -> office.add(OfficeFile(uri, name, type))
                    else -> skipped.add("$name (file type not supported)")
                }
            } catch (e: UnsupportedFileException) {
                skipped.add(e.message ?: name)
            } catch (e: Exception) {
                skipped.add("$name (couldn't be read)")
            }
        }

        val base = if (uris.size == 1) firstName?.substringBeforeLast('.') else subject
        val singlePdf = if (uris.size == 1 && pdfFiles.size == 1) pdfFiles[0] else null
        return Imported(entries, null, office, skipped, fileStem(base), singlePdf)
    }

    private fun collectUris(intent: Intent): List<Uri> {
        val list = ArrayList<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> streamExtra(intent)?.let { list.add(it) }
            Intent.ACTION_SEND_MULTIPLE -> list.addAll(streamListExtra(intent))
        }
        if (list.isEmpty()) {
            val clip = intent.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { list.add(it) }
            }
        }
        return list.distinct()
    }

    private fun streamExtra(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        }

    private fun streamListExtra(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
        }

    private fun copy(uri: Uri, out: File) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw UnsupportedFileException("couldn't be read")
        input.use { src -> FileOutputStream(out).use { dst -> src.copyTo(dst) } }
    }

    private fun pageCount(file: File): Int? = try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            val renderer = PdfRenderer(pfd)
            val count = renderer.pageCount
            renderer.close()
            count.takeIf { it > 0 }
        }
    } catch (e: Exception) {
        null
    }

    private fun readText(uri: Uri): String {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw UnsupportedFileException("couldn't be read")
        return InputStreamReader(stream, Charsets.UTF_8).use { reader ->
            val buf = CharArray(MAX_TEXT_CHARS)
            var total = 0
            while (total < buf.size) {
                val n = reader.read(buf, total, buf.size - total)
                if (n < 0) break
                total += n
            }
            val text = String(buf, 0, total)
            if (total == buf.size && reader.read() >= 0) {
                "$text\n\n[Pressed: the rest of this file was cut off because it is very long.]"
            } else {
                text
            }
        }
    }

    companion object {
        private const val MAX_TEXT_CHARS = 1_000_000
        private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
        private val TEXT_EXT = setOf("txt", "text", "md", "csv", "log", "json", "xml", "html", "htm")
        private val OFFICE_EXT = setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf")
        private val OFFICE_TYPES = listOf("msword", "ms-excel", "ms-powerpoint", "officedocument", "opendocument", "rtf")
        private val URL_REGEX = Regex("""https?://\S+""")

        fun displayName(context: Context, uri: Uri): String? {
            val fromProvider = try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
            } catch (e: Exception) {
                null
            }
            return fromProvider ?: uri.lastPathSegment
        }

        /** A file name without ".pdf", safe for any folder. */
        fun fileStem(base: String?): String {
            val cleaned = base?.let(::cleanName)
            return if (cleaned.isNullOrBlank()) {
                "Pressed " + SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(Date())
            } else {
                cleaned
            }
        }

        fun cleanName(name: String): String =
            name.replace(Regex("""[\\/:*?"<>|\n\r\t]"""), "_").trim().removeSuffix(".pdf").take(80)
    }
}
