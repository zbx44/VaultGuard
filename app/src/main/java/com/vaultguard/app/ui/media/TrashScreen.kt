package com.vaultguard.app.ui.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.vaultguard.app.core.file.FileSearch
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.MediaSource
import com.vaultguard.app.core.model.NoteMeta
import com.vaultguard.app.ui.common.AppOutlinedButton
import com.vaultguard.app.ui.common.ConfirmDialog
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.common.PillBadge
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 回收站：移入回收站的图片/视频、笔记与文件可恢复或清空；清空后密文永久删除 */
@Composable
fun TrashScreen(
    entries: List<MediaEntry>,
    busy: Boolean,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    onRestore: (MediaEntry) -> Unit,
    onEmpty: () -> Unit,
    noteEntries: List<NoteMeta> = emptyList(),
    onRestoreNote: (NoteMeta) -> Unit = {},
    fileEntries: List<FileMeta> = emptyList(),
    onRestoreFile: (FileMeta) -> Unit = {}
) {
    var confirmEmpty by remember { mutableStateOf(false) }
    val total = entries.size + noteEntries.size + fileEntries.size
    Column(Modifier.fillMaxSize()) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(
                        icon = Icons.Rounded.DeleteForever,
                        size = 44.dp,
                        iconSize = 22.dp,
                        container = MaterialTheme.colorScheme.surfaceVariant,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "回收站",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "已移入的图片/视频/笔记/文件不会出现在相册、视频列表、笔记列表、文件列表和 AI 搜索中",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    PillBadge(text = "$total 项")
                }
                if (total > 0) {
                    AppOutlinedButton(
                        text = "清空回收站（不可恢复）",
                        icon = Icons.Rounded.DeleteForever,
                        danger = true,
                        enabled = !busy,
                        onClick = { confirmEmpty = true },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        if (total == 0) {
            Column(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "回收站是空的",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "在聊天卡片、播放页、笔记页或文件页删除的图片/视频/笔记/文件会先进入这里，可随时恢复。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(noteEntries, key = { "note-${it.id}" }) { meta ->
                    NoteTrashRow(meta, onRestoreNote)
                }
                items(fileEntries, key = { "file-${it.id}" }) { meta ->
                    FileTrashRow(meta, onRestoreFile)
                }
                items(entries, key = { it.id }) { entry ->
                    TrashRow(entry, loadThumbnail, onRestore)
                }
            }
        }
    }

    if (confirmEmpty) {
        val detail = buildList {
            if (entries.isNotEmpty()) add("${entries.size} 个媒体")
            if (noteEntries.isNotEmpty()) add("${noteEntries.size} 条笔记")
            if (fileEntries.isNotEmpty()) add("${fileEntries.size} 个文件")
        }.joinToString("和")
        ConfirmDialog(
            title = "清空回收站？",
            message = "回收站中的$detail 的密文将被永久删除，无法恢复。",
            confirmText = "永久删除",
            danger = true,
            onConfirm = {
                confirmEmpty = false
                onEmpty()
            },
            onDismiss = { confirmEmpty = false }
        )
    }
}

@Composable
private fun NoteTrashRow(
    meta: NoteMeta,
    onRestore: (NoteMeta) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp)
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = meta.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val parts = buildList {
                    add("笔记")
                    add("${meta.charCount} 字")
                    add("移入于 ${SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(meta.deletedAt))}")
                }
                Text(
                    text = parts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
            }
            TextButton(onClick = { onRestore(meta) }) { Text("恢复") }
        }
    }
}

@Composable
private fun FileTrashRow(
    meta: FileMeta,
    onRestore: (FileMeta) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.InsertDriveFile,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp)
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = meta.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val parts = buildList {
                    add("文件")
                    add(FileSearch.typeLabel(meta.name, meta.mime))
                    if (meta.size > 0) add(formatBytes(meta.size))
                    add("位于「${FileSearch.folderLabel(meta.folder)}」")
                    add("移入于 ${SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(meta.deletedAt))}")
                }
                Text(
                    text = parts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
            }
            TextButton(onClick = { onRestore(meta) }) { Text("恢复") }
        }
    }
}

@Composable
private fun TrashRow(
    entry: MediaEntry,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    onRestore: (MediaEntry) -> Unit
) {
    var bitmap by remember(entry.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(entry.id) {
        bitmap = loadThumbnail(entry.id)
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap!!,
                        contentDescription = entry.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = if (entry.isVideo) Icons.Rounded.Movie else Icons.Rounded.Image,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = buildList {
                    add(if (entry.isVideo) "视频" else "图片")
                    add(MediaSource.label(entry.source, entry.name))
                    if (entry.durationMs > 0) add("时长 ${formatDuration(entry.durationMs)}")
                    if (entry.size > 0) add(formatBytes(entry.size))
                    add("移入于 ${SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(entry.deletedAt))}")
                }.joinToString(" · ")
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
            }
            TextButton(onClick = { onRestore(entry) }) { Text("恢复") }
        }
    }
}
