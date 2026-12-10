package com.bluebear360.pressed

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Builds the PDF from the page list. PDF pages are copied in as they are
 * (text stays sharp), photos are compressed as JPEG, text is typeset with
 * Android's PDF tools. Runs off the main thread.
 */
class PdfMaker(private val context: Context, private val options: Options) {

    private data class Box(val x: Float, val y: Float, val w: Float, val h: Float)

    fun make(
        entries: List<PageEntry>,
        out: File,
        cancelled: AtomicBoolean,
        onProgress: (done: Int, total: Int) -> Unit,
    ) {
        val doc = PDDocument(MemoryUsageSetting.setupTempFileOnly())
        val sources = LinkedHashMap<String, PDDocument>()
        val temps = ArrayList<File>()
        try {
            val total = entries.size
            var i = 0
            while (i < total) {
                if (cancelled.get()) throw CancelledException()
                when (val entry = entries[i]) {
                    is PageEntry.Photo -> {
                        val group = ArrayList<PageEntry.Photo>()
                        while (i < total && group.size < options.perPage) {
                            val next = entries[i] as? PageEntry.Photo ?: break
                            group.add(next)
                            i++
                        }
                        addPhotoPage(doc, group)
                    }
                    is PageEntry.PdfPage -> {
                        val src = sources.getOrPut(entry.file.path) {
                            PDDocument.load(entry.file, MemoryUsageSetting.setupTempFileOnly())
                        }
                        val srcPage = src.getPage(entry.pageIndex)
                        val imported = doc.importPage(srcPage)
                        imported.rotation = normalize(srcPage.rotation + entry.rotation)
                        i++
                    }
                    is PageEntry.Text -> {
                        val tmp = File(context.cacheDir, "text-${System.nanoTime()}.pdf")
                        temps.add(tmp)
                        writeTextPdf(entry.text, tmp)
                        val src = PDDocument.load(tmp)
                        sources[tmp.path] = src
                        for (page in src.pages) doc.importPage(page)
                        i++
                    }
                }
                onProgress(i, total)
            }
            if (cancelled.get()) throw CancelledException()
            doc.save(out)
        } finally {
            doc.close()
            sources.values.forEach { runCatching { it.close() } }
            temps.forEach { it.delete() }
        }
    }

    // ---- Photos ----

    private fun addPhotoPage(doc: PDDocument, photos: List<PageEntry.Photo>) {
        val base = if (options.smaller) 1400 else 2400
        val maxSide = when (options.perPage) {
            4 -> base / 2
            2 -> base * 2 / 3
            else -> base
        }
        val quality = if (options.smaller) 0.6f else 0.85f
        val bitmaps = photos.map { photo ->
            loadPhoto(photo, maxSide) ?: throw UnsupportedFileException("Couldn't read the image \"${photo.name}\".")
        }

        // One photo per page: landscape photos get a landscape page.
        val landscape = options.perPage == 1 && bitmaps[0].width > bitmaps[0].height
        val pageW = (if (landscape) options.pageSize.heightPt else options.pageSize.widthPt).toFloat()
        val pageH = (if (landscape) options.pageSize.widthPt else options.pageSize.heightPt).toFloat()
        val page = PDPage(PDRectangle(pageW, pageH))
        doc.addPage(page)

        val cells = cells(options.perPage, pageW, pageH)
        PDPageContentStream(doc, page).use { content ->
            bitmaps.forEachIndexed { index, bitmap ->
                val (placed, box) = place(bitmap, cells[index])
                val flat = flatten(placed)
                val image = JPEGFactory.createFromImage(doc, flat, quality)
                content.drawImage(image, box.x, box.y, box.w, box.h)
                if (flat !== placed) flat.recycle()
                if (placed !== bitmap) placed.recycle()
            }
        }
        bitmaps.forEach { it.recycle() }
    }

    /** Where each photo goes, in reading order. PDF coordinates start bottom-left. */
    private fun cells(perPage: Int, w: Float, h: Float): List<Box> {
        val m = options.margins.points
        val gap = if (m == 0f) 0f else 12f
        val innerW = w - 2 * m
        val innerH = h - 2 * m
        return when (perPage) {
            2 -> {
                val ch = (innerH - gap) / 2
                listOf(Box(m, m + ch + gap, innerW, ch), Box(m, m, innerW, ch))
            }
            4 -> {
                val cw = (innerW - gap) / 2
                val ch = (innerH - gap) / 2
                listOf(
                    Box(m, m + ch + gap, cw, ch),
                    Box(m + cw + gap, m + ch + gap, cw, ch),
                    Box(m, m, cw, ch),
                    Box(m + cw + gap, m, cw, ch),
                )
            }
            else -> listOf(Box(m, m, innerW, innerH))
        }
    }

    /** Fits the photo in the cell, or crops it to fill the cell. */
    private fun place(bitmap: Bitmap, cell: Box): Pair<Bitmap, Box> {
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (options.fit == FitMode.FIT) {
            val s = min(cell.w / bw, cell.h / bh)
            val w = bw * s
            val h = bh * s
            return bitmap to Box(cell.x + (cell.w - w) / 2, cell.y + (cell.h - h) / 2, w, h)
        }
        val cellAspect = cell.w / cell.h
        val cropped = if (bw / bh > cellAspect) {
            val newW = max(1, (bh * cellAspect).toInt())
            Bitmap.createBitmap(bitmap, ((bw - newW) / 2).toInt(), 0, newW, bitmap.height)
        } else {
            val newH = max(1, (bw / cellAspect).toInt())
            Bitmap.createBitmap(bitmap, 0, ((bh - newH) / 2).toInt(), bitmap.width, newH)
        }
        return cropped to cell
    }

    /** JPEG has no transparency, so transparent areas become white. */
    private fun flatten(bitmap: Bitmap): Bitmap {
        if (!bitmap.hasAlpha()) return bitmap
        val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
        return out
    }

    private fun loadPhoto(photo: PageEntry.Photo, maxSide: Int): Bitmap? {
        val decoded = decodeSampled(context, photo.uri, maxSide) ?: return null
        val degrees = normalize(exifRotation(photo.uri) + photo.rotation)
        if (degrees == 0) return decoded
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (rotated !== decoded) decoded.recycle()
        return rotated
    }

    private fun exifRotation(uri: Uri): Int = try {
        context.contentResolver.openInputStream(uri)?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } ?: 0
    } catch (e: Exception) {
        0
    }

    // ---- Text ----

    private fun writeTextPdf(text: String, out: File) {
        val pageW = options.pageSize.widthPt
        val pageH = options.pageSize.heightPt
        val margin = max(options.margins.points, 24f)
        val width = (pageW - 2 * margin).toInt()
        val availH = pageH - 2 * margin

        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 11f
        }
        val body = text.ifEmpty { " " }
        val layout = StaticLayout.Builder.obtain(body, 0, body.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.2f)
            .build()

        val pdf = PdfDocument()
        try {
            var line = 0
            var pageNumber = 1
            while (line < layout.lineCount) {
                val startY = layout.getLineTop(line)
                var end = line
                while (end < layout.lineCount && layout.getLineBottom(end) - startY <= availH) end++
                if (end == line) end = line + 1
                val endY = layout.getLineBottom(end - 1)

                val page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNumber++).create())
                val canvas = page.canvas
                canvas.save()
                canvas.translate(margin, margin - startY)
                canvas.clipRect(0f, startY.toFloat(), width.toFloat(), endY.toFloat())
                layout.draw(canvas)
                canvas.restore()
                pdf.finishPage(page)
                line = end
            }
            FileOutputStream(out).use { pdf.writeTo(it) }
        } finally {
            pdf.close()
        }
    }

    companion object {
        fun normalize(degrees: Int): Int = ((degrees % 360) + 360) % 360

        /** Adds a password. Anyone opening the PDF will need it. */
        fun protect(src: File, out: File, password: String) {
            PDDocument.load(src, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val policy = StandardProtectionPolicy(password, password, AccessPermission())
                policy.encryptionKeyLength = 128
                doc.protect(policy)
                doc.save(out)
            }
        }

        fun decodeSampled(context: Context, uri: Uri, maxSide: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
    }
}
