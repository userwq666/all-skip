package com.a11yskip.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.a11yskip.app.service.Settings

/**
 * Which apps the assistant is allowed to act on.
 *
 * Off by default everywhere except the bundled test host. An accessibility tool that
 * starts acting on whatever is on screen is one nobody keeps installed, so permission is
 * granted app by app, and the list is sorted the way a screen reader user would expect:
 * alphabetically, with the current state spelled out in each row's own label.
 */
class AppPickerActivity : AppCompatActivity() {

    private lateinit var settings: Settings
    private lateinit var adapter: AppAdapter
    private lateinit var list: ListView
    private lateinit var summary: TextView
    private lateinit var search: EditText

    private val allApps = mutableListOf<AppRow>()
    private var query: String = ""

    /** System apps are noise for most people; they stay hidden unless asked for. */
    private var showSystem: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(8))
        }

        column.addView(TextView(this).apply {
            text = "选择应用"
            textSize = 24f
        })

        summary = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#424242"))
            setPadding(0, dp(8), 0, dp(12))
        }
        column.addView(summary)

        search = EditText(this).apply {
            hint = "搜索应用名或包名"
            textSize = 16f
            contentDescription = "搜索应用"
            minHeight = dp(56)
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim().orEmpty()
                adapter.refresh(visibleApps())
            }
        })
        column.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        list = ListView(this).apply {
            dividerHeight = 1
        }
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        column.addView(android.widget.Switch(this).apply {
            text = "显示系统应用"
            textSize = 15f
            minHeight = dp(56)
            contentDescription = "显示系统应用"
            setOnCheckedChangeListener { _, checked ->
                showSystem = checked
                adapter.refresh(visibleApps())
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        column.addView(Button(this).apply {
            text = "完成"
            textSize = 18f
            minHeight = dp(64)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)))

        setContentView(column)

        loadApps()
        adapter = AppAdapter()
        list.adapter = adapter
        adapter.refresh(visibleApps())
        updateSummary()
    }

    private fun loadApps() {
        val manager = packageManager
        val self = packageName
        manager.getInstalledApplications(PackageManager.GET_META_DATA)
            .asSequence()
            .filter { it.packageName != self }
            // Every installed app is a candidate, not only the ones with a launcher icon:
            // an app with ads can be opened from a link or from another app and never
            // appear in the drawer.
            .filter { manager.getLaunchIntentForPackage(it.packageName) != null ||
                (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { info ->
                AppRow(
                    pkg = info.packageName,
                    label = manager.getApplicationLabel(info).toString(),
                    system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                )
            }
            .sortedWith(compareBy({ it.label.lowercase() }, { it.pkg }))
            .toCollection(allApps)
    }

    private fun visibleApps(): List<AppRow> = allApps.filter { row ->
        // An app the user already allowed stays visible even if it is a system app;
        // otherwise it would look like the permission vanished.
        (showSystem || !row.system || settings.isEnabledFor(row.pkg)) &&
            (query.isEmpty() ||
                row.label.contains(query, ignoreCase = true) ||
                row.pkg.contains(query, ignoreCase = true))
    }

    private fun updateSummary() {
        val count = settings.enabledPackages.size
        summary.text = if (count == 0) {
            "当前没有生效的应用。助手不会在任何应用里出现。"
        } else {
            "已选择 $count 个应用。只有这些应用里会出现提示。"
        }
        summary.announceForAccessibility(summary.text)
    }

    private inner class AppAdapter : BaseAdapter() {
        private var rows: List<AppRow> = emptyList()

        fun refresh(newRows: List<AppRow>) {
            rows = newRows
            notifyDataSetChanged()
        }

        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): AppRow = rows[position]
        override fun getItemId(position: Int): Long = rows[position].pkg.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = rows[position]
            val enabled = settings.isEnabledFor(row.pkg)
            val box = (convertView as? CheckBox) ?: CheckBox(this@AppPickerActivity).apply {
                textSize = 17f
                minHeight = dp(56)
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            // One label carries everything a screen reader needs: name, package, state.
            box.text = buildString {
                append(row.label)
                if (row.system) append("（系统应用）")
                append("\n")
                append(row.pkg)
            }
            box.isChecked = enabled
            box.contentDescription = buildString {
                append(row.label)
                append(if (enabled) "，已允许" else "，未允许")
            }
            box.setOnCheckedChangeListener { _, checked ->
                if (checked) settings.allow(row.pkg) else settings.block(row.pkg)
                updateSummary()
            }
            return box
        }
    }

    private data class AppRow(val pkg: String, val label: String, val system: Boolean)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
