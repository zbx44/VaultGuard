package com.vaultguard.app.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.media.formatBytes

/**
 * 聊天页内置「从加密相册选择图片」页（v1.17）：
 * 只读取保险箱内加密相册图片（不含视频与条目备注图），缩略图经 VaultService/仓储解密到内存展示，
 * 点选后作为聊天附件，可针对图片内容向本地模型自由提问。
 */
@Composable
fun ChatVaultImagePickerScreen(
    loadImages: suspend () -> List<MediaEntry>,
    loadThumb: suspend (String) -> ImageBitmap?,
    onPick: (MediaEntry) -> Unit,
    onMessage: (String) -> Unit
) {
    var images by remember { mutableStateOf<List<MediaEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        loading = true
        val result = runCatching { loadImages() }
        images = result.getOrDefault(emptyList())
        result.exceptionOrNull()?.let { onMessage("读取加密相册失败：${it.message ?: "未知错误"}") }
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        PickerHint(
            icon = Icons.Rounded.Shield,
            text = "点选一张加密相册里的图片发送给私语 AI · 仅在本机解密处理，不会上传"
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                images.isEmpty() -> EmptyPicker(
                    icon = Icons.Rounded.Image,
                    title = "加密相册里还没有图片",
                    detail = "可以先在「加密相册」导入图片，再回到聊天里选择图片问答。"
                )
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(images, key = { it.id }) { entry ->
                        VaultImageThumb(entry = entry, loadThumb = loadThumb, onClick = { onPick(entry) })
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultImageThumb(
    entry: MediaEntry,
    loadThumb: suspend (String) -> ImageBitmap?,
    onClick: () -> Unit
) {
    var thumb by remember(entry.id) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(entry.id) { mutableStateOf(false) }

    LaunchedEffect(entry.id) {
        val loaded = runCatching { loadThumb(entry.id) }.getOrNull()
        thumb = loaded
        failed = loaded == null
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
    ) {
        val bitmap = thumb
        when {
            bitmap != null -> Image(
                bitmap = bitmap,
                contentDescription = entry.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            failed -> Icon(
                imageVector = Icons.Rounded.Image,
                contentDescription = entry.name,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center).size(24.dp)
            )
            else -> CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center).size(20.dp),
                strokeWidth = 2.dp
            )
        }
    }
}

/**
 * 聊天页内置「从加密文件选择」页（v1.17）：
 * 列出保险箱里的加密文件；点选后作为聊天附件，txt / md / html / docx / xlsx / pptx 等可提取文字的文件
 * 可直接就内容向本地模型提问，其他类型会提示下载后用其他应用打开。
 */
@Composable
fun ChatVaultFilePickerScreen(
    loadFiles: suspend () -> List<FileMeta>,
    onPick: (FileMeta) -> Unit,
    onMessage: (String) -> Unit
) {
    var files by remember { mutableStateOf<List<FileMeta>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        loading = true
        val result = runCatching { loadFiles() }
        files = result.getOrDefault(emptyList())
        result.exceptionOrNull()?.let { onMessage("读取加密文件失败：${it.message ?: "未知错误"}") }
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        PickerHint(
            icon = Icons.Rounded.Shield,
            text = "点选一个加密文件让私语 AI 阅读并回答 · 仅在本机解密处理，不会上传"
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                files.isEmpty() -> EmptyPicker(
                    icon = Icons.Rounded.InsertDriveFile,
                    title = "加密文件里还没有文件",
                    detail = "可以先在「加密文件」导入文件，再回到聊天里选择文件问答。"
                )
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(files, key = { it.id }) { meta ->
                        VaultFileRow(meta = meta, onClick = { onPick(meta) })
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultFileRow(meta: FileMeta, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTile(
            icon = Icons.Rounded.Description,
            size = 40.dp,
            iconSize = 20.dp,
            container = MaterialTheme.colorScheme.primaryContainer,
            tint = MaterialTheme.colorScheme.onPrimaryContainer
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = meta.name,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            val folder = if (meta.folder.isBlank()) "根目录" else meta.folder
            Text(
                text = "$folder · ${formatBytes(meta.size)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (meta.aiSummary.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "AI 摘要：${meta.aiSummary}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun PickerHint(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EmptyPicker(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    detail: String
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp)
        )
        Spacer(Modifier.height(12.dp))
        Text(text = title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
