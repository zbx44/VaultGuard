package com.vaultguard.app.ui.media

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Label
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.vaultguard.app.core.ai.video.VideoIndexStatus
import com.vaultguard.app.core.ai.video.VideoSegment
import com.vaultguard.app.core.ai.video.VideoSegmentIndex
import com.vaultguard.app.core.ai.video.VideoSegmentPrompts
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.IconTile

/** 可选播放倍速：支持 5 倍速，满足快速浏览长视频的需求 */
internal val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 5f)

internal fun formatPlaybackSpeed(speed: Float): String =
    if (speed == speed.toInt().toFloat()) "${speed.toInt()}×" else "${speed}×"

private fun indexSummary(index: VideoSegmentIndex?): String {
    if (index == null) return "尚未建立索引，点击查看或手动建立"
    val total = index.totalFrames.coerceAtLeast(1)
    val done = index.processedFrames.coerceIn(0, total)
    return when (index.status) {
        VideoIndexStatus.QUEUED -> "已排队，等待后台分析（已处理 $done/$total 帧）"
        VideoIndexStatus.RUNNING -> "索引中，已处理 $done/$total 帧"
        VideoIndexStatus.PAUSED -> "已暂停，已处理 $done/$total 帧"
        VideoIndexStatus.COMPLETED -> "已完成 ${index.segments.size} 个时间点描述，点击查看"
        VideoIndexStatus.FAILED -> "识别失败，点击查看详情或重试"
    }
}

private fun tagsSummary(tags: List<String>): String =
    if (tags.isEmpty()) "暂无标签，点击查看或添加" else "标签：${tags.joinToString("、")}"

/**
 * 播放器右下角设置入口：替代 ExoPlayer 默认设置弹窗，提供「查看 AI 分析」与「查看标签」。
 * 播放速度由页面顶部倍速下拉选择，这里不再重复设置。
 */
@Composable
internal fun VideoPlayerSettingsDialog(
    tags: List<String>,
    index: VideoSegmentIndex?,
    onOpenAiAnalysis: () -> Unit,
    onOpenTags: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "播放设置",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                SettingsEntry(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "查看 AI 分析",
                    summary = indexSummary(index),
                    onClick = {
                        onDismiss()
                        onOpenAiAnalysis()
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsEntry(
                    icon = Icons.Rounded.Label,
                    title = "查看标签",
                    summary = tagsSummary(tags),
                    onClick = {
                        onDismiss()
                        onOpenTags()
                    }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }
}

@Composable
private fun SettingsEntry(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    summary: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTile(
            icon = icon,
            size = 40.dp,
            iconSize = 20.dp,
            container = MaterialTheme.colorScheme.primaryContainer,
            tint = MaterialTheme.colorScheme.onPrimaryContainer
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
    }
}

/** 视频标签查看与修改弹窗：可删除已有标签、输入新标签，保存后写回加密媒体索引 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoTagsDialog(
    entryName: String,
    tags: List<String>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val initial = remember(tags) { tags.distinct() }
    var current by remember(tags) { mutableStateOf(initial) }
    var input by remember { mutableStateOf("") }
    val dirty = current != initial

    fun addTag() {
        val clean = input.trim().trim('#', '，', ',', '。').take(MAX_TAG_LENGTH)
        if (clean.isEmpty()) return
        if (current.none { it.equals(clean, ignoreCase = true) }) {
            if (current.size >= MAX_TAGS) return
            current = current + clean
        }
        input = ""
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(
                        icon = Icons.Rounded.Label,
                        size = 40.dp,
                        iconSize = 20.dp,
                        container = MaterialTheme.colorScheme.primaryContainer,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "查看标签",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = entryName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = "AI 分析完成后会自动把画面关键词写入标签；点已有标签即可删除，也可以在下方输入新标签。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (current.isEmpty()) {
                    Text(
                        text = "暂无标签",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        current.forEach { tag ->
                            InputChip(
                                selected = false,
                                onClick = { current = current - tag },
                                label = { Text(text = tag, maxLines = 1) },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "删除标签 $tag",
                                        modifier = Modifier.size(14.dp)
                                    )
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = InputChipDefaults.inputChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                                )
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { value ->
                        input = value.take(MAX_TAG_LENGTH + 4)
                    },
                    singleLine = true,
                    label = { Text("新增标签") },
                    placeholder = { Text("例如：海边、会议、运动") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { addTag() }),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "已选 ${current.size}/$MAX_TAGS 个标签" + if (input.isNotBlank()) " · 点右侧按钮或键盘完成添加" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = { addTag() },
                        enabled = input.isNotBlank() && current.size < MAX_TAGS
                    ) { Text("添加") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(4.dp))
                    TextButton(
                        onClick = {
                            val cleaned = input.trim().trim('#', '，', ',', '。').take(MAX_TAG_LENGTH)
                            val finalTags = if (cleaned.isNotEmpty() &&
                                current.none { it.equals(cleaned, ignoreCase = true) } &&
                                current.size < MAX_TAGS
                            ) current + cleaned else current
                            onSave(finalTags)
                        },
                        enabled = dirty || (input.isNotBlank() && current.size < MAX_TAGS)
                    ) { Text("保存") }
                }
            }
        }
    }
}

private const val MAX_TAGS = 20
private const val MAX_TAG_LENGTH = 20

/**
 * 视频 AI 分析结果浏览：以时间轴卡片展示每 60 秒抽取 1 帧得到的画面描述与标签，
 * 点击任一时间点让播放器 seek 到对应位置；同时可查看进度、暂停/继续、重建与查看建议标签。
 */
@Composable
internal fun VideoAiAnalysisDialog(
    entryName: String,
    videoTags: List<String>,
    index: VideoSegmentIndex?,
    currentMs: Long,
    aiAvailable: Boolean,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onReindex: () -> Unit,
    onSeek: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(
                        icon = Icons.Rounded.AutoAwesome,
                        size = 40.dp,
                        iconSize = 20.dp,
                        container = MaterialTheme.colorScheme.primaryContainer,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "视频 AI 分析",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = entryName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (index == null) {
                    EmptyVideoAnalysis(
                        aiAvailable = aiAvailable,
                        onStart = onStart
                    )
                } else {
                    VideoAnalysisContent(
                        videoTags = videoTags,
                        index = index,
                        currentMs = currentMs,
                        onStart = onStart,
                        onPause = onPause,
                        onReindex = onReindex,
                        onSeek = onSeek
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyVideoAnalysis(aiAvailable: Boolean, onStart: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        IconTile(
            icon = Icons.Rounded.Movie,
            size = 56.dp,
            iconSize = 26.dp,
            container = MaterialTheme.colorScheme.surfaceVariant,
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "还没有视频 AI 分析",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "每 60 秒抽取 1 帧，用本地 AI 识别画面内容与标签，生成可搜索的时间点片段。打开后点击时间点即可跳转到对应画面。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(16.dp))
        AppButton(
            text = if (aiAvailable) "开始 AI 分析" else "AI 当前不可用",
            icon = Icons.Rounded.AutoAwesome,
            enabled = aiAvailable,
            onClick = onStart,
            modifier = Modifier.fillMaxWidth()
        )
        if (!aiAvailable) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "请先在「设置 → 本地 AI 性能自检」完成检测并导入模型文件",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ColumnScope.VideoAnalysisContent(
    videoTags: List<String>,
    index: VideoSegmentIndex,
    currentMs: Long,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onReindex: () -> Unit,
    onSeek: (Long) -> Unit
) {
    val total = index.totalFrames.coerceAtLeast(1)
    val done = index.processedFrames.coerceIn(0, total)
    val intervalSeconds = (index.frameIntervalMs / 1000L).coerceAtLeast(1L)
    val segments = remember(index.segments) { index.segments.sortedBy { it.tMs } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "${index.status.label} · 已处理 $done/$total 帧",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(2.dp))
                val skipped = index.skippedTimes.size
                Text(
                    text = buildString {
                        append("每 $intervalSeconds 秒抽 1 帧 · 共 ${segments.size} 个画面片段")
                        if (skipped > 0) append(" · 跳过 $skipped 帧")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(6.dp))
            when (index.status) {
                VideoIndexStatus.QUEUED, VideoIndexStatus.RUNNING -> {
                    TextButton(onClick = onPause) { Text("暂停") }
                }
                VideoIndexStatus.PAUSED -> {
                    TextButton(onClick = onStart) { Text("继续") }
                }
                VideoIndexStatus.COMPLETED -> {
                    if (segments.isNotEmpty()) {
                        TextButton(onClick = onReindex) { Text("重新分析") }
                    } else {
                        TextButton(onClick = onReindex) { Text("重试") }
                    }
                }
                VideoIndexStatus.FAILED -> {
                    TextButton(onClick = onReindex) { Text("重试") }
                }
            }
        }
        if (index.promptVersion < VideoSegmentPrompts.PROMPT_VERSION && segments.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "画面描述规则已更新，点「重新分析」可按新规则重新生成更完整的描述",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (index.status == VideoIndexStatus.RUNNING || index.status == VideoIndexStatus.QUEUED) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { (done.toFloat() / total).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "后台分析中，可继续播放视频，完成后自动更新",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (index.error.isNotBlank() && index.status == VideoIndexStatus.FAILED) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = index.error,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }

    if (videoTags.isNotEmpty() || index.videoTagSuggestions.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Text(
                text = "视频标签（AI 完成后自动应用，可在播放设置 → 查看标签中修改）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = if (videoTags.isNotEmpty()) videoTags.joinToString("  ") { "#$it" }
                else index.videoTagSuggestions.joinToString("  ") { "#$it" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }

    Spacer(Modifier.height(8.dp))

    if (segments.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Rounded.Movie,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(34.dp)
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (done > 0) "已处理 $done 帧，暂未生成可用的画面描述"
                else "正在等待第一帧分析结果…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    } else {
        LazyColumn(
            modifier = Modifier.weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(segments, key = { it.tMs }) { segment ->
                val active = currentMs >= segment.tMs &&
                    currentMs < segment.tMs + index.frameIntervalMs.coerceAtLeast(1L)
                VideoSegmentRow(
                    segment = segment,
                    active = active,
                    onClick = { onSeek(segment.tMs) }
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "点击任一时间点，播放器会跳转到对应画面",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun VideoSegmentRow(
    segment: VideoSegment,
    active: Boolean,
    onClick: () -> Unit
) {
    val container = if (active) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
    else Color.Transparent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(54.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (active) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant
                    )
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Text(
                    text = formatDuration(segment.tMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (active) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "播放中",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = segment.desc.ifBlank { "（这一帧没有文字描述）" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (segment.tags.isNotEmpty()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = segment.tags.joinToString("  ") { "#$it" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.Rounded.PlayArrow,
            contentDescription = "跳转到这个时间点",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}
