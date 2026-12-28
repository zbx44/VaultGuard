package com.vaultguard.app.ui.common

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 启动系统选择器 / 相机 / 文件选择等外部界面之前调用。
 * 宿主据此豁免一次「回到前台立即锁定」，避免选完照片/文件夹返回时被锁屏打断；
 * 仅在外部界面返回的那一次前台切换生效，且超过豁免时限后仍会正常锁定。
 */
fun interface ExternalLaunchNotifier {
    fun onLaunch()
}

val LocalExternalLaunchNotifier = staticCompositionLocalOf { ExternalLaunchNotifier { } }
