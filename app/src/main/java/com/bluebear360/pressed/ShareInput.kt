package com.bluebear360.pressed

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What was shared to Pressed, already sorted into things it can convert.
 * Either [webUrl] is set (a shared link) or [items] holds the content.
 */
class ShareInput(
    val items: List<Item>,
    val webUrl: String?,
    val summary: String,
    val suggestedName: String,
) {
    /** A lone PDF is saved as-is, so page size doesn't apply. */
    val usesPageSize: Boolean
        get() = webUrl != null || !(items.size == 1 && items[0] is Item.Pdf)

    companion object {
        private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
        private val TEXT_EXT = setOf("txt", "text", "md", "csv", "log", "json", "xml", "html", "htm")
        private val OFFICE_EXT = setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf", "pages", "numbers", "key")
        private val OFFICE_TYPES = listOf("msword", "ms-excel", "ms-powerpoint", "officedocument", "opendocument", "rtf")
        private val URL_REGEX = Regex("""https?://\S+""")

        /** Returns null when nothing usable was shared. Throws [UnsupportedFileException]. */
        fun from(context: Context, intent: Intent): ShareInput? {
            val uris = collectUris(intent)
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()

            if (uris.isEmpty()) {
                if (text.isNullOrEmpty()) return null
                val urls = URL_REGEX.findAll(text).map { it.value.trimEnd('.', ',', ')', '"', '\'') }.toList()
                if (urls.size == 1 && text.replace(urls[0], "").trim().length < 120) {
                    val url = urls[0]
                    val title = subject?.takeIf { it.isNotBlank() } ?: Uri.parse(url).host
                    return ShareInput(emptyList(), url, "Web page:\n$url", fileName(title))
                }
                return ShareInput(
                    listOf(Item.PlainText(text)),
                    null,
                    "Ready to make a PDF from the shared text (${text.length} characters).",
                    fileName(subject),
                )
            }

            val hint = if (uris.size == 1) intent.type else null
            val items = uris.map { classify(context, it, hint) }

            if (items.size == 1 && items[0] is Item.Pdf) {
                val name = (items[0] as Item.Pdf).name
                return ShareInput(
                    items,
                    null,
                    "\"$name\" is already a PDF. Pressed will save a copy wherever you choose.",
                    fileName(name.substringBeforeLast('.')),
                )
            }

            val parts = listOfNotNull(
                plural(items.count { it is Item.Image }, "photo", "photos"),
                plural(items.count { it is Item.Pdf }, "PDF", "PDFs"),
                plural(items.count { it is Item.TextFile }, "text file", "text files"),
            )
            val baseName = when {
                items.size == 1 -> itemName(items[0])?.substringBeforeLast('.')
                else -> subject
            }
            val summary = "Ready to make a PDF from " + parts.joinToString(", ") +
                if (items.size > 1) ", one after another." else "."
            return ShareInput(items, null, summary, fileName(baseName))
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
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i).uri?.let { list.add(it) }
                    }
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

        private fun classify(context: Context, uri: Uri, hint: String?): Item {
            val name = displayName(context, uri) ?: "file"
            val resolved = try {
                context.contentResolver.getType(uri)
            } catch (e: Exception) {
                null
            }
            val type = (resolved ?: hint ?: "").lowercase(Locale.ROOT)
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

            return when {
                type == "application/pdf" || ext == "pdf" -> Item.Pdf(uri, name)
                type.startsWith("image/") || ext in IMAGE_EXT -> Item.Image(uri, name)
                type.startsWith("text/") || ext in TEXT_EXT -> Item.TextFile(uri, name)
                ext in OFFICE_EXT || OFFICE_TYPES.any { type.contains(it) } -> throw UnsupportedFileException(
                    "\"$name\" is an office document, and Pressed can't convert those yet. " +
                        "Open it in a document app such as Google Docs or Word, use its Print option, " +
                        "then choose \"Save as PDF\" at the top of the print screen."
                )
                else -> throw UnsupportedFileException(
                    "\"$name\" isn't a file type Pressed can convert yet. " +
                        "It works with photos, text files, PDFs and web links."
                )
            }
        }

        fun displayName(context: Context, uri: Uri): String? {
            val fromProvider = try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
            } catch (e: Exception) {
                null
            }
            return fromProvider ?: uri.lastPathSegment
        }

        private fun itemName(item: Item): String? = when (item) {
            is Item.Image -> item.name
            is Item.Pdf -> item.name
            is Item.TextFile -> item.name
            is Item.PlainText -> null
        }

        private fun plural(count: Int, one: String, many: String): String? = when (count) {
            0 -> null
            1 -> "1 $one"
            else -> "$count $many"
        }

        fun fileName(base: String?): String {
            val cleaned = base
                ?.replace(Regex("""[\\/:*?"<>|\n\r\t]"""), "_")
                ?.trim()
                ?.take(80)
            val stem = if (cleaned.isNullOrBlank()) {
                "Pressed " + SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(Date())
            } else {
                cleaned
            }
            return "$stem.pdf"
        }
    }
}
