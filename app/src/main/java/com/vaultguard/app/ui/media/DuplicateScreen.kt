package com.vaultguard.app.ui.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.ai.LocalLlm
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.storage.DuplicateGroup
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.IconTile

/**
 * 加密相册重复检查结果页：
 * - 每组内第一张默认保留，其余默认勾选为「待删除」；
 * - 每组至少保留 1 张（全部勾选时禁用删除按钮并提示）；
 * - 删除后由 ViewModel 自动重新扫描。
 */
@Composable
fun DuplicateScreen(
    groups: List<DuplicateGroup>,
    busy: Boolean,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    onDeleteSelected: (List<String>) -> Unit
) {
    // 当前勾选待删除的图片 ID；分组变化（删除后重扫）时重置选择
    val selected = remember(groups) {
        mutableStateMapOf<String, Boolean>().apply {
            groups.forEach { g -> g.entries.drop(1).forEach { e -> put(e.id, true) } }
        }
    }
    val selectedIds = selected.filterValues { it }.keys.toList()
    val fullySelectedGroup = groups.firstOrNull { g -> g.entries.isNotEmpty() && g.entries.all { selected[it.id] == true } }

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
                        icon = Icons.Rounded.ContentCopy,
                        size = 44.dp,
                        iconSize = 22.dp,
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "重复图片检查",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (groups.isEmpty()) "SHA-256 完全相同 + 感知哈希近似比对" else "共 ${groups.size} 组，已勾选 ${selectedIds.size} 张待删除",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (groups.isNotEmpty()) {
                    Text(
                        text = "「完全相同」= SHA-256 一致；「相似」= 画面近似（裁剪/压缩/尺寸变化也能查出，差异值越小越像）。每组默认保留第一张，其余标记为待删除；每组至少保留 1 张。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (fullySelectedGroup != null) {
                        Text(
                            text = "有一组图片全部被勾选：请至少取消其中 1 张的删除标记。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    AppButton(
                        text = if (selectedIds.isEmpty()) "未勾选待删除图片" else "删除所选 ${selectedIds.size} 张（不可恢复）",
                        onClick = { onDeleteSelected(selectedIds) },
                        enabled = !busy && selectedIds.isNotEmpty() && fullySelectedGroup == null,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        when {
            groups.isEmpty() -> Column(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                if (busy) {
                    CircularProgressIndicator(strokeWidth = 3.dp)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "正在扫描相册图片…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = "未发现重复或相似的图片",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "所有加密相册图片都各不相同（每条指纹均已随索引加密保存）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            else -> LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(groups, key = { g -> g.entries.joinToString("|") { it.id } }) { group ->
                    DuplicateGroupCard(
                        group = group,
                        selected = selected,
                        loadThumbnail = loadThumbnail,
                        onToggle = { id -> selected[id] = !(selected[id] ?: false) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DuplicateGroupCard(
    group: DuplicateGroup,
    selected: Map<String, Boolean>,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    onToggle: (String) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (group.exact) "SHA-256 完全相同" else "相似图片（差异 ${group.minDistance}/64 位）",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (group.exact) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${group.entries.size} 张",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                group.entries.forEach { entry ->
                    DuplicateItemCell(
                        entry = entry,
                        toDelete = selected[entry.id] == true,
                        loadThumbnail = loadThumbnail,
                        onToggle = { onToggle(entry.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DuplicateItemCell(
    entry: MediaEntry,
    toDelete: Boolean,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    onToggle: () -> Unit
) {
    var bitmap by remember(entry.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(entry.id) { bitmap = loadThumbnail(entry.id) }
    val borderColor = if (toDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary

    Column(
        modifier = Modifier
            .width(112.dp)
            .clip(RoundedCornerShape(14.dp))
            .border(1.5.dp, borderColor, RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onToggle)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = entry.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center).size(20.dp),
                    strokeWidth = 2.dp
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = entry.name,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = LocalLlm.fmtMb(entry.size),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = toDelete, onCheckedChange = { onToggle() })
            Text(
                text = if (toDelete) "待删除" else "保留",
                style = MaterialTheme.typography.labelSmall,
                color = if (toDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            )
        }
    }
}
