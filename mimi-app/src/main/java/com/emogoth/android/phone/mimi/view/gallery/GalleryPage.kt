package com.emogoth.android.phone.mimi.view.gallery

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import androidx.appcompat.widget.AppCompatImageView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.emogoth.android.phone.mimi.BuildConfig
import com.emogoth.android.phone.mimi.R
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.databinding.ViewGalleryVideoErrorBinding
import com.emogoth.android.phone.mimi.util.DownloadItem
import com.emogoth.android.phone.mimi.util.DownloadListener
import com.emogoth.android.phone.mimi.util.MimiPrefs
import com.emogoth.android.phone.mimi.util.ThumbnailInstead
import com.emogoth.android.phone.mimi.util.isFileGone
import com.emogoth.android.phone.mimi.viewmodel.GalleryItem
import com.emogoth.android.phone.mimi.viewmodel.GalleryViewModel
import java.io.File

@SuppressLint("ViewConstructor") // This custom view should not be instantiated in xml
abstract class GalleryPage(context: Context, private val viewModel: GalleryViewModel) : FrameLayout(context), DownloadListener {
    companion object {
        val LOG_TAG: String = GalleryPage::class.java.simpleName
        const val MAX_RETRIES = 5
    }

    var postId: Long = -1

    protected var downloadComplete = false
    protected var pageSelected = false
    protected var loaded = false
    protected var downloadError: Throwable? = null
        private set

    /** This file can never be shown, so the slideshow should move on. */
    var cannotShow = false
        private set

    private var errorBinding: ViewGalleryVideoErrorBinding? = null
    private var thumbnailView: AppCompatImageView? = null

    private var eventListener: ((GalleryPageEvent) -> Unit)? = null

    val contentReady: Boolean
        get() = loaded

    private var childView: View? = null
    private var progressView: ProgressBar? = null

    private var progressViewID = View.generateViewId()
    private var progress: Int = 0
        set(value) {
            field = value
            if (value in 0..100) {
                progressView?.progress = field
            }
        }

    private var retryCount = 0

    init {
        id = View.generateViewId()

        val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        params.gravity = Gravity.CENTER
        layoutParams = params

        val v = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
        val progressParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        progressParams.gravity = Gravity.CENTER

        v.id = progressViewID
        v.layoutParams = progressParams
        v.max = 100
        v.setPadding(10, 0, 10, 0)

        progressView = v
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (findViewById<ProgressBar>(progressViewID) == null) {
            addView(progressView)
        }

        val error = downloadError
        if (error != null) {
            onError(error)
        } else if (downloadComplete && !loaded) {
            onComplete()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        loaded = false
    }



    protected var downloadItem = DownloadItem.empty()

    val localFile: File
        get() {
            return downloadItem.file
        }

    fun bind(item: GalleryItem, listener: (GalleryPageEvent) -> Unit) {
        eventListener = listener
        retryCount = 0
        loaded = false
        clearError()
        onViewBind()
        if (downloadItem.id != item.id) {
            // This page is being reused: stop hearing about the previous item's download.
            viewModel.removeDownloadListener(downloadItem.id, this)
        }
        if (item != GalleryItem.empty()) {
            postId = item.id
            downloadComplete = false
            downloadItem = viewModel.addDownloadListener(item.id, this)
            progressView?.progress = 0
            progressView?.visibility = View.VISIBLE
            childView?.visibility = View.INVISIBLE
        } else {
            downloadComplete = true
            progressView?.visibility = View.GONE
            childView?.visibility = View.VISIBLE
        }
    }

    protected fun notifyContentReady() {
        eventListener?.invoke(GalleryPageEvent.CONTENT_READY)
    }

    protected fun notifyPlaybackCompleted() {
        eventListener?.invoke(GalleryPageEvent.PLAYBACK_COMPLETED)
    }

    protected fun notifyNeedsRetry() {
        eventListener?.invoke(GalleryPageEvent.NEEDS_RETRY)
    }

    protected fun notifyCannotShow() {
        cannotShow = true
        eventListener?.invoke(GalleryPageEvent.CANNOT_SHOW)
    }

    /** Whether the site has a picture of this file, to show when the file itself can't be. */
    protected val hasThumbnail: Boolean
        get() = ThumbnailInstead.isUseful(downloadItem.thumbUrl, downloadItem.url)

    /**
     * Says why the file isn't there, with a Retry button. Its thumbnail takes its place when there is
     * one, and then the button is offered for a lost file too, in case the site brings it back.
     */
    protected fun showLoadError() {
        val gone = downloadError?.isFileGone() == true
        viewModel.failures[downloadItem.id] = gone
        val binding = errorBinding ?: ViewGalleryVideoErrorBinding.inflate(LayoutInflater.from(context), this, false).also {
            it.videoExternalButton.visibility = View.GONE
            it.videoRetryButton.setOnClickListener {
                downloadItem.file.delete()
                onRetry()
                retryDownload(byUser = true)
            }
            addView(it.root)
            errorBinding = it
        }
        binding.videoErrorMessage.setText(if (gone) R.string.gallery_file_gone else R.string.gallery_file_not_loaded)
        binding.videoRetryButton.visibility = if (gone) View.GONE else View.VISIBLE
        moveError(binding, Gravity.CENTER)
        binding.root.visibility = View.VISIBLE
        if (hasThumbnail) showThumbnail(binding, gone)
    }

    private fun showThumbnail(binding: ViewGalleryVideoErrorBinding, gone: Boolean) {
        val picture = thumbnailView ?: AppCompatImageView(context).also {
            it.scaleType = ImageView.ScaleType.FIT_CENTER
            it.setOnClickListener { closeGallery() }
            thumbnailView = it
            addView(it, indexOfChild(binding.root), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        }
        val item = downloadItem
        picture.visibility = View.INVISIBLE
        Glide.with(MimiApplication.instance).load(item.thumbUrl).listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, first: Boolean) = false

            override fun onResourceReady(drawable: Drawable, model: Any, target: Target<Drawable>, source: DataSource, first: Boolean): Boolean {
                // The page may have moved on to another file, or be trying this one again.
                if (downloadItem !== item || binding.root.visibility != View.VISIBLE) return false
                picture.visibility = View.VISIBLE
                binding.videoErrorMessage.setText(if (gone) R.string.gallery_gone_thumbnail else R.string.gallery_failed_thumbnail)
                binding.videoRetryButton.visibility = View.VISIBLE
                moveError(binding, Gravity.BOTTOM)
                return false
            }
        }).into(picture)
    }

    private fun moveError(binding: ViewGalleryVideoErrorBinding, to: Int) {
        binding.root.layoutParams = (binding.root.layoutParams as LayoutParams).also { it.gravity = to }
    }

    private fun clearError() {
        thumbnailView?.let {
            Glide.with(MimiApplication.instance).clear(it)
            it.visibility = View.GONE
        }
        downloadError = null
        cannotShow = false
        errorBinding?.root?.visibility = View.GONE
    }

    protected fun addMainChildView(child: View, closeGalleryOnClick: Boolean = true) {
        if (progressView != null) {
            val v = progressView
            v?.visibility = View.GONE
        }

        val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        params.gravity = Gravity.CENTER
        child.layoutParams = params

        if (closeGalleryOnClick) {
            child.setOnClickListener { closeGallery() }
        }

        addView(child)

        childView = child
    }

    private fun closeGallery() {
        val activity = context as? Activity ?: return
        if (MimiPrefs.closeGalleryOnClick(activity)) activity.finish()
    }

    /** The user wants to try again. Called before the download starts. */
    protected open fun onRetry() {}

    protected fun retryDownload(byUser: Boolean = false): Boolean {
        if (byUser) {
            retryCount = 0
        }
        if (retryCount < MAX_RETRIES) {
            retryCount++
            viewModel.failures.remove(downloadItem.id)
            clearError()
            downloadComplete = false
            loaded = false
            progress = 0
            progressView?.visibility = View.VISIBLE
            childView?.visibility = View.INVISIBLE
            viewModel.retryDownload(downloadItem)
            return true
        }

        return false
    }

    override fun onBytesReceived(progress: Int) {
        this.progress = progress
    }

    override fun onComplete() {
        if (BuildConfig.DEBUG) {
            Log.d("GalleryPage", "onComplete called: ${downloadItem.file.absolutePath}")
        }

        if (downloadItem.file.exists()) {
            viewModel.failures.remove(downloadItem.id)
            clearError()
        } else if (downloadError == null) {
            Log.w("GalleryPage", "onComplete called, but file does not exist: ${downloadItem.file.absolutePath}")
            Log.w("ImagePage", "onComplete called, but file does not exist: \n" +
                    "${downloadItem.file.absolutePath} \n" +
                    "${downloadItem.url} \n" +
                    "${downloadItem.thumbUrl} \n" +
                    "${downloadItem.id}")

            if (retryCount < MAX_RETRIES) {
                retryCount++
                viewModel.retryDownload(downloadItem)
            }
        }

        downloadComplete = true

        progressView?.visibility = View.GONE
        childView?.visibility = View.VISIBLE
    }

    override fun onError(t: Throwable) {
        downloadError = t
        downloadComplete = true
        progressView?.visibility = View.GONE
        childView?.visibility = View.VISIBLE
        Log.e(LOG_TAG, "Error downloading file", t)
        if (t.isFileGone()) {
            notifyCannotShow()
        }
    }

    abstract fun onViewBind()

    open fun onPageSelectedChange(selected: Boolean) {
        pageSelected = selected

        if (downloadComplete) {
            progressView?.visibility = View.GONE
            childView?.visibility = View.VISIBLE
        } else {
            progressView?.visibility = View.VISIBLE
            childView?.visibility = View.INVISIBLE
        }
    }

    open fun onHostPause() {
        // Only media-backed pages need to react.
    }

    open fun onHostResume() {
        // Only media-backed pages need to react.
    }

    open fun fullScreen(enabled: Boolean = true) {

    }
}

enum class GalleryPageEvent {
    CONTENT_READY,
    PLAYBACK_COMPLETED,

    /** Gone from the server, or a format this phone can't play. */
    CANNOT_SHOW,

    /** Failed, but trying again might work. */
    NEEDS_RETRY
}
