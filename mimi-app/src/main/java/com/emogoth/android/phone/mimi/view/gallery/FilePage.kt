package com.emogoth.android.phone.mimi.view.gallery

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.emogoth.android.phone.mimi.R
import com.emogoth.android.phone.mimi.util.MimiUtil
import com.emogoth.android.phone.mimi.util.Utils
import com.emogoth.android.phone.mimi.viewmodel.GalleryViewModel

/** A file of a kind the app can't show, such as an archive. It can still be saved or opened elsewhere. */
@SuppressLint("ViewConstructor")
class FilePage(context: Context, viewModel: GalleryViewModel) : GalleryPage(context, viewModel) {
    private val message = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
    }
    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(message)
        addView(Button(context).apply {
            setText(R.string.open_in_other_app)
            setOnClickListener { openElsewhere() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    init {
        addMainChildView(content, closeGalleryOnClick = false)
    }

    override fun onViewBind() {}

    override fun onComplete() {
        super.onComplete()
        if (!isAttachedToWindow) return
        message.text = context.getString(R.string.open_file_elsewhere, localFile.extension.uppercase())
        loaded = true
        notifyContentReady()
    }

    override fun onError(t: Throwable) {
        super.onError(t)
        content.visibility = INVISIBLE
        showLoadError()
    }

    private fun openElsewhere() {
        val uri = (if (localFile.isFile) MimiUtil.getFileProvider(localFile) else null) ?: return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, Utils.getMimeType(localFile.extension))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, R.string.no_app_for_file, Toast.LENGTH_SHORT).show()
        }
    }
}
