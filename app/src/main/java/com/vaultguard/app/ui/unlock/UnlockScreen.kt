package com.vaultguard.app.ui.unlock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.util.PasswordTools
import com.vaultguard.app.ui.common.PasswordStrengthBar
import com.vaultguard.app.ui.common.VaultTextField
import kotlinx.coroutines.delay

@Composable
fun UnlockScreen(
    isSetup: Boolean,
    busy: Boolean,
    biometricEnabled: Boolean,
    biometricSupported: Boolean,
    lockedOutUntil: Long,
    onCreate: (CharArray) -> Unit,
    onUnlock: (CharArray) -> Unit,
    onBiometric: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(lockedOutUntil) {
        while (lockedOutUntil > System.currentTimeMillis()) {
            now = System.currentTimeMillis()
            delay(500L)
        }
        now = System.currentTimeMillis()
    }

    val remainingSeconds = ((lockedOutUntil - now + 999) / 1000).coerceAtLeast(0L)
    val isLockedOut = remainingSeconds > 0
    val assessment = remember(password) { PasswordTools.assessMasterPassword(password) }
    val canSubmit = !busy && !isLockedOut && password.isNotEmpty() &&
        (!isSetup || (assessment.level != PasswordTools.Strength.WEAK && password == confirm))

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(64.dp)
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (isSetup) "创建主密码" else "私语",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (isSetup)
                "主密码是唯一钥匙，不会保存在手机上，也无法找回。请务必记牢。"
            else "输入主密码以解密本地保险箱",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(Modifier.padding(20.dp)) {
                VaultTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = if (isSetup) "设置主密码（至少 12 位）" else "主密码",
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next
                    ),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "显示或隐藏密码"
                            )
                        }
                    }
                )
                if (isSetup && password.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    PasswordStrengthBar(assessment)
                    Spacer(Modifier.height(12.dp))
                    VaultTextField(
                        value = confirm,
                        onValueChange = { confirm = it },
                        label = "再次输入主密码",
                        isError = confirm.isNotEmpty() && confirm != password,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = {
                            if (canSubmit) {
                                val chars = password.toCharArray()
                                password = ""
                                confirm = ""
                                onCreate(chars)
                            }
                        })
                    )
                }
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = {
                        val chars = password.toCharArray()
                        password = ""
                        confirm = ""
                        if (isSetup) onCreate(chars) else onUnlock(chars)
                    },
                    enabled = canSubmit,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        when {
                            busy -> "正在派生密钥…"
                            isLockedOut -> "已锁定，请 $remainingSeconds 秒后重试"
                            isSetup -> "创建加密保险箱"
                            else -> "解锁"
                        }
                    )
                }
                if (!isSetup && biometricEnabled && biometricSupported && !isLockedOut) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onBiometric,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Fingerprint, contentDescription = null)
                        Text("  指纹快捷解锁", modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = "所有条目均使用 AES-256-GCM 加密，密钥由主密码派生。\n" +
                "即使手机遗失或被人拆机读取存储，没有主密码也无法解密。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}
