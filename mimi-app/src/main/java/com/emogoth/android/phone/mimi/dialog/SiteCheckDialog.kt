package com.emogoth.android.phone.mimi.dialog

import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.emogoth.android.phone.mimi.R
import com.emogoth.android.phone.mimi.activity.SiteWindowActivity
import com.emogoth.android.phone.mimi.site.BoardName
import com.emogoth.android.phone.mimi.site.SiteChecks
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Asks before opening the page where the user passes a site's browser check. */
class SiteCheckDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val site = requireArguments().getString(SITE)!!
        val page = requireArguments().getString(PAGE)!!
        return MaterialAlertDialogBuilder(requireContext())
                .setTitle(site)
                .setMessage(getString(R.string.site_check_question, site))
                .setPositiveButton(R.string.site_check_open) { _, _ ->
                    startActivity(SiteWindowActivity.intent(requireContext(), site, page, true))
                }
                .setNegativeButton(R.string.not_now, null)
                .create()
    }

    companion object {
        const val TAG = "site_check"
        const val SITE = "site"
        const val PAGE = "page"
    }
}

/**
 * What a board list, board or thread does about a browser check: ask the user, and load again once
 * the check has been passed, wherever that happened.
 */
class SiteCheckPrompt(private val screen: Fragment, private val boardName: () -> String?, private val reload: Runnable) {
    /** The last load ended in a check. Loading again is up to [onShown] then. */
    var blocked = false
        private set
    private var asked = false

    /** For every failed load. Only a browser check does anything here. */
    fun onError(error: Throwable?) {
        blocked = SiteChecks.find(error) != null
        asked = false
        if (blocked) ask()
    }

    fun onLoaded() {
        blocked = false
    }

    /** Called when the screen comes back, or its tab is chosen again with [asksAgain]. */
    fun onShown(asksAgain: Boolean) {
        if (!blocked) return
        if (!SiteChecks.isWaiting(boardName())) {
            blocked = false
            reload.run()
        } else if (asksAgain || !asked) {
            ask()
        }
    }

    /** Opens the check without asking first. False when the site isn't waiting for one. */
    fun open(): Boolean {
        val opened = SiteWindowActivity.openCheck(screen.context ?: return false, boardName())
        if (opened) {
            blocked = true
            asked = true
        }
        return opened
    }

    /** Afterwards, because the screens may be in the middle of changing when this is called. */
    private fun ask() {
        screen.view?.post(::showQuestion)
    }

    @Suppress("DEPRECATION")
    private fun showQuestion() {
        // Tabs load ahead of time, and only the one on screen may ask.
        if (!blocked || !screen.isResumed || !screen.userVisibleHint) return
        val manager = screen.requireActivity().supportFragmentManager
        if (manager.isStateSaved) return
        val page = SiteChecks.pageFor(boardName()) ?: return
        val site = BoardName.siteId(boardName()) ?: return
        asked = true
        // Next to each other, a board and a thread can both find out. One question is enough.
        if (manager.findFragmentByTag(SiteCheckDialog.TAG) != null) return
        SiteCheckDialog().also { it.arguments = Bundle().apply {
            putString(SiteCheckDialog.SITE, site)
            putString(SiteCheckDialog.PAGE, page)
        } }
                .showNow(manager, SiteCheckDialog.TAG)
    }
}
