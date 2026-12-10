package com.bluebear360.pressed

import android.app.Application
import com.google.android.material.color.DynamicColors
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class PressedApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Android 12+ colors the app from the wallpaper.
        DynamicColors.applyToActivitiesIfAvailable(this)
        PDFBoxResourceLoader.init(applicationContext)
    }
}
