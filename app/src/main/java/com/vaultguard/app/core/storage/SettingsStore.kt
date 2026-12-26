package com.vaultguard.app.core.storage

import android.content.Context

/** 只保存非敏感偏好；绝不保存主密码、VMK 或任何明文条目 */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("vaultguard_prefs", Context.MODE_PRIVATE)

    var autoLockSeconds: Int
        get() = prefs.getInt(KEY_AUTO_LOCK, 60)
        set(value) = prefs.edit().putInt(KEY_AUTO_LOCK, value).apply()

    var clipboardClearSeconds: Int
        get() = prefs.getInt(KEY_CLIPBOARD, 30)
        set(value) = prefs.edit().putInt(KEY_CLIPBOARD, value).apply()

    companion object {
        private const val KEY_AUTO_LOCK = "auto_lock_seconds"
        private const val KEY_CLIPBOARD = "clipboard_clear_seconds"
        val AUTO_LOCK_OPTIONS = listOf(0, 30, 60, 300, 900)
        val CLIPBOARD_OPTIONS = listOf(15, 30, 60, 0)
    }
}
