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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.vaultguard.app.BuildConfig
import com.vaultguard.app.core.ai.AiBudget
import com.vaultguard.app.core.ai.LocalLlm
import com.vaultguard.app.core.storage.SettingsStore
import com.vaultguard.app.core.util.PasswordTools
import com.vaultguard.app.ui.VaultUiState
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.AppOutlinedButton
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.common.LocalExternalLaunchNotifier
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
    onVideoAutoIndexChange: (Boolean) -> Unit = {},
    onAiLowRiskAutoConfirmChange: (Boolean) -> Unit = {},
    onChangeMasterPassword: (CharArray, CharArray, (Boolean) -> Unit) -> Unit,
    onShareExport: () -> Unit,
    onExportToUri: (Uri) -> Unit,
    onImport: (Uri, CharArray, (Boolean) -> Unit) -> Unit,
    onImportLlmModels: (List<Uri>) -> Unit,
    onReleaseLlmMemory: () -> Unit,
    onDeleteLlmModels: () -> Unit,
    onRunAiSelfCheck: () -> Unit,
    onOpenAudit: () -> Unit
) {
    val externalNotifier = LocalExternalLaunchNotifier.current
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

    // 一次多选主模型 GGUF 与 mmproj-F16.gguf（按文件名自动区分）
    val llmModelLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) onImportLlmModels(uris) }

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
            StatusRow("当前版本", "v${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）")
            Spacer(Modifier.height(4.dp))
            Text(
                text = "文件存储路径（绝对路径）",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(2.dp))
            SelectionContainer {
                Text(
                    text = state.storagePath.ifBlank { "（尚未获取）" },
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = "以上为加密保险箱、笔记、文件、相册与聊天记录所在的应用私有目录，仅本应用可访问，磁盘上均为密文；长按路径可复制。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "磁盘仅存密文；主密码不存储、不上传、无法找回，请勿遗忘。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        SectionCard("操作记录") {
            Text(
                text = "查看 AI 在保险箱里做过的查询，以及每次确认执行 / 取消操作的审计记录（记录中不含密码等敏感值）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AppOutlinedButton(
                text = "最近操作",
                onClick = onOpenAudit,
                modifier = Modifier.fillMaxWidth()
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

        SectionCard("本地 AI 模型（离线）") {
            Text(
                text = "图片识别、图库查重分析全部在本机完成；应用无网络权限，图片与模型都不会上传。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            StatusRow(
                "模型状态",
                when {
                    state.llmStatus.installed -> "已安装"
                    state.llmStatus.totalBytes > 0 -> "文件不完整"
                    else -> "未安装"
                }
            )
            if (state.llmStatus.totalBytes > 0) {
                StatusRow("占用空间", LocalLlm.fmtMb(state.llmStatus.totalBytes))
            }
            StatusRow("推荐模型", "Qwen3.5-0.8B（Q4_K_M）+ mmproj-F16")
            StatusRow("运行方式", "独立 :llm 进程 · 锁定时释放内存")
            Text(
                text = "把 qwen3.5-0.8b-q4_k_m.gguf 与 mmproj-f16.gguf（或下载的 Qwen3.5-0.8B-Q4_K_M.gguf、mmproj-F16.gguf）放到手机 Download 目录，点下方按钮一次多选两个文件即可导入。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AppButton(
                text = if (state.llmStatus.installed) "更换模型文件" else "导入模型文件（GGUF + mmproj）",
                onClick = {
                    externalNotifier.onLaunch()
                    llmModelLauncher.launch(arrayOf("*/*"))
                },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AppOutlinedButton(
                    text = "释放模型内存",
                    onClick = onReleaseLlmMemory,
                    enabled = !state.busy && state.llmStatus.installed,
                    modifier = Modifier.weight(1f)
                )
                AppOutlinedButton(
                    text = "删除模型",
                    onClick = onDeleteLlmModels,
                    enabled = !state.busy && state.llmStatus.totalBytes > 0,
                    danger = true,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        SectionCard("视频 AI 索引") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "导入后自动建视频索引",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "每 60 秒抽 1 帧，在后台用本地模型逐帧识别，生成加密片段索引用于自然语言找视频；" +
                            "仅高/中档位自动排队，低档或不可用默认不自动，可在「加密视频」中手动点「建索引」。索引只是缓存，不直接改视频正式标签。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = state.videoAutoIndex,
                    onCheckedChange = onVideoAutoIndexChange
                )
            }
        }

        SectionCard("AI 写操作确认") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "低风险写操作不再确认",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "开启后，AI 给图片/视频打标签、加入相册、给文件改名时会直接执行，不再弹确认卡，" +
                            "并在操作记录中标记为「免确认自动执行」（auto_approve）。" +
                            "删除、新建/修改笔记、移动文件、新增个人信息仍然必须确认。默认关闭。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = state.aiLowRiskAutoConfirm,
                    onCheckedChange = onAiLowRiskAutoConfirmChange
                )
            }
        }

        SectionCard("本地 AI 性能自检") {
            val profile = state.aiProfile
            val budget = profile?.budget ?: AiBudget.UNAVAILABLE
            val statusText = when {
                state.aiChecking -> "检测中…"
                profile != null -> profile.tier.label
                state.llmStatus.installed -> "未检测"
                else -> "不可用"
            }
            Text(
                text = "自动测一次本地模型的推理能力，展示生成速度、首 token 延迟、内存余量与模型版本；" +
                    "结果映射为 高/中/低/不可用 4 档执行预算（maxTokens、超时、重试次数、few-shot 数量、降级策略），" +
                    "加密保存并按设备与模型版本失效。不可用时 ActionPlanner 走规则兜底并关闭 AI 入口。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            StatusRow("本地 AI 状态", statusText)
            if (state.aiChecking) {
                StatusRow("检测进度", state.aiCheckProgress ?: "正在检测…")
            }
            StatusRow(
                "模型版本",
                profile?.modelLabel ?: if (state.llmStatus.installed) LocalLlm.MODEL_LABEL else "未安装"
            )
            StatusRow(
                "生成速度",
                profile?.let {
                    if (it.tokensPerSecond > 0.0) String.format(Locale.US, "%.1f token/s", it.tokensPerSecond) else "—"
                } ?: "—"
            )
            StatusRow(
                "首 token 延迟",
                profile?.let { if (it.firstTokenMs > 0L) "${it.firstTokenMs} ms" else "—" } ?: "—"
            )
            StatusRow(
                "内存余量",
                profile?.let {
                    if (it.totalMemBytes > 0L) {
                        "${LocalLlm.fmtMb(it.availableMemBytes)} 可用 / 共 ${LocalLlm.fmtMb(it.totalMemBytes)}"
                    } else "—"
                } ?: "—"
            )
            StatusRow(
                "上次检测时间",
                profile?.let { if (it.checkedAt > 0L) formatCheckTime(it.checkedAt) else "尚未检测" } ?: "尚未检测"
            )
            if (profile != null && profile.error.isNotBlank()) {
                Text(
                    text = "检测说明：${profile.error}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                text = "当前执行预算（${budget.tier.label}档）",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (budget.available) {
                StatusRow(
                    "maxTokens / 超时",
                    "${budget.maxTokens} · ${budget.timeoutMs / 1000} 秒"
                )
                StatusRow(
                    "重试 / few-shot",
                    "${budget.retries} 次重试 · ${budget.fewShotCount} 条示例"
                )
            } else {
                Text(
                    text = "预算：AI 入口关闭（ActionPlanner 直接走规则兜底）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "降级策略：${budget.degradation.label}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AppButton(
                text = if (state.aiChecking) "正在检测…" else "重新检测",
                onClick = onRunAiSelfCheck,
                enabled = !state.aiChecking && state.llmStatus.installed && !state.busy,
                modifier = Modifier.fillMaxWidth()
            )
            if (!state.llmStatus.installed) {
                Text(
                    text = "导入本地模型文件后将自动检测一次。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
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
                        externalNotifier.onLaunch()
                        exportLauncher.launch("siyu-$stamp.vault")
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            AppOutlinedButton(
                text = "导入加密备份（将覆盖当前保险箱）",
                onClick = {
                    externalNotifier.onLaunch()
                    importLauncher.launch(arrayOf("*/*"))
                },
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

private fun formatCheckTime(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(millis))

@Composable
private fun StatusRow(label: String, value: String) {    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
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
