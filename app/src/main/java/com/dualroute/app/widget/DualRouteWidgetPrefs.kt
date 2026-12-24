package com.dualroute.app.widget

import android.content.Context
import androidx.core.content.edit

enum class WidgetLayoutMode(val code: Int, val labelZh: String, val descZh: String) {
    AUTO(0, "自动适应尺寸（推荐）", "4×2 展示完整 4 行；拉矮为 2 行精简尺寸时自动仅显示 Wi-Fi 与漫游行"),
    FULL_4(1, "标准 4 行", "始终显示顶栏开关、Wi-Fi、漫游与代理全部 4 行"),
    COMPACT_2(2, "精简 2 行（Wi-Fi + 漫游）", "固定只显示 Wi-Fi 与漫游两行核心出口 IP 与流量"),
    CUSTOM(3, "自由自定义行", "按需自由勾选要显示的行（至少勾选 1 行）");

    companion object {
        fun fromCode(code: Int): WidgetLayoutMode = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

data class WidgetRowPrefs(
    val mode: WidgetLayoutMode = WidgetLayoutMode.AUTO,
    val showHeader: Boolean = true,
    val showWifi: Boolean = true,
    val showCellular: Boolean = true,
    val showProxy: Boolean = true,
)

object DualRouteWidgetPrefs {
    private const val PREF_NAME = "dualroute_widget_prefs"

    fun load(context: Context, appWidgetId: Int): WidgetRowPrefs {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val p = "w_${appWidgetId}_"
        return WidgetRowPrefs(
            mode = WidgetLayoutMode.fromCode(sp.getInt("${p}mode", WidgetLayoutMode.AUTO.code)),
            showHeader = sp.getBoolean("${p}header", true),
            showWifi = sp.getBoolean("${p}wifi", true),
            showCellular = sp.getBoolean("${p}cell", true),
            showProxy = sp.getBoolean("${p}proxy", true),
        )
    }

    fun save(context: Context, appWidgetId: Int, prefs: WidgetRowPrefs) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val p = "w_${appWidgetId}_"
        sp.edit {
            putInt("${p}mode", prefs.mode.code)
            putBoolean("${p}header", prefs.showHeader)
            putBoolean("${p}wifi", prefs.showWifi)
            putBoolean("${p}cell", prefs.showCellular)
            putBoolean("${p}proxy", prefs.showProxy)
        }
    }

    fun delete(context: Context, appWidgetId: Int) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val p = "w_${appWidgetId}_"
        sp.edit {
            remove("${p}mode")
            remove("${p}header")
            remove("${p}wifi")
            remove("${p}cell")
            remove("${p}proxy")
        }
    }
}
