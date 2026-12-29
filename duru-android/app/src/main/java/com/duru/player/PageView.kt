package com.duru.player

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.WebView

/** A WebView that can keep playing while the app is in the background or the screen is off. */
@SuppressLint("ViewConstructor")
class PageView(context: Context) : WebView(context) {
    /** While true, the page is not told that its window was hidden, which would stop playback. */
    var keepPlaying = false

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(if (keepPlaying) View.VISIBLE else visibility)
    }
}
