package com.bluebear360.pressed

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Page sizes in PDF points (1/72 inch). */
enum class PageSize(val widthPt: Int, val heightPt: Int, val label: String) {
    LETTER(612, 792, "Letter"),
    A4(595, 842, "A4"),
}

enum class FitMode(val label: String) {
    FIT("Whole photo"),
    FILL("Fill page"),
}

enum class Margins(val points: Float, val label: String) {
    NONE(0f, "No margins"),
    SMALL(18f, "Small margins"),
    NORMAL(36f, "Normal margins"),
}

/** How the PDF is laid out. The password applies to one PDF and is never saved. */
data class Options(
    val pageSize: PageSize,
    val fit: FitMode,
    val margins: Margins,
    val perPage: Int,
    val smaller: Boolean,
    val password: String = "",
) {
    fun summary(): String {
        val parts = mutableListOf(
            pageSize.label,
            fit.label,
            margins.label,
            if (perPage == 1) "1 photo per page" else "$perPage photos per page",
        )
        if (smaller) parts.add("Smaller file")
        if (password.isNotEmpty()) parts.add("Password")
        return parts.joinToString(" · ")
    }
}

/** One entry in the page list. Rotation is in degrees, clockwise. */
sealed class PageEntry(val id: Long, val name: String) {
    var rotation: Int = 0

    class Photo(id: Long, name: String, val uri: Uri) : PageEntry(id, name)

    class PdfPage(
        id: Long,
        name: String,
        val file: File,
        val pageIndex: Int,
        val pageCount: Int,
    ) : PageEntry(id, name)

    /** Text becomes one or more pages; it moves as one block. */
    class Text(id: Long, name: String, val text: String) : PageEntry(id, name)

    val canRotate: Boolean
        get() = this !is Text

    val label: String
        get() = when (this) {
            is PdfPage -> if (pageCount > 1) "$name · p${pageIndex + 1}" else name
            else -> name
        }
}

/** A file Pressed can't handle, with a message meant for the person. */
class UnsupportedFileException(message: String) : Exception(message)

class CancelledException : Exception("Cancelled")

data class RecentPdf(val uri: String, val name: String, val time: Long)

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("pressed", Context.MODE_PRIVATE)

    var pageSize: PageSize
        get() = enumOr(sp.getString("page_size", null), defaultPageSize())
        set(value) = sp.edit().putString("page_size", value.name).apply()

    var askToSort: Boolean
        get() = sp.getBoolean("ask_to_sort", true)
        set(value) = sp.edit().putBoolean("ask_to_sort", value).apply()

    /** Saved defaults for the PDF options. */
    var options: Options
        get() = Options(
            pageSize = pageSize,
            fit = enumOr(sp.getString("fit", null), FitMode.FIT),
            margins = enumOr(sp.getString("margins", null), Margins.NORMAL),
            perPage = sp.getInt("per_page", 1).takeIf { it in setOf(1, 2, 4) } ?: 1,
            smaller = sp.getBoolean("smaller", false),
        )
        set(value) {
            pageSize = value.pageSize
            sp.edit()
                .putString("fit", value.fit.name)
                .putString("margins", value.margins.name)
                .putInt("per_page", value.perPage)
                .putBoolean("smaller", value.smaller)
                .apply()
        }

    /** A folder chosen for one-tap saving (a document tree URI), or null. */
    var quickFolder: String?
        get() = sp.getString("quick_folder", null)
        set(value) = sp.edit().putString("quick_folder", value).apply()

    var quickFolderName: String?
        get() = sp.getString("quick_folder_name", null)
        set(value) = sp.edit().putString("quick_folder_name", value).apply()

    fun recents(): List<RecentPdf> = try {
        val array = JSONArray(sp.getString("recents", "[]"))
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            RecentPdf(o.getString("uri"), o.getString("name"), o.getLong("time"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun addRecent(pdf: RecentPdf) = saveRecents((listOf(pdf) + recents().filter { it.uri != pdf.uri }).take(15))

    fun removeRecent(uri: String) = saveRecents(recents().filter { it.uri != uri })

    private fun saveRecents(list: List<RecentPdf>) {
        val array = JSONArray()
        list.forEach { array.put(JSONObject().put("uri", it.uri).put("name", it.name).put("time", it.time)) }
        sp.edit().putString("recents", array.toString()).apply()
    }

    private fun defaultPageSize(): PageSize {
        val country = Locale.getDefault().country.uppercase(Locale.ROOT)
        return if (country in LETTER_COUNTRIES) PageSize.LETTER else PageSize.A4
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback

    companion object {
        private val LETTER_COUNTRIES = setOf("US", "CA", "MX", "PH", "CL", "CO", "VE", "GT", "CR", "PR")
    }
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
