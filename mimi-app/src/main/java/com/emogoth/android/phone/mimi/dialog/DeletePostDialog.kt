package com.emogoth.android.phone.mimi.dialog

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import com.emogoth.android.phone.mimi.R
import com.emogoth.android.phone.mimi.activity.SiteWindowActivity
import com.emogoth.android.phone.mimi.site.AddedSite
import com.emogoth.android.phone.mimi.site.SiteChecks
import com.emogoth.android.phone.mimi.site.Sites
import com.emogoth.android.phone.mimi.site.engine.CaptchaAnswer
import com.emogoth.android.phone.mimi.site.engine.PostRefusedException
import com.emogoth.android.phone.mimi.util.PostPassword
import com.emogoth.android.phone.mimi.viewmodel.PostDeletionViewModel
import com.emogoth.android.phone.mimi.viewmodel.PostDeletionViewModel.State
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Asks whether one of the user's posts may be deleted, does it, and says how it went. */
class DeletePostDialog : DialogFragment() {
    private lateinit var deletion: PostDeletionViewModel
    private val boardName by lazy { requireArguments().getString(BOARD).orEmpty() }
    private val threadId by lazy { requireArguments().getLong(THREAD) }
    private val postId by lazy { requireArguments().getLong(POST) }
    // Where the site wants the user to go after a failure.
    private var page: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deletion = ViewModelProvider(this)[PostDeletionViewModel::class.java]
        deletion.open(boardName, threadId, postId, requireArguments().getLong(TIME))
        childFragmentManager.setFragmentResultListener(SiteCaptchaDialog.RESULT, this) { _, result ->
            childFragmentManager.clearFragmentResult(SiteCaptchaDialog.RESULT)
            if (result.getBoolean(SiteCaptchaDialog.RESULT_AGAIN)) {
                deletion.start()
            } else {
                deletion.answer(CaptchaAnswer(result.getString(SiteCaptchaDialog.RESULT_ID).orEmpty(),
                        result.getStringArrayList(SiteCaptchaDialog.RESULT_VALUES).orEmpty()))
            }
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
            MaterialAlertDialogBuilder(requireContext())
                    .setTitle(if (postId == threadId) R.string.delete_thread_title else R.string.delete_post_title)
                    .setMessage(question())
                    .setPositiveButton(R.string.delete_post_button, null)
                    .setNegativeButton(R.string.cancel, null)
                    .setNeutralButton(R.string.site_open_page, null)
                    .create()

    private fun question() = getString(if (postId == threadId) R.string.delete_thread_text else R.string.delete_post_text, postId)

    override fun onStart() {
        super.onStart()
        val dialog = dialog as? AlertDialog ?: return
        // Set here, because buttons set earlier would close the dialog.
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { deletion.start() }
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener { openPage() }
        deletion.state.removeObservers(this)
        deletion.state.observe(this) { show(dialog, it) }
    }

    private fun show(dialog: AlertDialog, state: State) {
        val working = state == State.Working
        // What was sent can't be taken back, and the user should see how it went.
        isCancelable = !working
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = !working
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).isEnabled = !working
        val failed = state as? State.Failed
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).visibility =
                if (failed != null) android.view.View.VISIBLE else android.view.View.GONE
        when (state) {
            State.Asking -> dialog.setMessage(question())
            State.Working -> dialog.setMessage(getString(R.string.delete_post_working))
            is State.Question -> ask(dialog, state)
            is State.Failed -> {
                page = (state.error as? PostRefusedException)?.page
                dialog.setMessage(getString(R.string.delete_post_failed, state.error.localizedMessage))
            }
            State.Done -> {
                Toast.makeText(requireContext(), if (postId == threadId) R.string.delete_thread_done else R.string.delete_post_done,
                        Toast.LENGTH_SHORT).show()
                parentFragmentManager.setFragmentResult(RESULT, Bundle().apply { putLong(POST, postId) })
                dismiss()
            }
        }
    }

    private fun ask(dialog: AlertDialog, question: State.Question) {
        if (childFragmentManager.isStateSaved || childFragmentManager.findFragmentByTag(CAPTCHA) != null) return
        val captcha = SiteCaptchaDialog.create(question.captcha, question.note)
        deletion.questionShown()
        if (captcha == null) {
            // Only the site's own page can show this one.
            dialog.setMessage(getString(R.string.delete_post_failed, getString(R.string.delete_post_own_page)))
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).visibility = android.view.View.VISIBLE
        } else {
            captcha.show(childFragmentManager, CAPTCHA)
        }
    }

    /** The user can still do it there by hand, for which the page wants the password. */
    private fun openPage() {
        if (SiteChecks.isWaiting(boardName) && SiteWindowActivity.openCheck(requireContext(), boardName)) return
        val site = Sites.of(boardName)
        val password = site.passwords(PostPassword.get(requireContext())).firstOrNull()
        if (page == null && password != null) copy(password)
        val address = page ?: site.postUrl(boardName, threadId, postId)
        if (site is AddedSite) startActivity(SiteWindowActivity.intent(requireContext(), site.id, address, false))
        else startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)))
    }

    private fun copy(password: String) {
        val clip = ClipData.newPlainText(getString(R.string.delete_post_password), password)
        // Newer versions of Android show what was copied, unless told not to.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) clip.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE, true) }
        (requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        Toast.makeText(requireContext(), R.string.delete_post_password_copied, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val TAG = "delete_post"
        const val RESULT = "post_deleted"
        const val POST = "post"
        private const val BOARD = "board"
        private const val THREAD = "thread"
        private const val TIME = "time"
        private const val CAPTCHA = "captcha"
        // ClipDescription.EXTRA_IS_SENSITIVE, which only newer versions know by name.
        private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

        /** [postedAt] is in seconds, as sites give it. */
        @JvmStatic
        fun create(boardName: String, threadId: Long, postId: Long, postedAt: Long) = DeletePostDialog().apply {
            arguments = Bundle().apply {
                putString(BOARD, boardName)
                putLong(THREAD, threadId)
                putLong(POST, postId)
                putLong(TIME, postedAt)
            }
        }
    }
}
