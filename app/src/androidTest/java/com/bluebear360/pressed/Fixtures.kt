package com.bluebear360.pressed

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream
import kotlin.random.Random

/** Makes sample photos, PDFs and text files for the tests. */
object Fixtures {

    fun dir(ctx: Context) = File(ctx.cacheDir, "fixtures").apply { mkdirs() }

    fun photo(ctx: Context, name: String, w: Int, h: Int, color: Int, transparentCorner: Boolean = false): Uri {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(color)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.WHITE
            textSize = minOf(w, h) / 5f
        }
        canvas.drawText(name.substringBefore('.'), w * 0.1f, h * 0.55f, paint)
        if (transparentCorner) {
            for (x in 0 until w / 3) for (y in 0 until h / 3) bmp.setPixel(x, y, Color.TRANSPARENT)
        }
        val file = File(dir(ctx), name)
        FileOutputStream(file).use {
            val format = if (name.endsWith(".png")) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            bmp.compress(format, 92, it)
        }
        bmp.recycle()
        return Uri.fromFile(file)
    }

    /** Random pixels: hard to compress, so file size differences show clearly. */
    fun noisyPhoto(ctx: Context, name: String, w: Int, h: Int): Uri {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val rnd = Random(42)
        val row = IntArray(w)
        for (y in 0 until h) {
            for (x in 0 until w) row[x] = Color.rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))
            bmp.setPixels(row, 0, w, 0, y, w, 1)
        }
        val file = File(dir(ctx), name)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bmp.recycle()
        return Uri.fromFile(file)
    }

    fun pdf(ctx: Context, name: String, pages: Int): Uri {
        val doc = PdfDocument()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 48f }
        for (i in 1..pages) {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(612, 792, i).create())
            page.canvas.drawText("$name page $i", 72f, 200f, paint)
            doc.finishPage(page)
        }
        val file = File(dir(ctx), name)
        FileOutputStream(file).use { doc.writeTo(it) }
        doc.close()
        return Uri.fromFile(file)
    }

    fun text(ctx: Context, name: String, content: String): Uri {
        val file = File(dir(ctx), name)
        file.writeText(content)
        return Uri.fromFile(file)
    }

    fun bytes(ctx: Context, name: String): Uri {
        val file = File(dir(ctx), name)
        file.writeBytes(ByteArray(2048) { it.toByte() })
        return Uri.fromFile(file)
    }

    fun longText(paragraphs: Int) = (1..paragraphs).joinToString("\n\n") {
        "Paragraph $it. The quick brown fox jumps over the lazy dog. " +
            "Pressed wraps long text onto as many pages as it needs, keeping the margins tidy."
    }

    fun pageCount(file: File): Int = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        val r = PdfRenderer(pfd)
        val n = r.pageCount
        r.close()
        n
    }

    /** Width and height of a page in points, as a PDF viewer would show it. */
    fun pageSize(file: File, index: Int): Pair<Int, Int> =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            val r = PdfRenderer(pfd)
            val p = r.openPage(index)
            val size = p.width to p.height
            p.close()
            r.close()
            size
        }

    fun fileOf(uri: Uri) = File(uri.path!!)
}
