package com.vaultguard.app.ui.unlock

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vaultguard.app.BuildConfig
import com.vaultguard.app.core.crypto.UnlockPolicy
import com.vaultguard.app.core.util.PasswordTools
import com.vaultguard.app.ui.common.StrengthTrack
import com.vaultguard.app.ui.theme.BrandColors
import kotlinx.coroutines.delay

private val DarkError = Color(0xFFFFB4AB)
private val OnDarkMuted = Color.White.copy(alpha = 0.68f)

/**
 * 解锁 / 初始化页：深墨蓝渐变 + 暖金点缀，像一只安静的保险箱门牌。
 * 仅在解锁界面使用深色底，其余页面跟随浅色纸张主题，形成「门里门外」的层次。
 */
@Composable
fun UnlockScreen(
    isSetup: Boolean,
    busy: Boolean,
    lockedOutUntil: Long,
    failedAttempts: Int = 0,
    onCreate: (CharArray) -> Unit,
    onUnlock: (CharArray) -> Unit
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
        (!isSetup || (PasswordTools.isAcceptableMasterPassword(password) && password == confirm))

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(BrandColors.InkDeep, BrandColors.InkMid, BrandColors.InkDeep)
                )
            )
    ) {
        // 顶部暖金光晕，避免纯色渐变的生硬感
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = (-150).dp)
                .size(340.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(BrandColors.Gold.copy(alpha = 0.16f), Color.Transparent)
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(Color.White.copy(alpha = 0.06f))
                    .border(1.dp, BrandColors.Gold.copy(alpha = 0.34f), RoundedCornerShape(26.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = BrandColors.Gold,
                    modifier = Modifier.size(38.dp)
                )
            }
            Spacer(Modifier.height(22.dp))
            Text(
                text = "私语",
                style = MaterialTheme.typography.headlineMedium.copy(letterSpacing = 8.sp),
                color = Color.White
            )
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .width(36.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(BrandColors.Gold)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = if (isSetup) "设置你的主密码，开启只属于你的保险箱"
                else "输入主密码，打开本机加密保险箱",
                style = MaterialTheme.typography.bodyMedium,
                color = OnDarkMuted,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "版本 v${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.54f),
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(24.dp))

            // 玻璃质感表单卡片
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.White.copy(alpha = 0.055f))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(24.dp))
                    .padding(20.dp)
            ) {
                DarkField(
                    value = password,
                    onValueChange = { password = it },
                    label = if (isSetup) "设置主密码（至少 6 位）" else "主密码",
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
                    Spacer(Modifier.height(14.dp))
                    DarkStrength(assessment)
                    Spacer(Modifier.height(14.dp))
                    DarkField(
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BrandColors.Gold,
                        contentColor = BrandColors.InkOnGold,
                        disabledContainerColor = Color.White.copy(alpha = 0.10f),
                        disabledContentColor = Color.White.copy(alpha = 0.38f)
                    )
                ) {
                    Text(
                        text = when {
                            busy -> "正在派生密钥…"
                            isLockedOut -> "已锁定，请 $remainingSeconds 秒后重试"
                            isSetup -> "创建加密保险箱"
                            else -> "解锁"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.sp
                    )
                }
                if (!isSetup) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = unlockPolicyHint(failedAttempts),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (failedAttempts > 0) DarkError.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.52f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.42f),
                    modifier = Modifier.size(12.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "AES-256-GCM 本地加密 · 不申请网络权限 · 主密码不存储",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.48f),
                    textAlign = TextAlign.Center
                )
            }
            if (isSetup) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "主密码是唯一钥匙，忘记将无法找回，请离线记牢。",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.56f),
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun DarkField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingIcon: @Composable (() -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        isError = isError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        trailingIcon = trailingIcon,
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            errorTextColor = DarkError,
            focusedContainerColor = Color.White.copy(alpha = 0.05f),
            unfocusedContainerColor = Color.White.copy(alpha = 0.035f),
            errorContainerColor = Color.White.copy(alpha = 0.035f),
            cursorColor = BrandColors.Gold,
            focusedBorderColor = BrandColors.Gold,
            unfocusedBorderColor = Color.White.copy(alpha = 0.20f),
            errorBorderColor = DarkError.copy(alpha = 0.8f),
            focusedLabelColor = BrandColors.Gold,
            unfocusedLabelColor = Color.White.copy(alpha = 0.62f),
            errorLabelColor = DarkError,
            focusedTrailingIconColor = Color.White.copy(alpha = 0.85f),
            unfocusedTrailingIconColor = Color.White.copy(alpha = 0.65f),
            errorTrailingIconColor = DarkError
        )
    )
}

/** 解锁页的错误策略提示：告知各次输错的锁定/清空规则与剩余机会 */
private fun unlockPolicyHint(failedAttempts: Int): String {
    val rules = "连续输错 ${UnlockPolicy.MAX_FAILED_ATTEMPTS} 次将清空全部数据：" +
        "第 2 次锁 30 秒，第 3 次锁 1 分钟，第 4 次锁 2 分钟"
    if (failedAttempts <= 0) return rules
    val remaining = UnlockPolicy.remainingAttempts(failedAttempts)
    return "已连续输错 $failedAttempts 次，再错 $remaining 次将清空全部数据并重置应用\n$rules"
}

@Composable
private fun DarkStrength(assessment: PasswordTools.StrengthAssessment) {
    val progress = when (assessment.level) {
        PasswordTools.Strength.WEAK -> 0.34f
        PasswordTools.Strength.MEDIUM -> 0.66f
        PasswordTools.Strength.STRONG -> 1f
    }
    val color = when (assessment.level) {
        PasswordTools.Strength.WEAK -> Color(0xFFFF8A80)
        PasswordTools.Strength.MEDIUM -> Color(0xFFE8B15C)
        PasswordTools.Strength.STRONG -> Color(0xFF7FD1AE)
    }
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = "强度：${assessment.level.label}",
            style = MaterialTheme.typography.labelMedium,
            color = color
        )
        Spacer(Modifier.height(6.dp))
        StrengthTrack(progress = progress, color = color)
        if (assessment.hint.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = assessment.hint,
                style = MaterialTheme.typography.bodySmall,
                color = OnDarkMuted
            )
        }
    }
}
