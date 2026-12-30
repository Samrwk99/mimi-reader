package com.emogoth.android.phone.mimi.dialog

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.DialogFragment
import com.emogoth.android.phone.mimi.R
import com.emogoth.android.phone.mimi.site.SiteChecks
import com.emogoth.android.phone.mimi.site.engine.Draft
import com.emogoth.android.phone.mimi.util.SiteForm
import com.emogoth.android.phone.mimi.view.MimiWebView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * A site's own reply form in a small window, with everything filled in. It is for sites that only
 * take a post when a person sent it with that form, so the last tap is always the user's.
 */
class SitePostDialog : DialogFragment() {
    private val handler = Handler(Looper.getMainLooper())
    private val look = Runnable { askPage() }
    private val siteId by lazy { requireArguments().getString(SITE).orEmpty() }
    private val form by lazy { SiteForm.fromBundle(requireArguments().getBundle(FORM)!!, siteId) }
    private var webView: WebView? = null
    private var status: TextView? = null
    private var tried = false
    private var answered = false
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data))
        fileCallback = null
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        tried = savedInstanceState?.getBoolean(TRIED) ?: false
        val density = resources.displayMetrics.density
        val padding = (12 * density).toInt()
        val content = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, 0)
        }
        content.addView(TextView(requireContext()).apply { setText(R.string.site_panel_instructions) })
        status = TextView(requireContext()).apply {
            setText(R.string.site_panel_loading)
            setPadding(0, padding / 2, 0, 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also(content::addView)
        // After a restart the page is new, and filling it in again could send the same post twice.
        if (!tried) try {
            val height = minOf((420 * density).toInt(), resources.displayMetrics.heightPixels / 2)
            webView = createWebView().also {
                content.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply { topMargin = padding / 2 })
                it.loadUrl(requireArguments().getString(PAGE)!!)
            }
        } catch (e: RuntimeException) {
            // The phone's WebView can be missing or in the middle of an update.
            status?.setText(R.string.site_window_unavailable)
        }
        return MaterialAlertDialogBuilder(requireContext())
                .setBackgroundInsetTop(padding).setBackgroundInsetBottom(padding)
                .setBackgroundInsetStart(padding).setBackgroundInsetEnd(padding)
                .setTitle(getString(R.string.site_panel_title, siteId))
                .setView(content)
                .setNegativeButton(android.R.string.cancel) { dialog, _ -> dialog.cancel() }
                .setNeutralButton(R.string.site_panel_full_page) { dialog, _ ->
                    // Once something was sent, that comes first.
                    if (tried) dialog.cancel() else answer(Bundle().apply { putBoolean(RESULT_FULL_PAGE, true) })
                }
                .create().apply { setCanceledOnTouchOutside(false) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val view = MimiWebView(requireContext())
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = form.answer(request)

            // Links to other places would replace the form.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.isForMainFrame && !form.belongsOn(request.url)

            override fun onPageFinished(view: WebView, url: String?) {
                if (url != null && form.belongsOn(Uri.parse(url))) view.evaluateJavascript(form.script(view.context), null)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                dialog?.cancel()
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    filePicker.launch(params.createIntent())
                    true
                } catch (e: ActivityNotFoundException) {
                    fileCallback = null
                    false
                }
            }
        }
        return view
    }

    private fun askPage() {
        val view = webView ?: return
        view.evaluateJavascript(SiteForm.STATE) { answer -> if (webView != null) show(SiteForm.state(answer)) }
        handler.postDelayed(look, LOOK_MILLIS)
    }

    private fun show(state: SiteForm.State) {
        state.tried?.let { tried = it }
        state.posted?.let {
            CookieManager.getInstance().flush()
            SiteChecks.passed(siteId)
            answer(Bundle().apply {
                putLong(RESULT_THREAD, it.thread)
                putLong(RESULT_POST, it.post)
            })
            return
        }
        val text = when {
            state.refused != null -> getString(R.string.site_panel_refused, state.refused)
            state.unclear != null -> getString(R.string.site_panel_unclear)
            state.noFiles -> getString(R.string.site_form_no_files)
            state.filled -> null
            state.ready != null -> getString(R.string.site_panel_no_form)
            else -> getString(R.string.site_panel_loading)
        }
        if (text != null && status?.text?.toString() != text) status?.text = text
        status?.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun answer(result: Bundle) {
        if (answered || !isAdded || parentFragmentManager.isStateSaved) return
        answered = true
        parentFragmentManager.setFragmentResult(RESULT, result)
        dismiss()
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        answer(Bundle().apply { putBoolean(RESULT_TRIED, tried) })
    }

    override fun onStart() {
        super.onStart()
        requireDialog().window?.apply {
            // Dialogs with a page in them don't get a keyboard otherwise.
            clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        if (webView == null && tried) handler.post { if (isAdded) dialog?.cancel() }
        handler.postDelayed(look, LOOK_MILLIS)
    }

    override fun onStop() {
        handler.removeCallbacks(look)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(TRIED, tried)
    }

    override fun onDestroyView() {
        handler.removeCallbacksAndMessages(null)
        fileCallback?.onReceiveValue(null)
        fileCallback = null
        webView?.let {
            it.stopLoading()
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        webView = null
        status = null
        super.onDestroyView()
    }

    companion object {
        const val RESULT = "site_post_result"
        const val RESULT_THREAD = "thread"
        const val RESULT_POST = "post"
        const val RESULT_TRIED = "tried"
        const val RESULT_FULL_PAGE = "full_page"
        private const val SITE = "site"
        private const val PAGE = "page"
        private const val FORM = "form"
        private const val TRIED = "tried"
        private const val LOOK_MILLIS = 400L

        @JvmStatic
        fun create(siteId: String, page: String, draft: Draft): SitePostDialog = SitePostDialog().apply {
            arguments = Bundle().apply {
                putString(SITE, siteId)
                putString(PAGE, page)
                putBundle(FORM, SiteForm.toBundle(draft))
            }
        }
    }
}
