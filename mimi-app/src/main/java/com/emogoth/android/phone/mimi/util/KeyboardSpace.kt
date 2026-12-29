package com.emogoth.android.phone.mimi.util

import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.VisibleForTesting
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/**
 * Keeps a form at the bottom of the screen above the keyboard. Depending on the Android version,
 * the window makes room for the keyboard, only part of it, or none at all. So this goes by what the
 * keyboard really covers of [area], the space the form can use, and pads the form by that much.
 */
class KeyboardSpace(private val form: View, private val area: View, private val onChange: Runnable) : ViewTreeObserver.OnPreDrawListener {
    private val usual = form.paddingBottom
    private val place = IntArray(2)

    override fun onPreDraw(): Boolean {
        val padding = usual + covered()
        if (form.paddingBottom == padding) return true
        form.updatePadding(bottom = padding)
        form.post(onChange)
        // This frame would still show the old place.
        return false
    }

    private fun covered(): Int {
        val keyboard = heightOf(area)
        if (keyboard <= 0) return 0
        area.getLocationInWindow(place)
        var end = place[1] + area.height - area.paddingBottom
        // On newer Android versions the sheet around the form makes room as well.
        var around = form.parent as? View
        while (around != null && around !== area) {
            end -= around.paddingBottom
            around = around.parent as? View
        }
        return (end - (area.rootView.height - keyboard)).coerceIn(0, keyboard)
    }

    companion object {
        /** How much of the window the keyboard covers from below. */
        @VisibleForTesting
        internal var heightOf: (View) -> Int = { view ->
            val insets = ViewCompat.getRootWindowInsets(view)
            if (insets?.isVisible(WindowInsetsCompat.Type.ime()) == true) insets.getInsets(WindowInsetsCompat.Type.ime()).bottom else 0
        }
    }
}
