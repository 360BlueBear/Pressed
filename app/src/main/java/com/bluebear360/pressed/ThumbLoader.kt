package com.bluebear360.pressed

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max

/** Loads small page pictures in the background, one at a time, with a memory cache. */
class ThumbLoader(private val context: Context) {

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    // Only touched on the executor thread.
    private val renderers = HashMap<String, Pair<ParcelFileDescriptor, PdfRenderer>>()

    fun loadPhoto(uri: Uri, view: ImageView, sizePx: Int) =
        load("photo:$uri:$sizePx", view) { photoThumb(uri, sizePx) }

    fun loadPdfPage(file: File, index: Int, view: ImageView, sizePx: Int) =
        load("pdf:${file.path}:$index:$sizePx", view) { pdfThumb(file, index, sizePx) }

    /** Call when a PDF file is about to be deleted or replaced. */
    fun forget(file: File) {
        executor.execute {
            renderers.remove(file.path)?.let { (pfd, renderer) ->
                renderer.close()
                pfd.close()
            }
        }
    }

    fun shutdown() {
        executor.execute {
            renderers.values.forEach { (pfd, renderer) ->
                runCatching { renderer.close() }
                runCatching { pfd.close() }
            }
            renderers.clear()
        }
        executor.shutdown()
        cache.evictAll()
    }

    private fun load(key: String, view: ImageView, make: () -> Bitmap?) {
        view.tag = key
        val hit = cache.get(key)
        if (hit != null) {
            view.setImageBitmap(hit)
            return
        }
        view.setImageDrawable(null)
        if (executor.isShutdown) return
        executor.execute {
            val bitmap = try {
                make()
            } catch (e: Throwable) {
                null
            }
            if (bitmap != null) cache.put(key, bitmap)
            main.post { if (view.tag == key) view.setImageBitmap(bitmap) }
        }
    }

    private fun photoThumb(uri: Uri, sizePx: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                return context.contentResolver.loadThumbnail(uri, Size(sizePx, sizePx), null)
            } catch (e: Exception) {
                // Fall back to decoding it here.
            }
        }
        return PdfMaker.decodeSampled(context, uri, sizePx)
    }

    private fun pdfThumb(file: File, index: Int, sizePx: Int): Bitmap? {
        val (_, renderer) = renderers.getOrPut(file.path) {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd to PdfRenderer(pfd)
        }
        if (index >= renderer.pageCount) return null
        val page = renderer.openPage(index)
        try {
            val scale = sizePx.toFloat() / max(page.width, page.height)
            val bitmap = Bitmap.createBitmap(
                max(1, (page.width * scale).toInt()),
                max(1, (page.height * scale).toInt()),
                Bitmap.Config.ARGB_8888,
            )
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bitmap
        } finally {
            page.close()
        }
    }
}
