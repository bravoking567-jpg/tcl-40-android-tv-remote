package com.tclremote.app.protocol

import android.content.Context

data class ShortcutConfig(
    val id: String,
    val label: String,
    val defaultLink: String
)

class RemotePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("tcl_remote_prefs", Context.MODE_PRIVATE)

    var lastTvHost: String?
        get() = prefs.getString(KEY_LAST_HOST, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_LAST_HOST, value).apply()

    var lastTvName: String?
        get() = prefs.getString(KEY_LAST_NAME, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_LAST_NAME, value).apply()

    var isPaired: Boolean
        get() = prefs.getBoolean(KEY_IS_PAIRED, false)
        set(value) = prefs.edit().putBoolean(KEY_IS_PAIRED, value).apply()

    var hapticsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTICS, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTICS, value).apply()

    var isTouchpadMode: Boolean
        get() = prefs.getBoolean(KEY_TOUCHPAD_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_TOUCHPAD_MODE, value).apply()

    fun getShortcutLink(shortcut: ShortcutConfig): String {
        return prefs.getString("shortcut_${shortcut.id}", null)
            ?.takeIf { it.isNotBlank() }
            ?: shortcut.defaultLink
    }

    fun setShortcutLink(shortcut: ShortcutConfig, link: String) {
        prefs.edit().putString("shortcut_${shortcut.id}", link.trim()).apply()
    }

    fun saveTv(host: String, name: String, paired: Boolean) {
        prefs.edit()
            .putString(KEY_LAST_HOST, host.trim())
            .putString(KEY_LAST_NAME, name.trim().ifEmpty { host.trim() })
            .putBoolean(KEY_IS_PAIRED, paired)
            .apply()
    }

    fun clearPairing() {
        prefs.edit().putBoolean(KEY_IS_PAIRED, false).apply()
    }

    companion object {
        private const val KEY_LAST_HOST = "last_tv_host"
        private const val KEY_LAST_NAME = "last_tv_name"
        private const val KEY_IS_PAIRED = "is_paired"
        private const val KEY_HAPTICS = "haptics_enabled"
        private const val KEY_TOUCHPAD_MODE = "touchpad_mode"

        val SHORTCUT_NETFLIX = ShortcutConfig("netflix", "Netflix", TvKeyCodes.DEFAULT_NETFLIX_LINK)
        val SHORTCUT_PRIME = ShortcutConfig("prime", "Prime Video", TvKeyCodes.DEFAULT_PRIME_LINK)
        val SHORTCUT_GUARD = ShortcutConfig("guard", "Safety Guard", TvKeyCodes.DEFAULT_GUARD_LINK)
        val SHORTCUT_MEDIA = ShortcutConfig("media", "Media Center", TvKeyCodes.DEFAULT_MEDIA_LINK)
        val SHORTCUT_YOUTUBE = ShortcutConfig("youtube", "YouTube", TvKeyCodes.DEFAULT_YOUTUBE_LINK)
        val SHORTCUT_TCL_CHANNEL = ShortcutConfig("tcl_channel", "TCL Channel", TvKeyCodes.DEFAULT_TCL_CHANNEL_LINK)
    }
}
