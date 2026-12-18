package com.muzrc.dpad.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.muzrc.dpad.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object AppPickerDialog {

    private data class AppEntry(
        val packageName: String,
        val label: String,
        val icon: Drawable?
    )

    fun show(
        context: Context,
        scope: LifecycleCoroutineScope,
        initiallySelected: Set<String>,
        onConfirmed: (Set<String>) -> Unit
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_app_picker, null)
        val etSearch = view.findViewById<EditText>(R.id.etSearchApps)
        val lvApps = view.findViewById<ListView>(R.id.lvApps)
        val layoutLoading = view.findViewById<View>(R.id.layoutLoading)
        val tvEmpty = view.findViewById<TextView>(R.id.tvEmptyApps)

        val selected = initiallySelected.toMutableSet()
        var allApps: List<AppEntry> = emptyList()
        var filteredApps: List<AppEntry> = emptyList()

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = filteredApps.size
            override fun getItem(position: Int): AppEntry = filteredApps[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: LayoutInflater.from(context)
                    .inflate(R.layout.item_app_picker, parent, false)
                val entry = filteredApps[position]
                row.findViewById<ImageView>(R.id.ivAppIcon).setImageDrawable(entry.icon)
                row.findViewById<TextView>(R.id.tvAppName).text = entry.label
                row.findViewById<TextView>(R.id.tvAppPackage).text = entry.packageName
                row.findViewById<CheckBox>(R.id.cbAppSelected).isChecked = entry.packageName in selected
                return row
            }
        }

        lvApps.adapter = adapter

        fun applyFilter(query: String) {
            val q = query.trim().lowercase()
            filteredApps = if (q.isEmpty()) {
                allApps
            } else {
                allApps.filter {
                    it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
                }
            }
            adapter.notifyDataSetChanged()
            lvApps.visibility = if (filteredApps.isNotEmpty()) View.VISIBLE else View.GONE
            tvEmpty.visibility = if (filteredApps.isEmpty()) View.VISIBLE else View.GONE
        }

        lvApps.setOnItemClickListener { _, _, position, _ ->
            val item = filteredApps.getOrNull(position) ?: return@setOnItemClickListener
            if (item.packageName in selected) {
                selected.remove(item.packageName)
            } else {
                selected.add(item.packageName)
            }
            adapter.notifyDataSetChanged()
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (allApps.isNotEmpty()) {
                    applyFilter(s?.toString().orEmpty())
                }
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.dialog_pick_apps_title)
            .setView(view)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                onConfirmed(selected.toSet())
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .setNeutralButton(R.string.btn_clear_all) { _, _ ->
                onConfirmed(emptySet())
            }
            .create()

        dialog.show()

        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                loadLaunchableAndTvApps(context, selected)
            }
            if (!dialog.isShowing) return@launch
            allApps = loaded
            layoutLoading.visibility = View.GONE
            applyFilter(etSearch.text?.toString().orEmpty())
        }
    }

    private fun loadLaunchableAndTvApps(
        context: Context,
        selected: Set<String>
    ): List<AppEntry> {
        val pm = context.packageManager
        val ownPkg = context.packageName
        val map = LinkedHashMap<String, AppEntry>()

        // Muat kedua-dua aplikasi telefon (LAUNCHER) dan aplikasi Android TV (LEANBACK_LAUNCHER)
        val intents = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        )

        for (intent in intents) {
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }

            for (ri in resolved) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == ownPkg || map.containsKey(pkg)) continue
                val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
                val icon = runCatching { ri.loadIcon(pm) }.getOrNull()
                map[pkg] = AppEntry(pkg, label, icon)
            }
        }

        return map.values.sortedWith(
            compareByDescending<AppEntry> { it.packageName in selected }
                .thenBy { it.label.lowercase() }
        )
    }
}
