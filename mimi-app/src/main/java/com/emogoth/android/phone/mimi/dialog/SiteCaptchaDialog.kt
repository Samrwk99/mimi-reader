package com.emogoth.android.phone.mimi.dialog

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import com.emogoth.android.phone.mimi.R
import com.emogoth.android.phone.mimi.site.engine.Captcha
import com.emogoth.android.phone.mimi.view.MimiWebView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson

/**
 * Shows whatever an added site asks for before a post: a picture, a question, a grid of pictures or
 * a provider's widget. The user answers it, and the answer is handed back once.
 */
class SiteCaptchaDialog : DialogFragment() {
    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { onTick() }
    private var input: EditText? = null
    private var grid: GridView? = null
    private var webView: WebView? = null
    private var status: TextView? = null
    private var sent = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val density = resources.displayMetrics.density
        val padding = (20 * density).toInt()
        val content = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
        }
        listOf(NOTE, QUESTION).mapNotNull { requireArguments().getString(it) }
                .forEach { content.addView(TextView(requireContext()).apply { text = it }) }

        when (requireArguments().getString(KIND)) {
            KIND_GRID -> addGrid(content)
            KIND_WIDGET -> addWidget(content, density)
            else -> addText(content, density)
        }
        status = TextView(requireContext()).apply { setPadding(0, padding / 2, 0, 0) }.also(content::addView)

        val scroll = ScrollView(requireContext()).apply { addView(content) }
        val builder = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.captcha_title)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.captcha_new) { _, _ -> askAgain() }
        if (requireArguments().getString(KIND) != KIND_WIDGET) builder.setPositiveButton(R.string.captcha_send_message, null)
        return builder.create()
    }

    private fun addText(content: LinearLayout, density: Float) {
        image()?.let { picture ->
            content.addView(ImageView(requireContext()).apply {
                setImageBitmap(picture)
                // Many are drawn dark on see-through, which is unreadable on a dark theme.
                setBackgroundColor(Color.WHITE)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = getString(R.string.captcha_title)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (120 * density).toInt()))
        }
        input = EditText(requireContext()).apply {
            id = R.id.site_captcha_input
            setHint(R.string.captcha_answer_hint)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, _, _ ->
                send()
                true
            }
        }.also(content::addView)
    }

    private fun addGrid(content: LinearLayout) {
        val picture = image() ?: return
        grid = GridView(requireContext(), picture, requireArguments().getInt(SIZE)).also {
            content.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun addWidget(content: LinearLayout, density: Float) {
        val provider = Captcha.Provider.valueOf(requireArguments().getString(PROVIDER)!!)
        val view = MimiWebView(requireContext())
        webView = view
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = object : WebViewClient() {
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                dismissAllowingStateLoss()
                return true
            }
        }
        // Providers check which site the widget is on, so it has to appear to be on that page.
        view.loadDataWithBaseURL(requireArguments().getString(PAGE), widgetPage(provider, requireArguments().getString(SITE_KEY)!!),
                "text/html", "UTF-8", null)
        content.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (420 * density).toInt()))
    }

    private fun image(): Bitmap? = requireArguments().getByteArray(IMAGE)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    override fun onStart() {
        super.onStart()
        val dialog = requireDialog() as AlertDialog
        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        if (input != null) dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        input?.requestFocus()
        // Set here, because the usual way closes the dialog even when nothing was filled in.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { send() }
        handler.post(tick)
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        super.onStop()
    }

    private fun onTick() {
        val left = (requireArguments().getLong(EXPIRES) - System.currentTimeMillis()) / 1000
        val expires = requireArguments().getLong(EXPIRES) != Long.MAX_VALUE
        if (expires) {
            status?.text = if (left > 0) getString(R.string.captcha_time_left, left) else getString(R.string.captcha_expired)
            (dialog as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = left > 0
        }
        webView?.evaluateJavascript("window.mimiToken || ''") { raw ->
            val token = try {
                Gson().fromJson(raw, String::class.java)
            } catch (e: RuntimeException) {
                null
            }
            if (!token.isNullOrEmpty()) answer(listOf(token))
        }
        handler.postDelayed(tick, 1000)
    }

    private fun send() {
        if (requireArguments().getLong(EXPIRES) <= System.currentTimeMillis()) return
        val chosen = grid?.chosen()
        if (chosen != null) {
            if (chosen.isNotEmpty()) answer(chosen.map { it.toString() })
            return
        }
        val text = input?.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) answer(listOf(text))
    }

    private fun answer(values: List<String>) {
        if (sent || !isAdded || parentFragmentManager.isStateSaved) return
        sent = true
        parentFragmentManager.setFragmentResult(RESULT, Bundle().apply {
            putString(RESULT_ID, requireArguments().getString(ID))
            putStringArrayList(RESULT_VALUES, ArrayList(values))
        })
        dismiss()
    }

    private fun askAgain() {
        if (sent || !isAdded || parentFragmentManager.isStateSaved) return
        sent = true
        parentFragmentManager.setFragmentResult(RESULT, Bundle().apply { putBoolean(RESULT_AGAIN, true) })
    }

    override fun onDestroyView() {
        handler.removeCallbacks(tick)
        webView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        webView = null
        super.onDestroyView()
    }

    /** One picture made of equal tiles, where tapping a tile picks it. */
    private class GridView(context: android.content.Context, private val picture: Bitmap, private val size: Int) : View(context) {
        private val picked = BooleanArray(size * size)
        private val shade = Paint().apply { color = 0x8800AA00.toInt() }
        private val line = Paint().apply { color = Color.GRAY; strokeWidth = 2f }
        private val whole = Rect()

        fun chosen(): List<Int> = picked.indices.filter { picked[it] }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val side = minOf(MeasureSpec.getSize(widthMeasureSpec), (360 * resources.displayMetrics.density).toInt())
            setMeasuredDimension(side, side)
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.WHITE)
            whole.set(0, 0, width, height)
            canvas.drawBitmap(picture, null, whole, null)
            val tile = width / size.toFloat()
            for (index in picked.indices) {
                val left = index % size * tile
                val top = index / size * tile
                if (picked[index]) canvas.drawRect(left, top, left + tile, top + tile, shade)
            }
            for (i in 1 until size) {
                canvas.drawLine(i * tile, 0f, i * tile, height.toFloat(), line)
                canvas.drawLine(0f, i * tile, width.toFloat(), i * tile, line)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP && width > 0) {
                val column = (event.x * size / width).toInt()
                val row = (event.y * size / height).toInt()
                if (column in 0 until size && row in 0 until size) {
                    val index = row * size + column
                    picked[index] = !picked[index]
                    invalidate()
                }
            }
            return true
        }
    }

    companion object {
        const val RESULT = "site_captcha_answer"
        const val RESULT_ID = "id"
        const val RESULT_VALUES = "values"
        const val RESULT_AGAIN = "again"

        private const val KIND = "kind"
        private const val KIND_TEXT = "text"
        private const val KIND_GRID = "grid"
        private const val KIND_WIDGET = "widget"
        private const val ID = "id"
        private const val IMAGE = "image"
        private const val QUESTION = "question"
        private const val NOTE = "note"
        private const val SIZE = "size"
        private const val EXPIRES = "expires"
        private const val PROVIDER = "provider"
        private const val SITE_KEY = "site_key"
        private const val PAGE = "page"

        /** Null for the kinds that have no dialog. [note] says why it is asked again. */
        @JvmStatic
        fun create(captcha: Captcha, note: String?): SiteCaptchaDialog? {
            val arguments = Bundle()
            when (captcha) {
                is Captcha.Text -> arguments.apply {
                    putString(KIND, KIND_TEXT)
                    putString(ID, captcha.id)
                    putByteArray(IMAGE, captcha.image)
                    putString(QUESTION, captcha.question)
                    putLong(EXPIRES, captcha.expiresAt)
                }
                is Captcha.Grid -> arguments.apply {
                    putString(KIND, KIND_GRID)
                    putString(ID, captcha.id)
                    putByteArray(IMAGE, captcha.image)
                    putString(QUESTION, captcha.question)
                    putInt(SIZE, captcha.size)
                    putLong(EXPIRES, captcha.expiresAt)
                }
                is Captcha.Widget -> arguments.apply {
                    putString(KIND, KIND_WIDGET)
                    putString(ID, captcha.provider.name)
                    putString(PROVIDER, captcha.provider.name)
                    putString(SITE_KEY, captcha.siteKey)
                    putString(PAGE, captcha.pageUrl)
                    putLong(EXPIRES, Long.MAX_VALUE)
                }
                is Captcha.Page, Captcha.None -> return null
            }
            return SiteCaptchaDialog().also { it.arguments = arguments.apply { putString(NOTE, note) } }
        }

        internal fun widgetPage(provider: Captcha.Provider, siteKey: String): String {
            val (script, name) = when (provider) {
                Captcha.Provider.HCAPTCHA -> "https://js.hcaptcha.com/1/api.js" to "h-captcha"
                Captcha.Provider.RECAPTCHA -> "https://www.google.com/recaptcha/api.js" to "g-recaptcha"
                Captcha.Provider.TURNSTILE -> "https://challenges.cloudflare.com/turnstile/v0/api.js" to "cf-turnstile"
            }
            // The key comes from the site, so nothing in it may end the attribute it sits in.
            val key = siteKey.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            return """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                <script>function mimiDone(token){window.mimiToken=token}</script>
                <script src="$script" async defer></script></head>
                <body><div class="$name" data-sitekey="$key" data-callback="mimiDone"></div></body></html>"""
        }
    }
}
