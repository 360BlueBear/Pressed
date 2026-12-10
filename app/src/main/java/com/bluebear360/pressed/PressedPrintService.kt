package com.bluebear360.pressed

import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Makes "Pressed" show up as a printer in every app's Print menu.
 * Printing to it saves the PDF and posts a notification to open, edit or share it.
 */
class PressedPrintService : PrintService() {

    private val main = Handler(Looper.getMainLooper())

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession = Discovery()

    private inner class Discovery : PrinterDiscoverySession() {
        override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
            addPrinters(listOf(printer()))
        }

        override fun onStopPrinterDiscovery() {}

        override fun onValidatePrinters(printerIds: MutableList<PrinterId>) {
            addPrinters(listOf(printer()))
        }

        override fun onStartPrinterStateTracking(printerId: PrinterId) {
            addPrinters(listOf(printer()))
        }

        override fun onStopPrinterStateTracking(printerId: PrinterId) {}

        override fun onDestroy() {}
    }

    private fun printer(): PrinterInfo {
        val id = generatePrinterId("pressed")
        val letterFirst = Prefs(this).pageSize == PageSize.LETTER
        val capabilities = PrinterCapabilitiesInfo.Builder(id)
            .addMediaSize(PrintAttributes.MediaSize.NA_LETTER, letterFirst)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A4, !letterFirst)
            .addMediaSize(PrintAttributes.MediaSize.NA_LEGAL, false)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A5, false)
            .addResolution(PrintAttributes.Resolution("pdf", "PDF", 300, 300), true)
            .setColorModes(
                PrintAttributes.COLOR_MODE_COLOR or PrintAttributes.COLOR_MODE_MONOCHROME,
                PrintAttributes.COLOR_MODE_COLOR,
            )
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        return PrinterInfo.Builder(id, getString(R.string.printer_name), PrinterInfo.STATUS_IDLE)
            .setDescription(getString(R.string.printer_description))
            .setCapabilities(capabilities)
            .build()
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        printJob.cancel()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        if (!printJob.isQueued) return
        printJob.start()

        val data = printJob.document.data
        if (data == null) {
            printJob.fail(getString(R.string.print_failed))
            return
        }
        val title = printJob.document.info.name?.removeSuffix(".pdf")
        val name = Importer.fileStem(title) + ".pdf"

        Thread {
            val saved = try {
                val tmp = File(cacheDir, "print-${System.nanoTime()}.pdf")
                try {
                    FileInputStream(data.fileDescriptor).use { input ->
                        FileOutputStream(tmp).use { output -> input.copyTo(output) }
                    }
                    Saver.autoSave(applicationContext, tmp, name)
                } finally {
                    tmp.delete()
                    runCatching { data.close() }
                }
            } catch (e: Throwable) {
                null
            }
            main.post {
                if (saved != null) {
                    printJob.complete()
                    Saver.announce(applicationContext, saved)
                } else {
                    printJob.fail(getString(R.string.print_failed))
                }
            }
        }.start()
    }
}
