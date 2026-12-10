package com.bluebear360.pressed

import android.content.Context
import android.net.Uri
import java.util.Locale

/** Page sizes in PDF points (1/72 inch). */
enum class PageSize(val widthPt: Int, val heightPt: Int) {
    LETTER(612, 792),
    A4(595, 842),
}

/** One thing to put into the PDF. */
sealed class Item {
    data class Image(val uri: Uri, val name: String) : Item()
    data class Pdf(val uri: Uri, val name: String) : Item()
    data class TextFile(val uri: Uri, val name: String) : Item()
    data class PlainText(val text: String) : Item()
}

/** A file Pressed can't handle, with a message meant for the person. */
class UnsupportedFileException(message: String) : Exception(message)

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("pressed", Context.MODE_PRIVATE)

    var pageSize: PageSize
        get() = when (sp.getString(KEY_PAGE_SIZE, null)) {
            PageSize.A4.name -> PageSize.A4
            PageSize.LETTER.name -> PageSize.LETTER
            else -> defaultForLocale()
        }
        set(value) {
            sp.edit().putString(KEY_PAGE_SIZE, value.name).apply()
        }

    private fun defaultForLocale(): PageSize {
        val country = Locale.getDefault().country.uppercase(Locale.ROOT)
        return if (country in LETTER_COUNTRIES) PageSize.LETTER else PageSize.A4
    }

    companion object {
        private const val KEY_PAGE_SIZE = "page_size"
        private val LETTER_COUNTRIES = setOf("US", "CA", "MX", "PH", "CL", "CO", "VE", "GT", "CR", "PR")
    }
}
