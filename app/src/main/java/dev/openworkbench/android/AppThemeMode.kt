package dev.openworkbench.android

import kotlinx.serialization.Serializable

@Serializable
enum class AppThemeMode(val label: String) {
    SYSTEM("跟随系统"), LIGHT("日间 · 暖白茶绿"), DARK("夜间 · 深海靛蓝");

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }
}
