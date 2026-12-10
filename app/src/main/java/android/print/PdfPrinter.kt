package android.print

import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import java.io.File

/**
 * Runs a print adapter (such as a WebView's) straight into a PDF file,
 * without showing Android's print screen.
 *
 * This file sits in the android.print package because the layout and write
 * callbacks can only be created from inside it. Callers must be ready for
 * this to fail on some phones and fall back to the print screen.
 */
object PdfPrinter {

    /** Calls [onDone] on the main thread with true when the file was written. */
    fun write(adapter: PrintDocumentAdapter, attributes: PrintAttributes, out: File, onDone: (Boolean) -> Unit) {
        var finished = false
        fun finish(ok: Boolean) {
            if (finished) return
            finished = true
            runCatching { adapter.onFinish() }
            onDone(ok)
        }

        adapter.onStart()
        adapter.onLayout(null, attributes, CancellationSignal(), object : PrintDocumentAdapter.LayoutResultCallback() {
            override fun onLayoutFinished(info: PrintDocumentInfo?, changed: Boolean) {
                val pfd = try {
                    ParcelFileDescriptor.open(
                        out,
                        ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_READ_WRITE,
                    )
                } catch (e: Exception) {
                    finish(false)
                    return
                }
                adapter.onWrite(
                    arrayOf(PageRange.ALL_PAGES),
                    pfd,
                    CancellationSignal(),
                    object : PrintDocumentAdapter.WriteResultCallback() {
                        override fun onWriteFinished(pages: Array<PageRange>?) {
                            runCatching { pfd.close() }
                            finish(out.length() > 0)
                        }

                        override fun onWriteFailed(error: CharSequence?) {
                            runCatching { pfd.close() }
                            finish(false)
                        }

                        override fun onWriteCancelled() {
                            runCatching { pfd.close() }
                            finish(false)
                        }
                    },
                )
            }

            override fun onLayoutFailed(error: CharSequence?) = finish(false)

            override fun onLayoutCancelled() = finish(false)
        }, null)
    }
}
