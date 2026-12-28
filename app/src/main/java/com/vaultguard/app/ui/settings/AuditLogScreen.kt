package com.vaultguard.app.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.ai.tools.AuditActor
import com.vaultguard.app.core.ai.tools.AuditEntry
import com.vaultguard.app.ui.common.AppOutlinedButton
import com.vaultguard.app.ui.common.ConfirmDialog
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.common.PillBadge
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 设置 → 最近操作：展示 AI 工具调用与人工确认/取消的审计记录（不含任何密码等敏感值） */
@Composable
fun AuditLogScreen(
    entries: List<AuditEntry>,
    onClear: () -> Unit
) {
    var pendingClear by remember { mutableStateOf(false) }
    val time = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA) }

    Column(Modifier.fillMaxSize()) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(
                        icon = Icons.Rounded.History,
                        size = 44.dp,
                        iconSize = 22.dp,
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "最近操作",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "AI 查询、确认执行与取消的审计记录 · 不含密码等敏感值",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    PillBadge(text = "${entries.size} 条")
                }
                AppOutlinedButton(
                    text = "清空操作记录",
                    onClick = { pendingClear = true },
                    enabled = entries.isNotEmpty(),
                    danger = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (entries.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "还没有操作记录",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "在聊天页查询账号、生成的确认卡以及确认/取消操作都会记录在这里。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(entries, key = { "${it.timestamp}-${it.tool}-${it.action}-${it.confirmationId.orEmpty()}-${it.result}" }) { entry ->
                    AuditRow(entry = entry, time = time.format(Date(entry.timestamp)))
                }
            }
        }
    }

    if (pendingClear) {
        ConfirmDialog(
            title = "清空操作记录？",
            message = "会删除本机保存的全部审计记录，无法恢复。",
            confirmText = "清空",
            danger = true,
            onConfirm = {
                pendingClear = false
                onClear()
            },
            onDismiss = { pendingClear = false }
        )
    }
}

@Composable
private fun AuditRow(entry: AuditEntry, time: String) {
    val ok = entry.result == "ok"
    val rejected = entry.result.startsWith("invalid:") || entry.result.startsWith("error:") ||
        entry.result == "expired" || entry.result == "cancelled" || entry.result == "pending_confirm"
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = when (entry.actor) {
                        AuditActor.AI -> "AI"
                        AuditActor.MANUAL -> "我"
                        AuditActor.SYSTEM -> "系统"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${entry.tool} / ${entry.action}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = time,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "结果：${entry.result}",
                style = MaterialTheme.typography.bodySmall,
                color = when {
                    ok -> MaterialTheme.colorScheme.tertiary
                    rejected -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            if (entry.argsSummary.isNotBlank() && entry.argsSummary != "-") {
                Text(
                    text = "参数：${entry.argsSummary}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (entry.objectIds.isNotEmpty()) {
                Text(
                    text = "对象：${entry.objectIds.joinToString("、")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
