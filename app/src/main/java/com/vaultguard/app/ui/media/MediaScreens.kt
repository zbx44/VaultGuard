package com.vaultguard.app.ui.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.AppOutlinedButton
import com.vaultguard.app.ui.common.ConfirmDialog
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.common.PillBadge

@Composable
fun MediaGalleryScreen(
    entries: List<MediaEntry>,
    busy: Boolean,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    onPickClick: () -> Unit,
    onOpen: (Int) -> Unit,
    onDelete: (MediaEntry) -> Unit,
    onScanDuplicates: () -> Unit,
    onAnalyzeAll: (Boolean) -> Unit,
    onOrganize: () -> Unit,
    aiAvailable: Boolean = true,
    photoVerticalSwipe: Boolean = true,
    onPhotoVerticalSwipeChange: (Boolean) -> Unit = {}
) {
    var pendingDelete by remember { mutableStateOf<MediaEntry?>(null) }
    var pendingReanalyze by remember { mutableStateOf(false) }
    var showAlbumSettings by remember { mutableStateOf(false) }
    val allAnalyzed = entries.isNotEmpty() && entries.all { it.aiCaption.isNotBlank() }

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
                        icon = Icons.Rounded.PhotoLibrary,
                        size = 44.dp,
                        iconSize = 22.dp,
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "加密相册",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "AES-256-GCM 逐张加密 · 不限张数",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    PillBadge(text = "${entries.size} 张")
                    Spacer(Modifier.width(2.dp))
                    IconButton(
                        onClick = { showAlbumSettings = true },
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "相册设置",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
                AppButton(
                    text = "选择相册图片加密",
                    icon = Icons.Rounded.PhotoLibrary,
                    onClick = onPickClick,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppOutlinedButton(
                        text = "重复图片检查",
                        onClick = onScanDuplicates,
                        enabled = !busy && entries.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    )
                    AppOutlinedButton(
                        text = when {
                            !aiAvailable -> "AI 分析图片（AI 不可用）"
                            allAnalyzed -> "重新 AI 分析全部"
                            else -> "AI 分析图片"
                        },
                        onClick = {
                            if (allAnalyzed) pendingReanalyze = true else onAnalyzeAll(false)
                        },
                        enabled = !busy && entries.isNotEmpty() && aiAvailable,
                        modifier = Modifier.weight(1f)
                    )
                }
                AppOutlinedButton(
                    text = "整理相册（相册 / 标签 / 删除）",
                    onClick = onOrganize,
                    enabled = !busy && entries.isNotEmpty(),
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
                    icon = Icons.Rounded.PhotoLibrary,
                    size = 72.dp,
                    iconSize = 32.dp,
                    shape = RoundedCornerShape(24.dp),
                    container = MaterialTheme.colorScheme.surfaceVariant,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "还没有加密图片",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "点击上方按钮从相册多选图片，加密后即可在此查看",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(entries, key = { it.id }) { entry ->
                    MediaThumbCell(
                        entry = entry,
                        loadThumbnail = loadThumbnail,
                        onClick = { onOpen(entries.indexOf(entry)) },
                        onDelete = { pendingDelete = entry }
                    )
                }
            }
        }
    }

    pendingDelete?.let { entry ->
        ConfirmDialog(
            title = "把这张图片移入回收站？",
            message = "图片会移入回收站，可在回收站恢复；清空回收站后才会永久删除（不会动其他图片）。",
            confirmText = "移入回收站",
            danger = true,
            onConfirm = { pendingDelete = null; onDelete(entry) },
            onDismiss = { pendingDelete = null }
        )
    }

    if (pendingReanalyze) {
        ConfirmDialog(
            title = "重新 AI 分析全部图片？",
            message = "将对加密相册里的 ${entries.size} 张图片逐张重新调用本地 AI，覆盖已有的描述、标签与分类；耗时较长，过程中请保持应用在前台。",
            confirmText = "重新分析",
            onConfirm = {
                pendingReanalyze = false
                onAnalyzeAll(true)
            },
            onDismiss = { pendingReanalyze = false }
        )
    }

    if (showAlbumSettings) {
        AlertDialog(
            onDismissRequest = { showAlbumSettings = false },
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("相册设置", style = MaterialTheme.typography.titleLarge) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "上下滑动切换照片",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "打开照片后上下滑动查看上一张/下一张；关闭后改为左右滑动。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = photoVerticalSwipe,
                        onCheckedChange = onPhotoVerticalSwipeChange
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showAlbumSettings = false }) { Text("完成") }
            }
        )
    }
}

@Composable
private fun MediaThumbCell(
    entry: MediaEntry,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    var bitmap by remember(entry.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(entry.id) { bitmap = loadThumbnail(entry.id) }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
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
                modifier = Modifier.align(Alignment.Center).size(24.dp),
                strokeWidth = 2.dp
            )
        }
        IconButton(
            onClick = onDelete,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(28.dp)
                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
        ) {
            Icon(Icons.Rounded.Close, contentDescription = "删除加密图片",
                tint = Color.White, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
fun MediaViewerScreen(
    entries: List<MediaEntry>,
    initialIndex: Int,
    busy: Boolean,
    loadImage: suspend (String) -> ImageBitmap?,
    onDownload: (MediaEntry) -> Unit,
    onDelete: (MediaEntry) -> Unit,
    onAnalyze: (MediaEntry) -> Unit,
    vertical: Boolean = true,
    aiAvailable: Boolean = true
) {
    if (entries.isEmpty()) return
    val start = initialIndex.coerceIn(0, entries.lastIndex)
    val pagerState = rememberPagerState(initialPage = start) { entries.size }
    // 当前页放大时禁用翻页，避免拖动图片触发切换
    var zoomed by remember { mutableStateOf(false) }
    LaunchedEffect(pagerState.currentPage) { zoomed = false }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (vertical) {
            VerticalPager(
                state = pagerState,
                userScrollEnabled = !zoomed,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                MediaZoomPage(
                    entry = entries[page],
                    loadImage = loadImage,
                    isActive = page == pagerState.currentPage,
                    onZoomChanged = { zoomed = it }
                )
            }
        } else {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !zoomed,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                MediaZoomPage(
                    entry = entries[page],
                    loadImage = loadImage,
                    isActive = page == pagerState.currentPage,
                    onZoomChanged = { zoomed = it }
                )
            }
        }

        val current = entries[pagerState.currentPage.coerceIn(0, entries.lastIndex)]
        Surface(
            color = Color(0xFF0C1218).copy(alpha = 0.90f),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = current.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "${pagerState.currentPage + 1} / ${entries.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                }
                if (current.aiCaption.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = buildString {
                            append("AI：").append(current.aiCaption)
                            if (current.aiCategory.isNotBlank()) append(" · ").append(current.aiCategory)
                            if (current.aiTags.isNotEmpty()) append(" · ").append(current.aiTags.joinToString(" / "))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.8f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "尚未做 AI 分析，点击下方「AI 分析」可识别画面内容",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.55f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { onAnalyze(current) },
                        enabled = !busy && aiAvailable,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFF9AD1FF).copy(alpha = 0.55f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color(0xFF9AD1FF),
                            disabledContentColor = Color(0xFF9AD1FF).copy(alpha = 0.4f)
                        ),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (!aiAvailable) "AI 不可用" else "AI 分析",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = { onDownload(current) },
                        enabled = !busy,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color.White,
                            disabledContentColor = Color.White.copy(alpha = 0.45f)
                        ),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (busy) "保存中" else "下载",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = { onDelete(current) },
                        enabled = !busy,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFFFF9A93).copy(alpha = 0.45f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color(0xFFFF9A93),
                            disabledContentColor = Color(0xFFFF9A93).copy(alpha = 0.45f)
                        ),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "删除",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/**
 * 条目图片备注的全屏查看器：复用加密相册的缩放/翻页组件，
 * 只保留「下载回相册」与「删除」操作（删除需外部确认框确认）。
 */
@Composable
fun NoteViewerScreen(
    entries: List<MediaEntry>,
    initialIndex: Int,
    busy: Boolean,
    loadImage: suspend (String) -> ImageBitmap?,
    onDownload: (MediaEntry) -> Unit,
    onDelete: (MediaEntry) -> Unit,
    onAiDescribe: (MediaEntry) -> Unit,
    aiAvailable: Boolean = true
) {
    if (entries.isEmpty()) return
    val start = initialIndex.coerceIn(0, entries.lastIndex)
    val pagerState = rememberPagerState(initialPage = start) { entries.size }
    var zoomed by remember { mutableStateOf(false) }
    LaunchedEffect(pagerState.currentPage) { zoomed = false }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !zoomed,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            MediaZoomPage(
                entry = entries[page],
                loadImage = loadImage,
                isActive = page == pagerState.currentPage,
                onZoomChanged = { zoomed = it }
            )
        }

        val current = entries[pagerState.currentPage.coerceIn(0, entries.lastIndex)]
        Surface(
            color = Color(0xFF0C1218).copy(alpha = 0.90f),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = current.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "${pagerState.currentPage + 1} / ${entries.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                }
                if (current.aiCaption.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = Color(0xFF9AD1FF),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = buildString {
                                append(current.aiCaption)
                                if (current.aiCategory.isNotBlank()) append(" · ").append(current.aiCategory)
                                if (current.aiTags.isNotEmpty()) append(" · ").append(current.aiTags.joinToString(" / "))
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.82f),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { onAiDescribe(current) },
                    enabled = !busy && aiAvailable,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0xFF9AD1FF).copy(alpha = 0.5f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFF9AD1FF),
                        disabledContentColor = Color(0xFF9AD1FF).copy(alpha = 0.4f)
                    ),
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = when {
                            !aiAvailable -> "AI 不可用（请在设置重新检测）"
                            current.aiCaption.isBlank() -> "AI 识别这张图片"
                            else -> "重新 AI 识别"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { onDownload(current) },
                        enabled = !busy,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color.White,
                            disabledContentColor = Color.White.copy(alpha = 0.45f)
                        ),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (busy) "保存中" else "下载到相册",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = { onDelete(current) },
                        enabled = !busy,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFFFF9A93).copy(alpha = 0.45f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color(0xFFFF9A93),
                            disabledContentColor = Color(0xFFFF9A93).copy(alpha = 0.45f)
                        ),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "删除",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

private const val MIN_ZOOM = 1f
private const val MAX_ZOOM = 6f
private const val DOUBLE_TAP_ZOOM = 2.5f

/**
 * 单页图片：双指缩放（1x~6x）、放大后单指拖动、双击快速缩放；
 * 未放大时不消费单指滑动，保证翻页手势正常。
 */
@Composable
private fun MediaZoomPage(
    entry: MediaEntry,
    loadImage: suspend (String) -> ImageBitmap?,
    isActive: Boolean,
    onZoomChanged: (Boolean) -> Unit
) {
    var bitmap by remember(entry.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(entry.id) { bitmap = loadImage(entry.id) }

    var scale by remember(entry.id) { mutableFloatStateOf(MIN_ZOOM) }
    var offset by remember(entry.id) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    val currentOnZoomChanged by rememberUpdatedState(onZoomChanged)

    // 翻到其它页时复位缩放
    LaunchedEffect(isActive) {
        if (!isActive) {
            scale = MIN_ZOOM
            offset = Offset.Zero
            currentOnZoomChanged(false)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .pointerInput(entry.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var transforming = scale > MIN_ZOOM + 0.01f
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount > 1) transforming = true
                        if (transforming) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val newScale = (scale * zoomChange).coerceIn(MIN_ZOOM, MAX_ZOOM)
                            val maxX = (containerSize.width * (newScale - 1f)) / 2f
                            val maxY = (containerSize.height * (newScale - 1f)) / 2f
                            offset = if (newScale <= MIN_ZOOM) {
                                Offset.Zero
                            } else {
                                Offset(
                                    (offset.x + panChange.x).coerceIn(-maxX, maxX),
                                    (offset.y + panChange.y).coerceIn(-maxY, maxY)
                                )
                            }
                            scale = newScale
                            event.changes.forEach { change ->
                                if (change.positionChanged()) change.consume()
                            }
                            currentOnZoomChanged(newScale > MIN_ZOOM + 0.01f)
                        }
                    } while (event.changes.any { it.pressed })
                    if (scale <= MIN_ZOOM + 0.01f) {
                        scale = MIN_ZOOM
                        offset = Offset.Zero
                        currentOnZoomChanged(false)
                    }
                }
            }
            .pointerInput(entry.id) {
                detectTapGestures(onDoubleTap = {
                    val target = if (scale > MIN_ZOOM + 0.01f) MIN_ZOOM else DOUBLE_TAP_ZOOM
                    scale = target
                    offset = Offset.Zero
                    currentOnZoomChanged(target > MIN_ZOOM + 0.01f)
                })
            },
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!,
                contentDescription = entry.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
            )
        } else {
            CircularProgressIndicator(color = Color.White)
        }
    }
}
