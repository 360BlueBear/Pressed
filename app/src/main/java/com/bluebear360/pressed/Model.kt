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

    /** Whether to offer sorting before making a PDF from several files. */
    var askToSort: Boolean
        get() = sp.getBoolean(KEY_ASK_TO_SORT, true)
        set(value) {
            sp.edit().putBoolean(KEY_ASK_TO_SORT, value).apply()
        }

    private fun defaultForLocale(): PageSize {
        val country = Locale.getDefault().country.uppercase(Locale.ROOT)
        return if (country in LETTER_COUNTRIES) PageSize.LETTER else PageSize.A4
    }

    companion object {
        private const val KEY_PAGE_SIZE = "page_size"
        private const val KEY_ASK_TO_SORT = "ask_to_sort"
        private val LETTER_COUNTRIES = setOf("US", "CA", "MX", "PH", "CL", "CO", "VE", "GT", "CR", "PR")
    }
}

/** The file name shown for an item, or null for shared text. */
fun Item.displayName(): String? = when (this) {
    is Item.Image -> name
    is Item.Pdf -> name
    is Item.TextFile -> name
    is Item.PlainText -> null
}

/** Compares names the way people expect: "IMG_2" comes before "IMG_10". */
fun naturalCompare(a: String, b: String): Int {
    val chunk = Regex("""\d+|\D+""")
    val pa = chunk.findAll(a.lowercase(Locale.ROOT)).map { it.value }.toList()
    val pb = chunk.findAll(b.lowercase(Locale.ROOT)).map { it.value }.toList()
    for (i in 0 until minOf(pa.size, pb.size)) {
        val x = pa[i]
        val y = pb[i]
        val c = if (x[0].isDigit() && y[0].isDigit()) {
            val nx = x.trimStart('0')
            val ny = y.trimStart('0')
            if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny)
        } else {
            x.compareTo(y)
        }
        if (c != 0) return c
    }
    return pa.size - pb.size
}
