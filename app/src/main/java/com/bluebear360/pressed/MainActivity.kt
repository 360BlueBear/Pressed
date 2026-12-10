package com.bluebear360.pressed

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch

/** The home screen: pick photos or files, recent PDFs, and settings. */
class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs

    private val pickPhotos = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) openEditor(uris)
    }

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) openEditor(uris)
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        showSettings()
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) setQuickFolder(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        val root = findViewById<View>(R.id.root)
        val pad = root.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left + pad, bars.top + pad, bars.right + pad, bars.bottom + pad)
            insets
        }

        findViewById<MaterialButton>(R.id.pick_photos).setOnClickListener {
            pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        findViewById<MaterialButton>(R.id.pick_files).setOnClickListener {
            pickFiles.launch(arrayOf("image/*", "application/pdf", "text/*"))
        }
        findViewById<MaterialButton>(R.id.allow_notifications).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        findViewById<MaterialButton>(R.id.print_settings).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_PRINT_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(this, R.string.print_card_body, Toast.LENGTH_LONG).show()
            }
        }
        findViewById<MaterialButton>(R.id.quick_folder_choose).setOnClickListener { pickFolder.launch(null) }
        findViewById<MaterialButton>(R.id.quick_folder_clear).setOnClickListener {
            prefs.quickFolder?.let { old ->
                runCatching {
                    contentResolver.releasePersistableUriPermission(
                        Uri.parse(old),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
            }
            prefs.quickFolder = null
            prefs.quickFolderName = null
            showSettings()
        }
    }

    override fun onResume() {
        super.onResume()
        showSettings()
        showRecents()
    }

    private fun openEditor(uris: List<Uri>) {
        val send = Intent(this, ShareActivity::class.java)
        if (uris.size == 1) {
            send.action = Intent.ACTION_SEND
            send.putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            send.action = Intent.ACTION_SEND_MULTIPLE
            send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(send)
    }

    private fun showSettings() {
        val size = findViewById<MaterialButtonToggleGroup>(R.id.size_group)
        size.clearOnButtonCheckedListeners()
        size.check(if (prefs.pageSize == PageSize.A4) R.id.size_a4 else R.id.size_letter)
        size.addOnButtonCheckedListener { _, id, checked ->
            if (checked) prefs.pageSize = if (id == R.id.size_a4) PageSize.A4 else PageSize.LETTER
        }

        findViewById<MaterialSwitch>(R.id.ask_sort).apply {
            setOnCheckedChangeListener(null)
            isChecked = prefs.askToSort
            setOnCheckedChangeListener { _, checked -> prefs.askToSort = checked }
        }

        findViewById<View>(R.id.allow_notifications).visibility =
            if (Saver.canNotify(this)) View.GONE else View.VISIBLE

        val folderName = prefs.quickFolderName
        val hasFolder = prefs.quickFolder != null
        findViewById<TextView>(R.id.quick_folder_text).text =
            if (hasFolder) getString(R.string.quick_save_on, folderName ?: "folder") else getString(R.string.quick_save_off)
        findViewById<MaterialButton>(R.id.quick_folder_choose).text =
            getString(if (hasFolder) R.string.change_folder else R.string.choose_folder)
        findViewById<MaterialButton>(R.id.quick_folder_clear).visibility = if (hasFolder) View.VISIBLE else View.GONE
    }

    private fun setQuickFolder(tree: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (e: Exception) {
            Toast.makeText(this, R.string.folder_not_allowed, Toast.LENGTH_LONG).show()
            return
        }
        val docUri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        prefs.quickFolder = tree.toString()
        prefs.quickFolderName = Importer.displayName(this, docUri) ?: "folder"
        showSettings()
    }

    private fun showRecents() {
        val list = findViewById<LinearLayout>(R.id.recent_list)
        list.removeAllViews()
        val recents = prefs.recents()
        findViewById<View>(R.id.recent_empty).visibility = if (recents.isEmpty()) View.VISIBLE else View.GONE
        val inflater = LayoutInflater.from(this)
        recents.take(8).forEach { recent ->
            val row = inflater.inflate(R.layout.item_recent, list, false)
            row.findViewById<TextView>(R.id.name).text = recent.name
            row.findViewById<TextView>(R.id.`when`).text =
                DateUtils.getRelativeTimeSpanString(recent.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            row.contentDescription = getString(R.string.open_recent, recent.name)
            row.setOnClickListener { openRecent(recent) }
            row.findViewById<ImageButton>(R.id.share).apply {
                contentDescription = getString(R.string.share_recent, recent.name)
                setOnClickListener { shareRecent(recent) }
            }
            list.addView(row)
        }
    }

    private fun openRecent(recent: RecentPdf) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(recent.uri), "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            missing(recent)
        }
    }

    private fun shareRecent(recent: RecentPdf) {
        val intent = Intent(Intent.ACTION_SEND)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, Uri.parse(recent.uri))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.share_pdf)))
        } catch (e: Exception) {
            missing(recent)
        }
    }

    private fun missing(recent: RecentPdf) {
        Toast.makeText(this, R.string.recent_missing, Toast.LENGTH_LONG).show()
        prefs.removeRecent(recent.uri)
        showRecents()
    }
}
