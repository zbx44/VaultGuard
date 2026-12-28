package com.vaultguard.app.ui.media

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.MediaSource
import com.vaultguard.app.ui.common.ConfirmDialog

/**
 * 加密相册 → 整理相册：
 * 对相册里的图片逐张执行「加入相册 / 添加标签 / 移入回收站」（删除先进回收站）。
 */
@Composable
fun OrganizeAlbumScreen(
    entries: List<MediaEntry>,
    busy: Boolean,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    onSetAlbum: (List<String>, String) -> Unit,
    onAddTags: (List<String>, List<String>) -> Unit,
    onTrash: (List<String>) -> Unit
) {
    var albumTarget by remember { mutableStateOf<MediaEntry?>(null) }
    var tagTarget by remember { mutableStateOf<MediaEntry?>(null) }
    var trashTarget by remember { mutableStateOf<MediaEntry?>(null) }
    var albumInput by remember { mutableStateOf("") }
    var tagInput by remember { mutableStateOf("") }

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
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "整理相册",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "给加密相册里的图片设置相册名、添加标签，或移入回收站；相册名与标签也可用于聊天里查找照片。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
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
                    text = "还没有加密图片",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(entries, key = { it.id }) { entry ->
                    OrganizeRow(
                        entry = entry,
                        loadThumbnail = loadThumbnail,
                        enabled = !busy,
                        onAlbum = {
                            albumInput = entry.album
                            albumTarget = entry
                        },
                        onTag = {
                            tagInput = ""
                            tagTarget = entry
                        },
                        onTrash = { trashTarget = entry }
                    )
                }
            }
        }
    }

    albumTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = { albumTarget = null },
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("设置相册", style = MaterialTheme.typography.titleLarge) },
            text = {
                OutlinedTextField(
                    value = albumInput,
                    onValueChange = { albumInput = it.take(40) },
                    label = { Text("相册名（最多 40 字，留空表示移出相册）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val album = albumInput.trim().take(40)
                    albumTarget = null
                    onSetAlbum(listOf(entry.id), album)
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { albumTarget = null }) { Text("取消") } }
        )
    }

    tagTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = { tagTarget = null },
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("添加标签", style = MaterialTheme.typography.titleLarge) },
            text = {
                OutlinedTextField(
                    value = tagInput,
                    onValueChange = { tagInput = it },
                    label = { Text("标签（多个用逗号分隔，每个最多 20 字）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val tags = tagInput.split(',', '，', '、', ' ')
                        .map { it.trim() }.filter { it.isNotEmpty() && it.length <= 20 }.distinct().take(20)
                    tagTarget = null
                    if (tags.isNotEmpty()) onAddTags(listOf(entry.id), tags)
                }, enabled = tagInput.isNotBlank()) { Text("添加") }
            },
            dismissButton = { TextButton(onClick = { tagTarget = null }) { Text("取消") } }
        )
    }

    trashTarget?.let { entry ->
        ConfirmDialog(
            title = "把这张图片移入回收站？",
            message = "图片会移入回收站，可在回收站恢复；清空回收站后才会永久删除。",
            confirmText = "移入回收站",
            danger = true,
            onConfirm = {
                trashTarget = null
                onTrash(listOf(entry.id))
            },
            onDismiss = { trashTarget = null }
        )
    }
}

@Composable
private fun OrganizeRow(
    entry: MediaEntry,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    enabled: Boolean,
    onAlbum: () -> Unit,
    onTag: () -> Unit,
    onTrash: () -> Unit
) {
    var bitmap by remember(entry.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(entry.id) { bitmap = loadThumbnail(entry.id) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                val image = bitmap
                if (image != null) {
                    Image(
                        bitmap = image,
                        contentDescription = entry.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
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
                Text(
                    text = buildList {
                        add(MediaSource.label(entry.source, entry.name))
                        if (entry.size > 0) add(formatBytes(entry.size))
                        if (entry.album.isNotBlank()) add("相册·${entry.album}")
                    }.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (entry.tags.isNotEmpty()) {
                    Text(
                        text = "标签：${entry.tags.joinToString("、")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onAlbum, enabled = enabled) { Text("相册") }
                Row {
                    TextButton(onClick = onTag, enabled = enabled) { Text("标签") }
                    TextButton(onClick = onTrash, enabled = enabled) {
                        Text("删除", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}
