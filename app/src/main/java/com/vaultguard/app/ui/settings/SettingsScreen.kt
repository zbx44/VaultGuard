package com.vaultguard.app.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.storage.SettingsStore
import com.vaultguard.app.core.util.PasswordTools
import com.vaultguard.app.ui.VaultUiState
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.AppOutlinedButton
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
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var importPwd by remember { mutableStateOf("") }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) onExportToUri(uri) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) { pendingImportUri = uri; importPwd = "" } }

    val assessment = remember(newPwd) { PasswordTools.assessMasterPassword(newPwd) }
    val canChangePwd = oldPwd.isNotEmpty() &&
        PasswordTools.isAcceptableMasterPassword(newPwd) && newPwd == confirmPwd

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
            StatusRow("加密视频", "${state.videoEntries.size} 个")
            StatusRow("解锁方式", "仅主密码")
            Text(
                text = "磁盘仅存密文；主密码不存储、不上传、无法找回，请勿遗忘。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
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
                text = "修改主密码只重新封装密钥，所有条目、图片与视频密文无需重新加密。",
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
                label = "新主密码（至少 6 位）",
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
                text = "导出的 .vault 文件同样是全密文（含加密图片与视频），换机后输入原主密码即可导入；请妥善保管备份文件。",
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
