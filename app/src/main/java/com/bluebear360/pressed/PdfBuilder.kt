package com.bluebear360.pressed

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import kotlin.math.max
import kotlin.math.min

/** Turns shared items into one PDF file. Runs off the main thread. */
class PdfBuilder(private val context: Context, private val pageSize: PageSize) {

    private val margin = 36f // half an inch
    private var nextPage = 1

    fun build(items: List<Item>, out: File) {
        // A single PDF on its own is copied unchanged, so nothing is lost.
        if (items.size == 1 && items[0] is Item.Pdf) {
            copyUri((items[0] as Item.Pdf).uri, out)
            return
        }

        val doc = PdfDocument()
        try {
            for (item in items) {
                when (item) {
                    is Item.Image -> addImage(doc, item)
                    is Item.Pdf -> addPdfPages(doc, item)
                    is Item.TextFile -> addText(doc, readText(item.uri, item.name))
                    is Item.PlainText -> addText(doc, item.text)
                }
            }
            FileOutputStream(out).use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    // ---- Photos ----

    private fun addImage(doc: PdfDocument, item: Item.Image) {
        val decoded = decodeSampled(item.uri, MAX_IMAGE_SIDE)
            ?: throw UnsupportedFileException("Couldn't read the image \"${item.name}\".")
        val bitmap = rotateForExif(item.uri, decoded)

        // Landscape photos get a landscape page.
        val landscape = bitmap.width > bitmap.height
        val pageW = if (landscape) pageSize.heightPt else pageSize.widthPt
        val pageH = if (landscape) pageSize.widthPt else pageSize.heightPt

        val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, nextPage++).create())
        val availW = pageW - 2 * margin
        val availH = pageH - 2 * margin
        val scale = min(availW / bitmap.width, availH / bitmap.height)
        val w = bitmap.width * scale
        val h = bitmap.height * scale
        val left = (pageW - w) / 2f
        val top = (pageH - h) / 2f
        page.canvas.drawBitmap(bitmap, null, RectF(left, top, left + w, top + h), Paint(Paint.FILTER_BITMAP_FLAG))
        doc.finishPage(page)
        bitmap.recycle()
    }

    private fun decodeSampled(uri: Uri, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2

        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun rotateForExif(uri: Uri, bitmap: Bitmap): Bitmap {
        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    // ---- PDFs (when combined with other things) ----

    private fun addPdfPages(doc: PdfDocument, item: Item.Pdf) {
        val tmp = File(context.cacheDir, "pressed-input-${System.nanoTime()}.pdf")
        try {
            copyUri(item.uri, tmp)
            val pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try {
                PdfRenderer(pfd)
            } catch (e: Exception) {
                pfd.close()
                throw UnsupportedFileException(
                    "Couldn't open \"${item.name}\". It may be password-protected or damaged."
                )
            }
            try {
                for (i in 0 until renderer.pageCount) {
                    val src = renderer.openPage(i)
                    val wPt = src.width
                    val hPt = src.height
                    val scale = min(2f, MAX_RENDER_SIDE.toFloat() / max(wPt, hPt))
                    val bmp = Bitmap.createBitmap(
                        max(1, (wPt * scale).toInt()),
                        max(1, (hPt * scale).toInt()),
                        Bitmap.Config.ARGB_8888,
                    )
                    bmp.eraseColor(Color.WHITE)
                    src.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    src.close()

                    val page = doc.startPage(PdfDocument.PageInfo.Builder(wPt, hPt, nextPage++).create())
                    page.canvas.drawBitmap(bmp, null, Rect(0, 0, wPt, hPt), Paint(Paint.FILTER_BITMAP_FLAG))
                    doc.finishPage(page)
                    bmp.recycle()
                }
            } finally {
                renderer.close()
                pfd.close()
            }
        } finally {
            tmp.delete()
        }
    }

    // ---- Text ----

    private fun readText(uri: Uri, name: String): String {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw UnsupportedFileException("Couldn't read \"$name\".")
        return InputStreamReader(stream, Charsets.UTF_8).use { reader ->
            val buf = CharArray(MAX_TEXT_CHARS)
            var total = 0
            while (total < buf.size) {
                val n = reader.read(buf, total, buf.size - total)
                if (n < 0) break
                total += n
            }
            val text = String(buf, 0, total)
            if (total == buf.size && reader.read() >= 0) "$text\n\n[Pressed: the rest of this file was cut off because it is very long.]" else text
        }
    }

    private fun addText(doc: PdfDocument, text: String) {
        val pageW = pageSize.widthPt
        val pageH = pageSize.heightPt
        val width = (pageW - 2 * margin).toInt()
        val availH = pageH - 2 * margin

        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 11f
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.2f)
            .build()

        var line = 0
        while (line < layout.lineCount) {
            val startY = layout.getLineTop(line)
            var end = line
            while (end < layout.lineCount && layout.getLineBottom(end) - startY <= availH) end++
            if (end == line) end = line + 1
            val endY = layout.getLineBottom(end - 1)

            val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, nextPage++).create())
            val canvas = page.canvas
            canvas.save()
            canvas.translate(margin, margin - startY)
            canvas.clipRect(0f, startY.toFloat(), width.toFloat(), endY.toFloat())
            layout.draw(canvas)
            canvas.restore()
            doc.finishPage(page)

            line = end
        }
    }

    // ---- Helpers ----

    private fun copyUri(uri: Uri, out: File) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw UnsupportedFileException("Couldn't read the shared file.")
        input.use { src -> FileOutputStream(out).use { dst -> src.copyTo(dst) } }
    }

    companion object {
        private const val MAX_IMAGE_SIDE = 2400
        private const val MAX_RENDER_SIDE = 2400
        private const val MAX_TEXT_CHARS = 1_000_000
    }
}
