package com.bluebear360.pressed

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioGroup

/** The home screen: how to use Pressed, the page size, and a file picker. */
class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).padForSystemBars()
        findViewById<RadioGroup>(R.id.page_size).bindPageSize(Prefs(this))
        findViewById<Button>(R.id.pick).setOnClickListener { pickFiles() }
    }

    override fun onResume() {
        super.onResume()
        // Settings may have been changed on the share screen.
        val prefs = Prefs(this)
        findViewById<RadioGroup>(R.id.page_size).bindPageSize(prefs)
        findViewById<CheckBox>(R.id.ask_sort).apply {
            setOnCheckedChangeListener(null)
            isChecked = prefs.askToSort
            setOnCheckedChangeListener { _, checked -> prefs.askToSort = checked }
        }
    }

    private fun pickFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "application/pdf", "text/*"))
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(intent, REQ_PICK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return

        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
        } else {
            data.data?.let { uris.add(it) }
        }
        if (uris.isEmpty()) return

        val send = Intent(this, ShareActivity::class.java)
        if (uris.size == 1) {
            send.action = Intent.ACTION_SEND
            send.putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            send.action = Intent.ACTION_SEND_MULTIPLE
            send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(send)
    }

    companion object {
        private const val REQ_PICK = 1
    }
}
