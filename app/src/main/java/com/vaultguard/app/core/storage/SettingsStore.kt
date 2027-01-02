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

    /** 导入视频后是否自动排队建立视频 AI 索引（低端/不可用档位不会自动索引，始终可手动建索引） */
    var videoAutoIndex: Boolean
        get() = prefs.getBoolean(KEY_VIDEO_AUTO_INDEX, true)
        set(value) = prefs.edit().putBoolean(KEY_VIDEO_AUTO_INDEX, value).apply()

    /** 相册查看照片时是否上下滑动切换（默认开启；关闭后为左右滑动），在「相册设置」中修改 */
    var photoVerticalSwipe: Boolean
        get() = prefs.getBoolean(KEY_PHOTO_VERTICAL_SWIPE, true)
        set(value) = prefs.edit().putBoolean(KEY_PHOTO_VERTICAL_SWIPE, value).apply()

    /**
     * AI 低风险写操作是否免确认直接执行（默认关闭；v1.14.0）。
     * 仅风险等级为 LOW 的写工具（打标签 / 加相册 / 文件改名）且由 AI 发起时生效，删除、新建、移动、修改等仍强制确认。
     */
    var aiLowRiskAutoConfirm: Boolean
        get() = prefs.getBoolean(KEY_AI_LOW_RISK_AUTO_CONFIRM, false)
        set(value) = prefs.edit().putBoolean(KEY_AI_LOW_RISK_AUTO_CONFIRM, value).apply()

    /** 连续输错 5 次清空并初始化应用时，一并清空本地偏好，恢复默认值 */
    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val KEY_AUTO_LOCK = "auto_lock_seconds"
        private const val KEY_CLIPBOARD = "clipboard_clear_seconds"
        private const val KEY_VIDEO_AUTO_INDEX = "video_auto_index"
        private const val KEY_PHOTO_VERTICAL_SWIPE = "photo_vertical_swipe"
        private const val KEY_AI_LOW_RISK_AUTO_CONFIRM = "ai_low_risk_auto_confirm"
        val AUTO_LOCK_OPTIONS = listOf(0, 30, 60, 300, 900)
        val CLIPBOARD_OPTIONS = listOf(15, 30, 60, 0)
    }
}
