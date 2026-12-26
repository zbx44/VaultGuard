package com.vaultguard.app.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.storage.SettingsStore
import com.vaultguard.app.core.util.PasswordTools
import com.vaultguard.app.ui.BiometricTier
import com.vaultguard.app.ui.VaultUiState
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.AppOutlinedButton
import com.vaultguard.app.ui.common.AppSwitch
import com.vaultguard.app.ui.common.ConfirmDialog
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.common.PasswordStrengthBar
import com.vaultguard.app.ui.common.SectionCard
import com.vaultguard.app.ui.common.VaultTextField
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    state: VaultUiState,
    onEnableBiometric: () -> Unit,
    onDisableBiometric: () -> Unit,
    onAutoLockChange: (Int) -> Unit,
    onClipboardChange: (Int) -> Unit,
    onChangeMasterPassword: (CharArray, CharArray, (Boolean) -> Unit) -> Unit,
    onShareExport: () -> Unit,
    onExportToUri: (Uri) -> Unit,
    onImport: (Uri, CharArray, (Boolean) -> Unit) -> Unit
) {
    var oldPwd by remember { mutableStateOf("") }
    var newPwd by remember { mutableStateOf("") }
    var confirmPwd by remember { mutableStateOf("") }
    var showDisableBioConfirm by remember { mutableStateOf(false) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var importPwd by remember { mutableStateOf("") }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) onExportToUri(uri) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) { pendingImportUri = uri; importPwd = "" } }

    val assessment = remember(newPwd) { PasswordTools.assessMasterPassword(newPwd) }
    val canChangePwd = oldPwd.isNotEmpty() && newPwd.length >= 12 &&
        assessment.level != PasswordTools.Strength.WEAK && newPwd == confirmPwd

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard("安全状态") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(
                    icon = Icons.Rounded.Shield,
                    size = 40.dp,
                    iconSize = 20.dp,
                    shape = RoundedCornerShape(12.dp),
                    container = MaterialTheme.colorScheme.tertiaryContainer,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "保险箱数据已加密",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "PBKDF2-HMAC-SHA256（60 万次）+ AES-256-GCM",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            StatusRow("已加密条目", "${state.items.size} 条")
            StatusRow("加密图片", "${state.mediaEntries.size} 张")
            StatusRow(
                label = "生物识别密钥",
                value = if (state.biometricHardwareBacked) "Keystore 硬件保护" else "Keystore 保护"
            )
            Text(
                text = "磁盘仅存密文；主密码不存储、不上传、无法找回，请勿遗忘。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        SectionCard("指纹快捷解锁") {
            Text(
                text = "手机中已录入的任意一枚指纹均可解锁；根信任仍是主密码。新增或删除指纹、换机、重装系统后需重新用主密码开启。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "启用指纹快捷解锁",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                AppSwitch(
                    checked = state.biometricEnabled,
                    enabled = state.biometricSupported,
                    onCheckedChange = { checked ->
                        if (checked) onEnableBiometric() else showDisableBioConfirm = true
                    }
                )
            }
            Text(
                text = when (state.biometricTier) {
                    BiometricTier.STRONG -> "指纹能力：强生物识别（优先使用硬件绑定认证）"
                    BiometricTier.WEAK -> "指纹能力：普通指纹（使用兼容认证，支持多指纹）"
                    BiometricTier.NONE -> "当前设备无可用指纹，请使用主密码"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (state.biometricEnabled && state.biometricCompatMode) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = "当前为兼容模式：该机型在系统认证后仍拒绝硬件绑定密钥的使用，" +
                            "因此每次打开仍需指纹验证，VMK 副本由设备安全区（Keystore）不可导出的密钥加密保存。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }

        SectionCard("自动锁定与剪贴板") {
            Text(
                text = "切到后台或锁屏后自动锁定",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            ChipRow(
                options = SettingsStore.AUTO_LOCK_OPTIONS,
                selected = state.autoLockSeconds,
                label = { if (it == 0) "立即" else "$it 秒" },
                onSelect = onAutoLockChange
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "复制密码后自动清空剪贴板",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            ChipRow(
                options = SettingsStore.CLIPBOARD_OPTIONS,
                selected = state.clipboardClearSeconds,
                label = { if (it == 0) "不自动清空" else "$it 秒" },
                onSelect = onClipboardChange
            )
        }

        SectionCard("修改主密码") {
            Text(
                text = "修改主密码只重新封装密钥，所有条目密文无需重新加密，指纹快捷解锁仍然有效。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            VaultTextField(
                value = oldPwd,
                onValueChange = { oldPwd = it },
                label = "当前主密码",
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next)
            )
            VaultTextField(
                value = newPwd,
                onValueChange = { newPwd = it },
                label = "新主密码（至少 12 位）",
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next)
            )
            if (newPwd.isNotEmpty()) PasswordStrengthBar(assessment)
            VaultTextField(
                value = confirmPwd,
                onValueChange = { confirmPwd = it },
                label = "再次输入新主密码",
                isError = confirmPwd.isNotEmpty() && confirmPwd != newPwd,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done)
            )
            AppButton(
                text = "确认修改主密码",
                onClick = {
                    val oldChars = oldPwd.toCharArray()
                    val newChars = newPwd.toCharArray()
                    oldPwd = ""
                    newPwd = ""
                    confirmPwd = ""
                    onChangeMasterPassword(oldChars, newChars) {}
                },
                enabled = canChangePwd && !state.busy,
                modifier = Modifier.fillMaxWidth()
            )
        }

        SectionCard("加密备份与迁移") {
            Text(
                text = "导出的 .vault 文件同样是全密文，换机后输入原主密码即可导入；请妥善保管备份文件。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AppOutlinedButton(
                    text = "分享导出",
                    onClick = onShareExport,
                    modifier = Modifier.weight(1f)
                )
                AppOutlinedButton(
                    text = "保存到文件",
                    onClick = {
                        val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
                        exportLauncher.launch("siyu-$stamp.vault")
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            AppOutlinedButton(
                text = "导入加密备份（将覆盖当前保险箱）",
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(12.dp))
    }

    if (showDisableBioConfirm) {
        ConfirmDialog(
            title = "关闭指纹快捷解锁？",
            message = "关闭后仅能使用主密码打开保险箱，并会删除本机 Keystore 中的指纹包装密钥。",
            confirmText = "关闭",
            danger = true,
            onConfirm = { showDisableBioConfirm = false; onDisableBiometric() },
            onDismiss = { showDisableBioConfirm = false }
        )
    }

    pendingImportUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingImportUri = null },
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("导入加密备份", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column {
                    Text(
                        text = "请输入该备份文件对应的主密码。导入会覆盖当前保险箱内容。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    VaultTextField(
                        value = importPwd,
                        onValueChange = { importPwd = it },
                        label = "备份文件主密码",
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                }
            },
            confirmButton = {
                AppButton(
                    text = "验证并导入",
                    enabled = importPwd.isNotEmpty(),
                    onClick = {
                        val chars = importPwd.toCharArray()
                        importPwd = ""
                        pendingImportUri = null
                        onImport(uri, chars) {}
                    }
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingImportUri = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun ChipRow(
    options: List<Int>,
    selected: Int,
    label: (Int) -> String,
    onSelect: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        options.forEach { value ->
            FilterChip(
                selected = selected == value,
                onClick = { onSelect(value) },
                label = { Text(label(value)) },
                shape = RoundedCornerShape(10.dp),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                )
            )
        }
    }
}
