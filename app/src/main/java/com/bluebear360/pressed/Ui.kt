package com.bluebear360.pressed

import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.widget.RadioGroup

/**
 * Android 15 draws apps edge to edge, under the status and navigation bars.
 * Add the bars' size to this view's padding so nothing hides behind them.
 */
fun View.padForSystemBars() {
    if (Build.VERSION.SDK_INT < 35) return
    val left = paddingLeft
    val top = paddingTop
    val right = paddingRight
    val bottom = paddingBottom
    setOnApplyWindowInsetsListener { v, insets ->
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        v.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom)
        insets
    }
    requestApplyInsets()
}

/** Wires the Letter / A4 radio buttons to the saved setting. */
fun RadioGroup.bindPageSize(prefs: Prefs) {
    check(if (prefs.pageSize == PageSize.A4) R.id.size_a4 else R.id.size_letter)
    setOnCheckedChangeListener { _, id ->
        prefs.pageSize = if (id == R.id.size_a4) PageSize.A4 else PageSize.LETTER
    }
}
