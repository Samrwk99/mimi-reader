package com.emogoth.android.phone.mimi.widget

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Keeps the thread still when a post is touched. Post text is selectable, so tapping a link in it
 * gives it focus, and RecyclerView would then scroll to fit that whole post on screen.
 */
class ThreadLayoutManager(context: Context) : LinearLayoutManager(context) {
    override fun onRequestChildFocus(
        parent: RecyclerView,
        state: RecyclerView.State,
        child: View,
        focused: View?
    ): Boolean = parent.isInTouchMode || super.onRequestChildFocus(parent, state, child, focused)

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView,
        child: View,
        rect: Rect,
        immediate: Boolean,
        focusedChildVisible: Boolean
    ): Boolean {
        // Dragging a text selection past the edge still needs to scroll.
        val selectingText = (child.findFocus() as? TextView)?.hasSelection() == true
        if (parent.isInTouchMode && !selectingText) {
            return false
        }
        return super.requestChildRectangleOnScreen(parent, child, rect, immediate, focusedChildVisible)
    }
}
