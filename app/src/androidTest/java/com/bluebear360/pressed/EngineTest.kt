package com.bluebear360.pressed

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Tests the parts that read shared files and build PDFs, without the screens. */
@RunWith(AndroidJUnit4::class)
class EngineTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private var nextId = 1L

    private val base = Options(PageSize.LETTER, FitMode.FIT, Margins.NORMAL, 1, false)

    @Before
    fun clean() {
        Fixtures.dir(ctx).deleteRecursively()
        ctx.getSharedPreferences("pressed", 0).edit().clear().commit()
    }

    private fun photo(uri: Uri, rotation: Int = 0) =
        PageEntry.Photo(nextId++, uri.lastPathSegment!!, uri).also { it.rotation = rotation }

    private fun pdfPages(uri: Uri): List<PageEntry.PdfPage> {
        val file = Fixtures.fileOf(uri)
        val n = Fixtures.pageCount(file)
        return (0 until n).map { PageEntry.PdfPage(nextId++, file.name, file, it, n) }
    }

    private fun make(entries: List<PageEntry>, options: Options = base): File {
        val out = File(ctx.cacheDir, "test-out-${System.nanoTime()}.pdf")
        var lastDone = 0
        PdfMaker(ctx, options).make(entries, out, AtomicBoolean(false)) { done, total ->
            assertTrue("progress goes forward", done >= lastDone && done <= total)
            lastDone = done
        }
        assertEquals("progress reaches the end", entries.size, lastDone)
        assertTrue(out.length() > 0)
        return out
    }

    // ---- Reading what was shared ----

    @Test
    fun importerSortsFilesIntoPages() {
        val uris = arrayListOf(
            Fixtures.photo(ctx, "a.jpg", 800, 600, Color.RED),
            Fixtures.pdf(ctx, "doc.pdf", 3),
            Fixtures.text(ctx, "notes.txt", "Hello"),
            Fixtures.bytes(ctx, "report.docx"),
            Fixtures.bytes(ctx, "archive.zip"),
        )
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        val result = Importer(ctx).read(intent)

        assertEquals(5, result.entries.size) // 1 photo + 3 PDF pages + 1 text
        assertTrue(result.entries[0] is PageEntry.Photo)
        assertEquals(listOf(0, 1, 2), result.entries.filterIsInstance<PageEntry.PdfPage>().map { it.pageIndex })
        assertTrue(result.entries[4] is PageEntry.Text)
        assertEquals(listOf("report.docx"), result.office.map { it.name })
        assertEquals(1, result.skipped.size)
        assertNull("several files: no single-PDF shortcut", result.singlePdf)
        assertNull(result.webUrl)
    }

    @Test
    fun importerSinglePdfKeepsName() {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Fixtures.pdf(ctx, "Lease 2026.pdf", 2))
        val result = Importer(ctx).read(intent)
        assertEquals(2, result.entries.size)
        assertNotNull(result.singlePdf)
        assertEquals("Lease 2026", result.suggestedName)
    }

    @Test
    fun importerSpotsWebLinks() {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "Have a look https://example.com/page?x=1")
        val result = Importer(ctx).read(intent)
        assertEquals("https://example.com/page?x=1", result.webUrl)
        assertTrue(result.entries.isEmpty())
    }

    @Test
    fun importerKeepsPlainText() {
        val intent = Intent(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_TEXT, "Shopping list\nMilk\nEggs")
            .putExtra(Intent.EXTRA_SUBJECT, "Groceries")
        val result = Importer(ctx).read(intent)
        assertEquals(1, result.entries.size)
        assertTrue(result.entries[0] is PageEntry.Text)
        assertEquals("Groceries", result.suggestedName)
    }

    @Test
    fun importerSkipsBrokenPdf() {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Fixtures.bytes(ctx, "broken.pdf"))
        val result = Importer(ctx).read(intent)
        assertTrue(result.entries.isEmpty())
        assertEquals(1, result.skipped.size)
    }

    // ---- Building PDFs ----

    @Test
    fun onePhotoPerPageAndLandscapePages() {
        val portrait = photo(Fixtures.photo(ctx, "p.jpg", 600, 900, Color.BLUE))
        val landscape = photo(Fixtures.photo(ctx, "l.jpg", 900, 600, Color.GREEN))
        val out = make(listOf(portrait, landscape))
        assertEquals(2, Fixtures.pageCount(out))
        assertEquals(612 to 792, Fixtures.pageSize(out, 0))
        assertEquals(792 to 612, Fixtures.pageSize(out, 1))
    }

    @Test
    fun twoAndFourPhotosPerPage() {
        val photos = (1..5).map { photo(Fixtures.photo(ctx, "p$it.jpg", 600, 800, Color.rgb(40 * it, 80, 120))) }
        assertEquals(3, Fixtures.pageCount(make(photos, base.copy(perPage = 2))))
        assertEquals(2, Fixtures.pageCount(make(photos, base.copy(perPage = 4))))
    }

    @Test
    fun everyLayoutOptionWorks() {
        val photos = listOf(
            photo(Fixtures.photo(ctx, "wide.jpg", 1200, 500, Color.MAGENTA)),
            photo(Fixtures.photo(ctx, "tall.png", 500, 1200, Color.CYAN, transparentCorner = true)),
        )
        for (size in PageSize.values()) for (fit in FitMode.values()) for (m in Margins.values()) for (per in listOf(1, 2, 4)) {
            val out = make(photos, Options(size, fit, m, per, smaller = false))
            val expected = if (per == 1) 2 else 1
            assertEquals("$size $fit $m $per", expected, Fixtures.pageCount(out))
            out.delete()
        }
        assertEquals(595 to 842, Fixtures.pageSize(make(photos.take(1).map { photo(it.uri) } , base.copy(pageSize = PageSize.A4, perPage = 2)), 0))
    }

    @Test
    fun rotationIsApplied() {
        val p = photo(Fixtures.photo(ctx, "r.jpg", 600, 900, Color.BLUE), rotation = 90)
        val out = make(listOf(p))
        // A tall photo turned sideways gets a landscape page.
        assertEquals(792 to 612, Fixtures.pageSize(out, 0))

        val pages = pdfPages(Fixtures.pdf(ctx, "src.pdf", 2))
        pages[1].rotation = 270
        val out2 = make(pages)
        PDDocument.load(out2).use { doc ->
            assertEquals(0, doc.getPage(0).rotation)
            assertEquals(270, doc.getPage(1).rotation)
        }
    }

    @Test
    fun mixedOrderIsKept() {
        val pages = pdfPages(Fixtures.pdf(ctx, "mix.pdf", 3))
        val entries = listOf(
            pages[2],
            photo(Fixtures.photo(ctx, "x.jpg", 600, 800, Color.BLACK)),
            pages[0],
            PageEntry.Text(nextId++, "t", "Short note"),
        )
        val out = make(entries)
        assertEquals(4, Fixtures.pageCount(out))
        PDDocument.load(out).use { doc ->
            val stripper = com.tom_roush.pdfbox.text.PDFTextStripper()
            stripper.startPage = 1
            stripper.endPage = 1
            assertTrue(stripper.getText(doc).contains("page 3"))
            stripper.startPage = 3
            stripper.endPage = 3
            assertTrue(stripper.getText(doc).contains("page 1"))
        }
    }

    @Test
    fun longTextSpansPages() {
        val out = make(listOf(PageEntry.Text(nextId++, "long", Fixtures.longText(120))))
        assertTrue(Fixtures.pageCount(out) >= 3)
    }

    @Test
    fun smallerFileIsSmaller() {
        val p = photo(Fixtures.noisyPhoto(ctx, "noise.jpg", 2000, 1500))
        val normal = make(listOf(p))
        val smaller = make(listOf(p), base.copy(smaller = true))
        assertTrue("smaller ${smaller.length()} < normal ${normal.length()}", smaller.length() < normal.length() * 0.7)
    }

    @Test
    fun passwordProtects() {
        val out = make(listOf(photo(Fixtures.photo(ctx, "s.jpg", 600, 800, Color.RED))))
        val locked = File(ctx.cacheDir, "test-locked.pdf")
        PdfMaker.protect(out, locked, "secret")
        try {
            PDDocument.load(locked).close()
            fail("opened without the password")
        } catch (e: InvalidPasswordException) {
            // expected
        }
        PDDocument.load(locked, "secret").use { doc ->
            assertTrue(doc.isEncrypted)
            assertEquals(1, doc.numberOfPages)
        }
    }

    @Test
    fun cancelStops() {
        val entries = (1..3).map { photo(Fixtures.photo(ctx, "c$it.jpg", 400, 400, Color.GRAY)) }
        try {
            PdfMaker(ctx, base).make(entries, File(ctx.cacheDir, "test-cancel.pdf"), AtomicBoolean(true)) { _, _ -> }
            fail("should have stopped")
        } catch (e: CancelledException) {
            // expected
        }
    }

    @Test
    fun badPhotoGivesFriendlyError() {
        val bad = photo(Fixtures.bytes(ctx, "not-really.jpg"))
        try {
            make(listOf(bad))
            fail("should have failed")
        } catch (e: UnsupportedFileException) {
            assertTrue(e.message!!.contains("not-really.jpg"))
        }
    }

    // ---- Small helpers ----

    @Test
    fun namesSortNaturally() {
        val names = listOf("IMG_10.jpg", "IMG_2.jpg", "img_1.jpg", "Scan 003.pdf", "Scan 01.pdf")
        assertEquals(
            listOf("IMG_2.jpg", "IMG_10.jpg", "img_1.jpg", "Scan 01.pdf", "Scan 003.pdf").sortedWith { a, b -> naturalCompare(a, b) },
            names.sortedWith { a, b -> naturalCompare(a, b) },
        )
        assertTrue(naturalCompare("IMG_2", "IMG_10") < 0)
        assertTrue(naturalCompare("img_1", "IMG_2") < 0)
        assertTrue(naturalCompare("Scan 01", "Scan 003") < 0)
    }

    @Test
    fun settingsAreRemembered() {
        val prefs = Prefs(ctx)
        prefs.options = Options(PageSize.A4, FitMode.FILL, Margins.SMALL, 4, smaller = true, password = "x")
        val back = Prefs(ctx).options
        assertEquals(PageSize.A4, back.pageSize)
        assertEquals(FitMode.FILL, back.fit)
        assertEquals(Margins.SMALL, back.margins)
        assertEquals(4, back.perPage)
        assertTrue(back.smaller)
        assertEquals("passwords are never saved", "", back.password)

        prefs.addRecent(RecentPdf("content://a", "A.pdf", 1))
        prefs.addRecent(RecentPdf("content://b", "B.pdf", 2))
        prefs.addRecent(RecentPdf("content://a", "A.pdf", 3))
        assertEquals(listOf("A.pdf", "B.pdf"), prefs.recents().map { it.name })
        prefs.removeRecent("content://a")
        assertEquals(listOf("B.pdf"), prefs.recents().map { it.name })
    }

    @Test
    fun fileNamesAreCleaned() {
        assertEquals("a_b_c", Importer.cleanName("a/b:c.pdf"))
        assertTrue(Importer.fileStem(null).startsWith("Pressed "))
        assertTrue(Importer.fileStem("  ").startsWith("Pressed "))
    }
}
