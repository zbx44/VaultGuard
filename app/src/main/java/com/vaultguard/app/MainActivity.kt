package com.vaultguard.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.vaultguard.app.ui.VaultApp
import com.vaultguard.app.ui.VaultViewModel
import com.vaultguard.app.ui.theme.VaultGuardTheme

class MainActivity : FragmentActivity() {
    private val viewModel: VaultViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 禁止截屏、录屏与最近任务预览中出现明文
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) = viewModel.onAppBackground()
            override fun onStart(owner: LifecycleOwner) = viewModel.onAppForeground()
        })
        setContent {
            VaultGuardTheme {
                VaultApp(viewModel = viewModel, activity = this)
            }
        }
    }
}
