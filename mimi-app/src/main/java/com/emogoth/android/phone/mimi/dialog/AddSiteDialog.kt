package com.emogoth.android.phone.mimi.dialog

import android.app.Dialog
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import com.emogoth.android.phone.mimi.R
import com.emogoth.android.phone.mimi.activity.SiteWindowActivity
import com.emogoth.android.phone.mimi.db.DatabaseUtils
import com.emogoth.android.phone.mimi.site.SiteChecks
import com.emogoth.android.phone.mimi.site.Sites
import com.emogoth.android.phone.mimi.site.engine.AddressException
import com.emogoth.android.phone.mimi.site.engine.SiteConfig
import com.emogoth.android.phone.mimi.site.engine.SiteDetector
import com.emogoth.android.phone.mimi.site.engine.SiteHttp
import com.emogoth.android.phone.mimi.site.engine.UnknownEngineException
import com.emogoth.android.phone.mimi.span.LinkSpan
import com.emogoth.android.phone.mimi.util.HttpClientFactory
import com.emogoth.android.phone.mimi.util.NetworkErrorMessage
import com.emogoth.android.phone.mimi.util.RxUtil
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.reactivex.Single
import io.reactivex.disposables.Disposable
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException

/** Asks for a site's address, works out how the site is built, and adds it. */
class AddSiteDialog : DialogFragment() {
    private lateinit var address: EditText
    private lateinit var boards: EditText
    private lateinit var status: TextView
    private var work: Disposable? = null
    private var found: SiteDetector.Found? = null
    private var checkedSite: String? = null
    private var backFromCheck = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val padding = (20 * resources.displayMetrics.density).toInt()
        address = EditText(requireContext()).apply {
            id = R.id.add_site_address
            setHint(R.string.site_address_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(text: Editable?) = forget()
            })
        }
        boards = EditText(requireContext()).apply {
            id = R.id.add_site_boards
            setHint(R.string.site_boards_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine()
            visibility = View.GONE
        }
        status = TextView(requireContext()).apply {
            setPadding(0, padding / 2, 0, 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val content = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(address)
            addView(boards)
            addView(status)
        }
        return MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.add_image_board)
                .setView(content)
                .setPositiveButton(R.string.site_check, null)
                .setNegativeButton(R.string.cancel, null)
                .create()
                .also { it.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE) }
    }

    override fun onStart() {
        super.onStart()
        // Set here, because the usual way closes the dialog on every tap.
        button()?.setOnClickListener {
            backFromCheck = false
            if (found == null) check() else add()
        }
        updateButton()
    }

    override fun onResume() {
        super.onResume()
        val site = checkedSite ?: return
        checkedSite = null
        if (SiteChecks.isWaitingSite(site)) return
        backFromCheck = true
        check()
    }

    override fun onDestroyView() {
        RxUtil.safeUnsubscribe(work)
        super.onDestroyView()
    }

    private fun button() = (dialog as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE)

    private fun updateButton() {
        button()?.setText(if (found == null) R.string.site_check else R.string.add)
    }

    /** Another address needs another look. */
    private fun forget() {
        RxUtil.safeUnsubscribe(work)
        button()?.isEnabled = true
        if (found == null) return
        found = null
        boards.visibility = View.GONE
        status.text = ""
        updateButton()
    }

    private fun check() {
        val typed = address.text.toString()
        val url = SiteDetector.parse(typed)
        if (url == null) {
            status.setText(R.string.site_bad_address)
            return
        }
        Sites.findThread(url.toString())?.let {
            val context = requireActivity()
            dismiss()
            LinkSpan.openThread(context, it.boardName, it.threadId, true)
            return
        }
        val id = SiteDetector.siteId(url)
        if (FOURCHAN_HOSTS.any { id == it || id.endsWith(".$it") }) {
            status.text = getString(R.string.site_already_added, Sites.FOURCHAN.name)
            return
        }
        if (Sites.byId(id) != null) {
            status.text = getString(R.string.site_already_added, id)
            return
        }
        Sites.tryOut(url.host)
        run(Single.fromCallable { SiteDetector(HttpClientFactory.getInstance().client).detect(typed) }) { result ->
            when {
                Sites.byId(result.config.id) != null -> {
                    status.text = getString(R.string.site_already_added, result.config.id)
                    return@run
                }
                result.boards.isNotEmpty() ->
                    status.text = getString(R.string.site_found, result.config.id, result.config.engine.label, result.boards.size)
                else -> {
                    status.text = getString(R.string.site_needs_boards, result.config.id, result.config.engine.label)
                    boards.visibility = View.VISIBLE
                    if (boards.text.isNullOrBlank()) boards.setText(result.config.boards.joinToString(", "))
                }
            }
            found = result
            updateButton()
        }
    }

    private fun add() {
        val result = found ?: return
        if (result.boards.isNotEmpty()) {
            finish(result.config)
            return
        }
        val names = boards.text.toString().split(',', ' ').map { it.trim().trim('/') }.filter { it.isNotEmpty() }.distinct()
        if (names.isEmpty()) {
            boards.requestFocus()
            return
        }
        run(Single.fromCallable { withWorkingBoards(result.config, names) }) { config ->
            if (config.boards.isEmpty()) status.setText(R.string.site_no_board) else finish(config)
        }
    }

    /** Keeps the boards that really open, so a typing mistake doesn't end up in the list. */
    private fun withWorkingBoards(config: SiteConfig, names: List<String>): SiteConfig {
        val engine = SiteDetector.create(config, SiteHttp(HttpClientFactory.getInstance().client, config.id, config.address))
        val working = names.filter { name ->
            try {
                engine.catalog(name)
                true
            } catch (e: retrofit2.HttpException) {
                if (e.code() != 404) throw e
                false
            }
        }
        return engine.config.copy(boards = working)
    }

    private fun finish(config: SiteConfig) {
        val site = Sites.add(config)
        SiteChecks.passed(site.id)
        Sites.current = site
        if (!parentFragmentManager.isStateSaved) dismiss() else dismissAllowingStateLoss()
        parentFragmentManager.setFragmentResult(SiteListDialog.CHANGED, Bundle.EMPTY)
    }

    private fun <T> run(job: Single<T>, done: (T) -> Unit) {
        RxUtil.safeUnsubscribe(work)
        status.setText(R.string.site_checking)
        button()?.isEnabled = false
        work = job.compose(DatabaseUtils.applySingleSchedulers()).subscribe({
            button()?.isEnabled = true
            done(it)
        }, {
            Log.w(TAG, "Could not add the site", it)
            button()?.isEnabled = true
            showError(it)
        })
    }

    private fun showError(error: Throwable) {
        val check = SiteChecks.find(error)
        if (check != null && backFromCheck) {
            // Opening the page over and over wouldn't tell the user what is wrong.
            backFromCheck = false
            status.text = getString(R.string.site_check_not_passed, check.answer)
            return
        }
        if (check != null) {
            status.setText(R.string.site_check_again)
            Sites.tryOut(check.url.toHttpUrl().host)
            checkedSite = check.siteId
            startActivity(SiteWindowActivity.intent(requireContext(), check.siteId, check.url, true))
            return
        }
        when (error) {
            is AddressException -> status.setText(R.string.site_bad_address)
            is UnknownEngineException -> status.setText(R.string.site_unknown_engine)
            is IOException, is retrofit2.HttpException -> status.setText(NetworkErrorMessage.resourceFor(error))
            else -> status.setText(R.string.site_unknown_engine)
        }
    }

    companion object {
        const val TAG = "add_site"
        private val FOURCHAN_HOSTS = listOf("4chan.org", "4channel.org", "4cdn.org")
    }
}
