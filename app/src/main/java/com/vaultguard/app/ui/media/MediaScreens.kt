package com.vaultguard.app.ui.media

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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.ui.common.ConfirmDialog

@Composable
fun MediaGalleryScreen(
    entries: List<MediaEntry>,
    busy: Boolean,
    loadThumbnail: suspend (String) -> ImageBitmap?,
    onPickClick: () -> Unit,
    onOpen: (Int) -> Unit,
    onDelete: (MediaEntry) -> Unit
) {
    var pendingDelete by remember { mutableStateOf<MediaEntry?>(null) }

    Column(Modifier.fillMaxSize()) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("加密相册", style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary)
                Text(
                    "点击下方按钮进入相册，可一次勾选多张、数量不限。图片先用 AES-256-GCM 加密并存入私语私有目录，" +
                        "随后会请求系统删除相册原图（Android 11 及以上需在系统弹窗中确认）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onPickClick,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null)
                    Text("  选择相册图片加密", modifier = Modifier.padding(start = 6.dp))
                }
                Text(
                    "已加密：${entries.size} 张 · 点击缩略图可全屏查看，支持双指缩放",
                    style = MaterialTheme.typography.labelSmall,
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
                Icon(
                    Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(48.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text("还没有加密图片", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "点击上方按钮从相册多选图片，加密后即可在此查看",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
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
            title = "删除这张加密图片？",
            message = "密文将从保险箱永久移除，无法恢复（不会动相册中的其他图片）。",
            confirmText = "删除",
            danger = true,
            onConfirm = { pendingDelete = null; onDelete(entry) },
            onDismiss = { pendingDelete = null }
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
            .clip(RoundedCornerShape(10.dp))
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
    loadImage: suspend (String) -> ImageBitmap?,
    onDelete: (MediaEntry) -> Unit,
    onToggleDirection: (Boolean) -> Unit,
    vertical: Boolean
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
            color = Color.Black.copy(alpha = 0.72f),
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = current.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        maxLines = 1,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${pagerState.currentPage + 1} / ${entries.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.8f)
                    )
                }
                HorizontalDivider(color = Color.White.copy(alpha = 0.2f))
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { onToggleDirection(!vertical) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (vertical) "改为左右滑动" else "改为上下滑动", color = Color.White)
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = { onDelete(current) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, tint = Color.White)
                        Text("  删除", color = Color.White)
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
