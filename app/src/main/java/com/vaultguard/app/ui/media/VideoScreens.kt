package com.vaultguard.app.ui.media

import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.ai.video.VideoIndexStatus
import com.vaultguard.app.core.ai.video.VideoSegmentIndex
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.storage.AlbumVideo
import com.vaultguard.app.core.storage.MediaAlbumService
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.AppOutlinedButton
import com.vaultguard.app.ui.common.ConfirmDialog
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.common.LocalExternalLaunchNotifier
import com.vaultguard.app.ui.common.PillBadge
import java.util.Locale

/** 毫秒时长格式化为 1:23 或 1:02:03 */
internal fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSeconds / 3600L
    val m = (totalSeconds % 3600L) / 60L
    val s = totalSeconds % 60L
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%d:%02d", m, s)
    }
}

/** 字节数格式化为易读大小 */
internal fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024.0 && index < units.lastIndex) {
        value /= 1024.0
        index++
    }
    return if (index == 0) "${bytes} B" else String.format(Locale.US, "%.1f %s", value, units[index])
}

@Composable
fun VideoGalleryScreen(
    entries: List<MediaEntry>,
    busy: Boolean,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    onPickClick: () -> Unit,
    onOpen: (MediaEntry) -> Unit,
    onDelete: (MediaEntry) -> Unit,
    onImportUc: () -> Unit = {},
    videoIndexes: Map<String, VideoSegmentIndex> = emptyMap(),
    onStartIndex: (MediaEntry) -> Unit = {},
    onPauseIndex: (String) -> Unit = {},
    onReindex: (MediaEntry) -> Unit = {},
    onDeleteIndex: (String) -> Unit = {},
    onApplySuggestions: (String) -> Unit = {}
) {
    var pendingDelete by remember { mutableStateOf<MediaEntry?>(null) }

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
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(
                        icon = Icons.Rounded.VideoLibrary,
                        size = 44.dp,
                        iconSize = 22.dp,
                        container = MaterialTheme.colorScheme.tertiaryContainer,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "加密视频",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "AES-256-GCM 分块加密 · 夸克下载也能选",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    PillBadge(text = "${entries.size} 个")
                }
                AppButton(
                    text = "选择视频加密",
                    icon = Icons.Rounded.VideoLibrary,
                    onClick = onPickClick,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                AppOutlinedButton(
                    text = "导入 UC 视频（m3u8 分片 / 单文件）",
                    icon = Icons.Rounded.FolderOpen,
                    onClick = onImportUc,
                    enabled = !busy,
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
                IconTile(
                    icon = Icons.Rounded.VideoLibrary,
                    size = 72.dp,
                    iconSize = 32.dp,
                    shape = RoundedCornerShape(24.dp),
                    container = MaterialTheme.colorScheme.surfaceVariant,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "还没有加密视频",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "点击上方按钮从手机或夸克下载目录多选视频，加密后即可在此播放",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(entries, key = { it.id }) { entry ->
                    VideoCard(
                        entry = entry,
                        loadThumbnail = loadThumbnail,
                        onClick = { onOpen(entry) },
                        onDelete = { pendingDelete = entry },
                        index = videoIndexes[entry.id],
                        onStartIndex = { onStartIndex(entry) },
                        onPauseIndex = { onPauseIndex(entry.id) },
                        onReindex = { onReindex(entry) },
                        onDeleteIndex = { onDeleteIndex(entry.id) },
                        onApplySuggestions = { onApplySuggestions(entry.id) }
                    )
                }
            }
        }
    }

    pendingDelete?.let { entry ->
        ConfirmDialog(
            title = "把这个加密视频移入回收站？",
            message = "视频会移入回收站，可在回收站恢复；清空回收站后才会永久删除。",
            confirmText = "移入回收站",
            danger = true,
            onConfirm = { pendingDelete = null; onDelete(entry) },
            onDismiss = { pendingDelete = null }
        )
    }
}

@Composable
private fun VideoCard(
    entry: MediaEntry,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    index: VideoSegmentIndex? = null,
    onStartIndex: () -> Unit = {},
    onPauseIndex: () -> Unit = {},
    onReindex: () -> Unit = {},
    onDeleteIndex: () -> Unit = {},
    onApplySuggestions: () -> Unit = {}
) {
    var bitmap by remember(entry.id) { mutableStateOf<ImageBitmap?>(null) }
    var loaded by remember(entry.id) { mutableStateOf(false) }
    LaunchedEffect(entry.id) {
        bitmap = loadThumbnail(entry.id)
        loaded = true
    }

    Column {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF16232C))
                .clickable(onClick = onClick)
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = entry.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (!loaded) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center).size(22.dp),
                    strokeWidth = 2.dp,
                    color = Color.White.copy(alpha = 0.8f)
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.5f),
                    modifier = Modifier.align(Alignment.Center).size(34.dp)
                )
            }

            if (bitmap != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.42f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "播放",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            if (entry.durationMs > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = formatDuration(entry.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            }

            IconButton(
                onClick = onDelete,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(28.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "删除加密视频",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = entry.name,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
        if (entry.size > 0) {
            Text(
                text = formatBytes(entry.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 2.dp)
            )
        }
        VideoIndexStatusRow(
            index = index,
            onStart = onStartIndex,
            onPause = onPauseIndex,
            onReindex = onReindex,
            onDeleteIndex = onDeleteIndex,
            onApplySuggestions = onApplySuggestions
        )
    }
}

/** 视频卡片上的 AI 索引进度与操作：建索引 / 暂停 / 继续 / 重建 / 删除 / 应用建议标签 */
@Composable
private fun VideoIndexStatusRow(
    index: VideoSegmentIndex?,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onReindex: () -> Unit,
    onDeleteIndex: () -> Unit,
    onApplySuggestions: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (index == null) {
            Text(
                text = "AI 索引：未建立",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            VideoIndexAction("建索引", onStart)
        } else {
            val total = index.totalFrames.coerceAtLeast(0)
            val done = index.processedFrames.coerceIn(0, maxOf(total, 0))
            val statusText = when (index.status) {
                VideoIndexStatus.QUEUED -> "AI 索引：排队中（已处理 $done/$total 帧）"
                VideoIndexStatus.RUNNING -> "AI 索引：索引中（已处理 $done/$total 帧）"
                VideoIndexStatus.PAUSED -> "AI 索引：已暂停（已处理 $done/$total 帧）"
                VideoIndexStatus.COMPLETED -> "AI 索引：已完成（$done/$total 帧）"
                VideoIndexStatus.FAILED -> "AI 索引：识别失败（$done/$total 帧）"
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (index.status == VideoIndexStatus.RUNNING || index.status == VideoIndexStatus.QUEUED) {
                if (total > 0) {
                    LinearProgressIndicator(
                        progress = { (done.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(3.dp)
                    )
                }
            }
            if (index.error.isNotBlank() && index.status == VideoIndexStatus.FAILED) {
                Text(
                    text = index.error,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (index.status) {
                    VideoIndexStatus.QUEUED, VideoIndexStatus.RUNNING -> {
                        VideoIndexAction("暂停", onPause)
                        VideoIndexAction("删除索引", onDeleteIndex, danger = true)
                    }
                    VideoIndexStatus.PAUSED -> {
                        VideoIndexAction("继续", onStart)
                        VideoIndexAction("重建", onReindex)
                        VideoIndexAction("删除索引", onDeleteIndex, danger = true)
                    }
                    VideoIndexStatus.COMPLETED -> {
                        if (index.videoTagSuggestions.isNotEmpty()) {
                            VideoIndexAction("应用建议标签", onApplySuggestions)
                        }
                        VideoIndexAction("重建", onReindex)
                        VideoIndexAction("删除索引", onDeleteIndex, danger = true)
                    }
                    VideoIndexStatus.FAILED -> {
                        VideoIndexAction("重试", onReindex)
                        VideoIndexAction("删除索引", onDeleteIndex, danger = true)
                    }
                }
            }
            if (index.videoTagSuggestions.isNotEmpty()) {
                Text(
                    text = "建议标签：${index.videoTagSuggestions.joinToString("、")}",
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
private fun VideoIndexAction(text: String, onClick: () -> Unit, danger: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 5.dp, vertical = 3.dp)
    )
}

/**
 * App 内置视频多选页：默认展示「夸克下载」（路径或文件名含 quark / 夸克），
 * 可切换为「全部视频」；未被媒体库索引的夸克文件可用系统文件选择器兜底。
 */
@Composable
fun VideoPickerScreen(
    onConfirm: (List<Uri>) -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val externalNotifier = LocalExternalLaunchNotifier.current
    val permission = remember { MediaAlbumService.requiredVideoPermission() }
    var granted by remember { mutableStateOf(MediaAlbumService.hasVideoReadPermission(context)) }
    var onlyQuark by remember { mutableStateOf(true) }
    var videos by remember { mutableStateOf<List<AlbumVideo>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    val selected = remember { mutableStateListOf<Long>() }

    val thumbnailCache = remember {
        object : LruCache<Long, ImageBitmap>(40 * 1024) {
            override fun sizeOf(key: Long, value: ImageBitmap): Int =
                (value.width * value.height * 4 / 1024).coerceAtLeast(1)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        granted = ok
        if (!ok) onMessage("未授予视频读取权限，可点下方按钮重新授权")
    }

    val systemPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) onConfirm(uris)
    }

    LaunchedEffect(Unit) {
        if (!granted) permissionLauncher.launch(permission)
    }

    LaunchedEffect(granted, onlyQuark) {
        if (granted) {
            loading = true
            videos = MediaAlbumService.listVideos(context, onlyQuark)
            selected.clear()
            loading = false
        } else {
            loading = false
        }
    }

    Column(Modifier.fillMaxSize()) {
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
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "视频仅在本机处理：勾选后先分块加密存入私语，再请求系统删除原视频。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PickerPill(text = "夸克下载", selected = onlyQuark) { onlyQuark = true }
            Spacer(Modifier.width(8.dp))
            PickerPill(text = "全部视频", selected = !onlyQuark) { onlyQuark = false }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                externalNotifier.onLaunch()
                systemPicker.launch(arrayOf("video/*"))
            }) {
                Icon(
                    Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("文件选择器", style = MaterialTheme.typography.labelMedium)
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !granted -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Rounded.VideoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("需要视频读取权限", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "用于显示手机与夸克下载目录中的视频并加密保存，不会上传到任何服务器。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { permissionLauncher.launch(permission) }) {
                            Text("授予视频访问权限")
                        }
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = {
                            externalNotifier.onLaunch()
                            systemPicker.launch(arrayOf("video/*"))
                        }) {
                            Text("改用系统文件选择器")
                        }
                    }
                }

                loading -> {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }

                videos.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = if (onlyQuark) "没有找到夸克下载的视频" else "手机里没有找到视频",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (onlyQuark) {
                                "夸克可能把视频保存在应用私有目录；可点「文件选择器」手动进入夸克下载文件夹选择，或切换到全部视频。"
                            } else {
                                "可点右上角「文件选择器」手动挑选视频文件。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(12.dp))
                        if (onlyQuark) {
                            TextButton(onClick = { onlyQuark = false }) {
                                Text("查看全部视频")
                            }
                        }
                        TextButton(onClick = {
                            externalNotifier.onLaunch()
                            systemPicker.launch(arrayOf("video/*"))
                        }) {
                            Text("改用系统文件选择器")
                        }
                    }
                }

                else -> {
                    val selectedSet = selected.toSet()
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(videos, key = { it.id }) { video ->
                            VideoPickCell(
                                video = video,
                                thumbnailCache = thumbnailCache,
                                selectedIndex = if (video.id in selectedSet) selected.indexOf(video.id) else -1,
                                onClick = {
                                    if (video.id in selectedSet) selected.remove(video.id)
                                    else selected.add(video.id)
                                }
                            )
                        }
                    }
                }
            }
        }

        if (granted && videos.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 12.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            if (selected.size == videos.size) {
                                selected.clear()
                            } else {
                                selected.clear()
                                selected.addAll(videos.map { it.id })
                            }
                        }) {
                            Text(if (selected.size == videos.size) "取消全选" else "全选")
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "已选 ${selected.size} / ${videos.size} 个",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    AppButton(
                        text = "加密所选视频（${selected.size} 个）",
                        onClick = {
                            val chosen = videos.filter { it.id in selected }.map { it.uri }
                            if (chosen.isNotEmpty()) onConfirm(chosen)
                        },
                        enabled = selected.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerPill(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun VideoPickCell(
    video: AlbumVideo,
    thumbnailCache: LruCache<Long, ImageBitmap>,
    selectedIndex: Int,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var thumb by remember(video.id) { mutableStateOf<ImageBitmap?>(thumbnailCache.get(video.id)) }

    LaunchedEffect(video.id) {
        if (thumb == null) {
            val bitmap = MediaAlbumService.loadVideoThumbnail(context, video.uri)
            val imageBitmap = bitmap?.asImageBitmap()
            if (imageBitmap != null) {
                thumbnailCache.put(video.id, imageBitmap)
                thumb = imageBitmap
            }
        }
    }

    Column {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF16232C))
                .clickable(onClick = onClick)
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb!!,
                    contentDescription = video.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.5f),
                    modifier = Modifier.align(Alignment.Center).size(28.dp)
                )
            }

            if (video.durationMs > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = formatDuration(video.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(
                        if (selectedIndex >= 0) MaterialTheme.colorScheme.primary
                        else Color.Black.copy(alpha = 0.30f)
                    )
                    .border(1.5.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (selectedIndex >= 0) {
                    Text(
                        text = "${selectedIndex + 1}",
                        color = MaterialTheme.colorScheme.onPrimary,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (selectedIndex >= 0) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = video.displayName,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
        Text(
            text = formatBytes(video.sizeBytes),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}
