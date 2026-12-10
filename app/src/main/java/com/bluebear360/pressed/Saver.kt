package com.bluebear360.pressed

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream

data class SavedPdf(val uri: Uri, val name: String, val where: String)

/** Saves PDFs without asking where, for the Pressed printer. */
object Saver {

    private const val CHANNEL = "saved_pdfs"

    /**
     * Saves to the quick save folder if one is set, otherwise to
     * Downloads/Pressed (Android 10+) or Pressed's own folder (older phones).
     */
    fun autoSave(context: Context, src: File, name: String): SavedPdf {
        val prefs = Prefs(context)
        val tree = prefs.quickFolder
        if (tree != null) {
            try {
                val treeUri = Uri.parse(tree)
                val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
                val doc = DocumentsContract.createDocument(context.contentResolver, parent, "application/pdf", name)
                if (doc != null) {
                    copy(context, src, doc)
                    val shown = Importer.displayName(context, doc) ?: name
                    return SavedPdf(doc, shown, prefs.quickFolderName ?: "your folder")
                }
            } catch (e: Exception) {
                // The folder is gone or access was removed; use the default place.
            }
        }

        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Pressed")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Couldn't create the file in Downloads")
            try {
                copy(context, src, uri)
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            val shown = Importer.displayName(context, uri) ?: name
            return SavedPdf(uri, shown, "Downloads/Pressed")
        }

        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "PDFs").apply { mkdirs() }
        var file = File(dir, name)
        var n = 1
        while (file.exists()) file = File(dir, name.removeSuffix(".pdf") + " (${n++}).pdf")
        src.copyTo(file)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        return SavedPdf(uri, file.name, "Pressed's PDFs folder")
    }

    private fun copy(context: Context, src: File, target: Uri) {
        val out = context.contentResolver.openOutputStream(target, "w") ?: throw IllegalStateException("no stream")
        out.use { dst -> FileInputStream(src).use { it.copyTo(dst) } }
    }

    fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Adds the PDF to Recent and tells the person where it went. */
    @SuppressLint("MissingPermission")
    fun announce(context: Context, saved: SavedPdf) {
        Prefs(context).addRecent(RecentPdf(saved.uri.toString(), saved.name, System.currentTimeMillis()))

        if (!canNotify(context)) {
            Toast.makeText(context, context.getString(R.string.printed_toast, saved.name, saved.where), Toast.LENGTH_LONG).show()
            return
        }

        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.channel_saved), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }

        val id = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        val open = Intent(Intent.ACTION_VIEW)
            .setDataAndType(saved.uri, "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val edit = Intent(context, ShareActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, saved.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val share = Intent.createChooser(
            Intent(Intent.ACTION_SEND)
                .setType("application/pdf")
                .putExtra(Intent.EXTRA_STREAM, saved.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            null,
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.printed_title))
            .setContentText(context.getString(R.string.printed_text, saved.name, saved.where))
            .setContentIntent(PendingIntent.getActivity(context, id, open, flags))
            .addAction(0, context.getString(R.string.edit_pages), PendingIntent.getActivity(context, id + 1, edit, flags))
            .addAction(0, context.getString(R.string.share_pdf), PendingIntent.getActivity(context, id + 2, share, flags))
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(id, notification)
    }
}
