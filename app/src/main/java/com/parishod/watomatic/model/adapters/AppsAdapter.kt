package com.parishod.watomagic.model.adapters

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.materialswitch.MaterialSwitch
import com.parishod.watomagic.R
import com.parishod.watomagic.model.data.AppItem
import com.parishod.watomagic.model.data.DialogListItem
import com.parishod.watomagic.model.preferences.PreferencesManager
import com.parishod.watomagic.model.utils.Constants

class AppsAdapter(
    private val items: List<DialogListItem>,
    private val onToggle: (Int, Boolean) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_SECTION_HEADER = 0
        private const val VIEW_TYPE_APP = 1
    }

    override fun getItemViewType(position: Int): Int {
        return when (items[position]) {
            is DialogListItem.SectionHeader -> VIEW_TYPE_SECTION_HEADER
            is DialogListItem.AppItemWrapper -> VIEW_TYPE_APP
        }
    }

    class SectionHeaderViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.sectionTitle)
    }

    class AppViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.item_icon)
        val name: TextView = view.findViewById(R.id.item_name)
        val status: TextView = view.findViewById(R.id.item_status)
        val toggle: MaterialSwitch = view.findViewById(R.id.item_toggle)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            VIEW_TYPE_SECTION_HEADER -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.section_header_item, parent, false)
                SectionHeaderViewHolder(view)
            }
            VIEW_TYPE_APP -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_app_toggle, parent, false)
                AppViewHolder(view)
            }
            else -> throw IllegalArgumentException("Invalid view type")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is DialogListItem.SectionHeader -> {
                (holder as SectionHeaderViewHolder).title.text = item.title
            }
            is DialogListItem.AppItemWrapper -> {
                val appHolder = holder as AppViewHolder
                val appItem = item.appItem
                val context = appHolder.itemView.context
                val preferencesManager = PreferencesManager.getPreferencesInstance(context)

                val icon: Drawable? = try {
                    context.packageManager.getApplicationIcon(appItem.packageName)
                } catch (ignore: PackageManager.NameNotFoundException) {
                    null
                }
                if (icon != null) {
                    appHolder.icon.setImageDrawable(icon)
                } else {
                    // App not installed in the current profile (e.g. Insular/work profile apps).
                    // Keep the toggle usable; notifications arriving for this package are
                    // still gated by the native supported-app filter and preferences.
                    val fallbackIconRes = if (appItem.iconRes != 0) {
                        appItem.iconRes
                    } else {
                        android.R.drawable.sym_def_app_icon
                    }
                    appHolder.icon.setImageResource(fallbackIconRes)
                }

                appHolder.name.text = resolveAppName(appItem)
                appHolder.toggle.setOnCheckedChangeListener(null)
                appHolder.toggle.isEnabled = true
                appHolder.toggle.isChecked = preferencesManager.isAppEnabled(appItem.packageName)
                appHolder.itemView.setOnClickListener(null)
                appHolder.toggle.setOnCheckedChangeListener { _, isChecked ->
                    preferencesManager.saveEnabledApps(appItem.packageName, isChecked)
                    onToggle(position, isChecked)
                }
            }
        }
    }

    override fun getItemCount(): Int = items.size

    private fun resolveAppName(appItem: AppItem): String {
        if (appItem.name.isNotBlank()) {
            return appItem.name
        }
        return Constants.SUPPORTED_APPS.firstOrNull { it.packageName == appItem.packageName }?.name
            ?: appItem.packageName
    }
}