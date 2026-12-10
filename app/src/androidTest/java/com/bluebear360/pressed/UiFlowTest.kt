package com.bluebear360.pressed

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.StrictMode
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/**
 * Drives the real screens the way a person would, and takes screenshots
 * along the way (copied to /data/local/tmp/pressed-shots for review).
 */
@RunWith(AndroidJUnit4::class)
class UiFlowTest {

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(inst)
    private val ctx = inst.targetContext
    private val pkg = ctx.packageName

    @Before
    fun setUp() {
        // The tests share file:// links with the app itself, which Android
        // normally blocks between apps.
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
        ctx.getSharedPreferences("pressed", 0).edit().clear().commit()
        Fixtures.dir(ctx).deleteRecursively()
        device.pressHome()
    }

    // ---- Helpers ----

    private fun res(id: String): BySelector = By.res(pkg, id)

    private fun find(sel: BySelector, timeout: Long = 20_000): UiObject2 =
        device.wait(Until.findObject(sel), timeout) ?: run {
            shot("missing")
            throw AssertionError("Not found on screen: $sel")
        }

    /** Scrolls a list or page until something comes into view. */
    private fun scrollTo(containerId: String, sel: BySelector, dir: Direction = Direction.DOWN): UiObject2 {
        device.findObject(sel)?.let { return it }
        val container = find(res(containerId))
        repeat(8) {
            container.scroll(dir, 0.6f)
            device.findObject(sel)?.let { return it }
        }
        return find(sel, 2_000)
    }

    private fun waitGone(sel: BySelector, timeout: Long = 20_000) {
        device.wait(Until.gone(sel), timeout)
    }

    /** Waits until a view shows the given text; on failure saves a screenshot and says what it showed. */
    private fun waitText(id: String, text: String, timeout: Long = 20_000) {
        if (device.wait(Until.hasObject(By.res(pkg, id).text(text)), timeout)) return
        shot("missing-$id")
        val shown = device.findObject(res(id))?.text
        throw AssertionError("Expected \"$text\" in $id, but it showed: $shown")
    }

    private fun textOf(id: String) = find(res(id)).text ?: ""

    private fun shot(name: String) {
        device.waitForIdle(2_000)
        Thread.sleep(400)
        val dir = File(ctx.getExternalFilesDir(null), "shots").apply { mkdirs() }
        val file = File(dir, "${System.currentTimeMillis()}-$name.png")
        device.takeScreenshot(file, 0.45f, 80)
        // Copy out as the shell user, so the screenshots survive uninstall.
        device.executeShellCommand("mkdir -p /data/local/tmp/pressed-shots")
        device.executeShellCommand("cp ${file.absolutePath} /data/local/tmp/pressed-shots/")
        Log.i("PressedTest", "screenshot $name")
    }

    private fun share(vararg uris: Uri) {
        launchShare(*uris)
        // If something closed the sheet as it opened, open it once more.
        if (!device.wait(Until.hasObject(res("close")), 10_000)) launchShare(*uris)
    }

    private fun launchShare(vararg uris: Uri) {
        val intent = Intent(ctx, ShareActivity::class.java).apply {
            if (uris.size == 1) {
                action = Intent.ACTION_SEND
                putExtra(Intent.EXTRA_STREAM, uris[0])
            } else {
                action = Intent.ACTION_SEND_MULTIPLE
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris.toList()))
            }
            type = "*/*"
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        ctx.startActivity(intent)
    }

    private fun shareText(text: String) {
        ctx.startActivity(
            Intent(ctx, ShareActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
    }

    private fun openHome() {
        ctx.startActivity(
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        find(res("pick_photos"))
    }

    private fun closeSheet() {
        device.findObject(res("close"))?.click()
        waitGone(res("close"), 5_000)
    }

    // ---- Tests ----

    @Test
    fun fullFlow_editOptionsCreatePreviewSave() {
        openHome()
        shot("01-home-empty")

        val photos = (1..4).map { Fixtures.photo(ctx, "Photo $it.jpg", if (it == 2) 1200 else 800, if (it == 2) 800 else 1100, Color.rgb(50 * it, 90, 160)) }
        share(*(photos + Fixtures.pdf(ctx, "Contract.pdf", 2)).toTypedArray())

        // Editor
        waitText("page_count", "6 pages")
        shot("02-editor")

        // Rotate the first page and remove the last.
        find(By.desc("Rotate page 1")).click()
        scrollTo("pages", By.desc("Remove page 6")).click()
        waitText("page_count", "5 pages", 5_000)

        // Reverse the order.
        find(res("reverse")).click()
        shot("03-editor-edited")

        // Rename.
        find(res("file_name")).text = "Test Pressed PDF"

        // Options: A4, 2 photos per page.
        find(res("options")).click()
        find(res("size_a4")).click()
        find(res("per_2")).click()
        shot("04-options")
        find(By.text(Pattern.compile("(?i)apply"))).click()
        assertTrue(find(res("options")).text.contains("A4"))
        assertTrue(find(res("options")).text.contains("2 photos per page"))

        // Create. The order was changed, so there is no sort question.
        find(res("primary")).click()
        find(res("preview_section"), 60_000)
        val status = textOf("status")
        // Contract page 1 alone, then 4 photos at 2 per page = 3 pages.
        assertTrue("status was: $status", status.startsWith("3 pages"))
        shot("05-preview")

        // Swipe through the preview.
        find(res("preview")).swipe(Direction.LEFT, 0.8f)
        shot("06-preview-swiped")

        // Save as… through Android's file picker.
        assertEquals("Save PDF", textOf("primary"))
        find(res("primary")).click()
        Thread.sleep(3_000)
        shot("07-save-picker")
        val saveButton = device.wait(Until.findObject(By.text(Pattern.compile("(?i)^save$"))), 15_000)
        assertNotNull("Android's save screen has a Save button", saveButton)
        saveButton!!.click()

        find(res("done_section"), 30_000)
        assertTrue(textOf("done_text").contains("Test Pressed PDF"))
        shot("08-saved")

        val recents = Prefs(ctx).recents()
        assertEquals(1, recents.size)
        assertTrue(recents[0].name.contains("Test Pressed PDF"))

        // The saved PDF has a real file behind it.
        ctx.contentResolver.openInputStream(Uri.parse(recents[0].uri))!!.use {
            val head = ByteArray(5)
            it.read(head)
            assertEquals("%PDF-", String(head))
        }

        find(res("primary")).click() // Done
        waitGone(res("done_section"), 5_000)

        openHome()
        scrollTo("root", By.text(Pattern.compile(".*Test Pressed PDF.*")))
        shot("09-home-with-recent")
    }

    @Test
    fun sortPromptAppearsForUntouchedPages() {
        share(
            Fixtures.photo(ctx, "B.jpg", 600, 800, Color.BLUE),
            Fixtures.photo(ctx, "A.jpg", 600, 800, Color.RED),
        )
        waitText("page_count", "2 pages")
        find(res("primary")).click()
        find(By.text("Check the page order?"))
        shot("10-sort-prompt")

        // "Sort pages" goes back to the grid.
        find(By.text(Pattern.compile("(?i)sort pages"))).click()
        find(res("pages"))
        find(res("sort_name")).click() // now reordered: no more question
        find(res("primary")).click()
        find(res("preview_section"), 60_000)
        assertTrue(textOf("status").startsWith("2 pages"))
        closeSheet()
    }

    @Test
    fun dontAskAgainTurnsPromptOff() {
        share(
            Fixtures.photo(ctx, "1.jpg", 600, 800, Color.BLUE),
            Fixtures.photo(ctx, "2.jpg", 600, 800, Color.RED),
        )
        find(res("pages"))
        find(res("primary")).click()
        find(By.text(Pattern.compile("(?i)don.t ask again"))).click()
        find(res("preview_section"), 60_000)
        assertTrue(!Prefs(ctx).askToSort)
        closeSheet()
    }

    @Test
    fun singlePdfIsSavedUnchanged() {
        val src = Fixtures.pdf(ctx, "Original.pdf", 3)
        share(src)
        waitText("page_count", "3 pages")
        find(res("primary")).click()
        find(By.text(Pattern.compile("(?i)looks right"))).click()
        find(res("preview_section"), 60_000)
        val out = ctx.cacheDir.listFiles()!!.filter { it.name.startsWith("out-") }.maxByOrNull { it.lastModified() }!!
        assertTrue("an untouched PDF is copied byte for byte", out.readBytes().contentEquals(Fixtures.fileOf(src).readBytes()))
        closeSheet()
    }

    @Test
    fun sharedTextBecomesPages() {
        shareText(Fixtures.longText(80))
        waitText("page_count", "1 page")
        find(res("primary")).click()
        find(res("preview_section"), 60_000)
        val pages = textOf("status").substringBefore(" ").toInt()
        assertTrue(pages >= 2)
        shot("11-text-preview")
        closeSheet()
    }

    @Test
    fun officeFileOffersDocumentApp() {
        share(Fixtures.bytes(ctx, "Budget.xlsx"))
        find(res("open_in_app"))
        assertTrue(textOf("message").contains("office document"))
        shot("12-office")
        find(res("primary")).click() // Done
    }

    @Test
    fun unsupportedFileExplains() {
        share(Fixtures.bytes(ctx, "music.mp3"))
        find(res("message"))
        assertTrue(textOf("message").startsWith("Nothing was shared"))
        shot("13-unsupported")
        find(res("primary")).click()
    }

    @Test
    fun passwordOptionShowsInPreview() {
        share(Fixtures.photo(ctx, "Secret.jpg", 600, 800, Color.DKGRAY))
        find(res("options")).click()
        scrollTo("options_scroll", res("password")).text = "1234"
        find(By.text(Pattern.compile("(?i)apply"))).click()
        assertTrue(find(res("options")).text.contains("Password"))
        find(res("primary")).click()
        find(res("preview_section"), 60_000)
        assertTrue(textOf("status").contains("password"))
        shot("14-password-preview")
        closeSheet()
    }

    @Test
    fun homeSettingsWork() {
        openHome()
        shot("15a-home-before")
        val a4 = scrollTo("root", res("size_a4"))
        a4.click()
        device.wait(Until.hasObject(res("size_a4").checked(true)), 3_000)
        shot("15b-home-after-a4")
        assertTrue("A4 button shows as selected", find(res("size_a4")).isChecked)
        assertEquals(PageSize.A4, Prefs(ctx).pageSize)
        scrollTo("root", res("ask_sort")).click()
        assertTrue("switch turns off", device.wait(Until.hasObject(res("ask_sort").checked(false)), 3_000))
        assertTrue("setting saved", !Prefs(ctx).askToSort)
        shot("15-home-settings")
    }

    @Test
    fun webPageBecomesPdfPages() {
        shareText("https://example.com")
        // The page loads in the sheet, then its pages appear in the editor.
        find(res("web"))
        shot("16a-web-loading")
        val count = device.wait(Until.findObject(By.res(pkg, "page_count").textContains("page")), 60_000)
        if (count == null) {
            shot("16x-web-failed")
            throw AssertionError("Web page didn't turn into pages. Status: ${device.findObject(res("status"))?.text}")
        }
        shot("16b-web-editor")
        find(res("primary")).click()
        find(res("preview_section"), 60_000)
        shot("16c-web-preview")
        closeSheet()
    }

    @Test
    fun printToPressedPrinter() {
        // Make sure the print service is switched on.
        device.executeShellCommand("settings put secure disabled_print_services \"\"")
        val source = Fixtures.fileOf(Fixtures.pdf(ctx, "Printed doc.pdf", 2))

        val scenario = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { activity ->
            val manager = activity.getSystemService(android.print.PrintManager::class.java)
            manager.print("Printed doc", object : android.print.PrintDocumentAdapter() {
                override fun onLayout(
                    old: android.print.PrintAttributes?,
                    new: android.print.PrintAttributes?,
                    cancel: android.os.CancellationSignal?,
                    callback: LayoutResultCallback,
                    extras: android.os.Bundle?,
                ) {
                    callback.onLayoutFinished(
                        android.print.PrintDocumentInfo.Builder("Printed doc.pdf")
                            .setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                            .setPageCount(2)
                            .build(),
                        true,
                    )
                }

                override fun onWrite(
                    pages: Array<out android.print.PageRange>?,
                    destination: android.os.ParcelFileDescriptor,
                    cancel: android.os.CancellationSignal?,
                    callback: WriteResultCallback,
                ) {
                    java.io.FileOutputStream(destination.fileDescriptor).use { out ->
                        source.inputStream().use { it.copyTo(out) }
                    }
                    callback.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
                }
            }, null)
        }

        // Android's print screen: pick the Pressed printer.
        val spooler = "com.android.printspooler"
        val spinner = device.wait(Until.findObject(By.res(spooler, "destination_spinner")), 20_000)
            ?: run { shot("17x-no-print-screen"); throw AssertionError("Print screen didn't open") }
        shot("17a-print-screen")
        spinner.click()
        var pressed = device.wait(Until.findObject(By.text("Pressed")), 8_000)
        if (pressed == null) {
            device.findObject(By.text(Pattern.compile("(?i)all printers.*")))?.click()
            pressed = device.wait(Until.findObject(By.text("Pressed")), 15_000)
        }
        shot("17b-printer-list")
        assertNotNull("Pressed is listed as a printer", pressed)
        pressed!!.click()
        Thread.sleep(2_000)
        shot("17c-pressed-selected")

        val printButton = device.wait(Until.findObject(By.res(spooler, "print_button")), 15_000)
        assertNotNull("print button", printButton)
        printButton!!.click()
        // A first-time notice about the print service may appear.
        device.wait(Until.findObject(By.text(Pattern.compile("(?i)^ok$"))), 3_000)?.click()

        // The printer saves the PDF and adds it to Recent PDFs.
        val deadline = System.currentTimeMillis() + 45_000
        while (Prefs(ctx).recents().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(500)
        shot("17d-after-print")
        val recents = Prefs(ctx).recents()
        assertEquals("one PDF saved", 1, recents.size)
        assertTrue(recents[0].name, recents[0].name.startsWith("Printed doc"))
        ctx.contentResolver.openInputStream(Uri.parse(recents[0].uri))!!.use {
            val head = ByteArray(5)
            it.read(head)
            assertEquals("%PDF-", String(head))
        }
        scenario.close()
        device.waitForIdle(3_000)
        Thread.sleep(1_000)
    }
}
