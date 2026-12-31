package com.vaultguard.app.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 笔记 / 可读文件的「AI 摘要与标签」卡片（v1.16）：
 * - 展示本地模型生成的摘要与自动标签；未生成时给出说明；
 * - 右上角按钮触发生成 / 重新生成（生成期间由全局进度遮罩提示，按钮同步禁用）；
 * - [blockedReason] 非空时禁用按钮并显示原因（例如笔记有未保存的修改、正文为空）。
 */
@Composable
fun AiDigestCard(
    summary: String,
    tags: List<String>,
    busy: Boolean,
    canGenerate: Boolean,
    onGenerate: () -> Unit,
    modifier: Modifier = Modifier,
    blockedReason: String? = null,
    emptyHint: String = "还没有生成。点「生成」让本地模型阅读内容，自动写出摘要和标签。"
) {
    val hasDigest = summary.isNotBlank() || tags.isNotEmpty()
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(
                    icon = Icons.Rounded.AutoAwesome,
                    size = 34.dp,
                    iconSize = 18.dp,
                    container = MaterialTheme.colorScheme.tertiaryContainer,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "AI 摘要与标签",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "本地模型生成 · 加密保存 · 不上传",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = onGenerate, enabled = !busy && canGenerate) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (hasDigest) "重新生成" else "生成")
                }
            }
            if (summary.isNotBlank()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (tags.isNotEmpty()) {
                Text(
                    text = "自动标签",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AiTagChips(tags = tags, aiPrefix = false)
            }
            if (!hasDigest) {
                Text(
                    text = emptyHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (blockedReason != null) {
                Text(
                    text = blockedReason,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * AI 自动标签胶囊（横向滚动）：列表 / 聊天卡片里用 "AI·标签" 与用户手写标签区分；
 * 已经标有「自动标签」标题的卡片内可关掉前缀（传 aiPrefix = false 显示 "#标签"）。
 */
@Composable
fun AiTagChips(
    tags: List<String>,
    modifier: Modifier = Modifier,
    aiPrefix: Boolean = true
) {
    if (tags.isEmpty()) return
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        tags.forEach { tag ->
            PillBadge(
                text = if (aiPrefix) "AI·$tag" else "#$tag",
                container = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer
            )
        }
    }
}
