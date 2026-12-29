package com.emogoth.android.phone.mimi.dialog

import android.app.Dialog
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import com.emogoth.android.phone.mimi.R
import com.emogoth.android.phone.mimi.app.MimiApplication
import com.emogoth.android.phone.mimi.db.DatabaseUtils
import com.emogoth.android.phone.mimi.site.Sites
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Lists the image boards in the app. Tapping one shows its boards. */
class SiteListDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val sites = Sites.all()
        val current = Sites.current
        val builder = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.image_boards)
                .setSingleChoiceItems(sites.map { it.name }.toTypedArray(), sites.indexOfFirst { it.id == current.id }) { _, which ->
                    Sites.current = sites[which]
                    parentFragmentManager.setFragmentResult(CHANGED, Bundle.EMPTY)
                    dismiss()
                }
                .setPositiveButton(R.string.add) { _, _ -> AddSiteDialog().show(parentFragmentManager, AddSiteDialog.TAG) }
                .setNegativeButton(R.string.cancel, null)
        if (current.id != Sites.FOURCHAN_ID) {
            builder.setNeutralButton(R.string.remove) { _, _ ->
                RemoveSiteDialog().also { it.arguments = bundleOf(RemoveSiteDialog.SITE to current.id) }
                        .show(parentFragmentManager, RemoveSiteDialog.TAG)
            }
        }
        return builder.create()
    }

    companion object {
        const val TAG = "site_list"

        /** Sent whenever the list of boards should show another site. */
        const val CHANGED = "site_changed"
    }
}

/** Removing a site also deletes what was saved for it, so it always asks first. */
class RemoveSiteDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val id = requireArguments().getString(SITE)!!
        return MaterialAlertDialogBuilder(requireContext())
                .setMessage(getString(R.string.site_remove_question, id))
                .setPositiveButton(R.string.remove) { _, _ ->
                    val site = Sites.byId(id)
                    if (site != null) {
                        val manager = parentFragmentManager
                        DatabaseUtils.singleOnIo { Sites.remove(site) }
                                .compose(DatabaseUtils.applySingleSchedulers())
                                .subscribe({
                                    Toast.makeText(MimiApplication.instance,
                                            MimiApplication.instance.getString(R.string.site_removed, id), Toast.LENGTH_SHORT).show()
                                    if (!manager.isDestroyed) manager.setFragmentResult(SiteListDialog.CHANGED, Bundle.EMPTY)
                                }, { Log.e(TAG, "Could not remove $id", it) })
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .create()
    }

    companion object {
        const val TAG = "remove_site"
        const val SITE = "site"
    }
}
