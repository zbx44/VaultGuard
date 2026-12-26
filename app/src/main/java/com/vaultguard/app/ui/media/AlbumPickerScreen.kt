package com.vaultguard.app.ui.media

import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.storage.AlbumImage
import com.vaultguard.app.core.storage.MediaAlbumService

/**
 * App 内置相册多选页。
 * 不依赖厂商文件选择器的多选实现（部分华为/鸿蒙系统选择器会退化为单选），
 * 直接读取 MediaStore 图片网格，可任意多选、全选、反复追加，数量不限。
 */
@Composable
fun AlbumPickerScreen(
    onConfirm: (List<Uri>) -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val permission = remember { MediaAlbumService.requiredReadPermission() }
    var granted by remember { mutableStateOf(MediaAlbumService.hasReadPermission(context)) }
    var images by remember { mutableStateOf<List<AlbumImage>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    val selected = remember { mutableStateListOf<Long>() }

    // 缩略图内存缓存（按像素体积计量，上限约 48MB，离开页面即释放）
    val thumbnailCache = remember {
        object : LruCache<Long, ImageBitmap>(48 * 1024) {
            override fun sizeOf(key: Long, value: ImageBitmap): Int =
                (value.width * value.height * 4 / 1024).coerceAtLeast(1)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        granted = ok
        if (!ok) onMessage("未授予相册访问权限，可点下方按钮重新授权")
    }

    // 极端情况下的兜底：系统选择器（部分机型可能只能单选）
    val systemPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris -> if (uris.isNotEmpty()) onConfirm(uris) }

    LaunchedEffect(Unit) {
        if (!granted) permissionLauncher.launch(permission)
    }

    LaunchedEffect(granted) {
        if (granted) {
            loading = true
            images = MediaAlbumService.listImages(context)
            selected.clear()
            loading = false
        } else {
            loading = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Text(
            text = "从手机相册读取的照片仅在本机处理：选中的图片会先加密存入私语，再请求系统删除相册原图。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !granted -> {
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
                        Text("需要相册读取权限", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "用于显示相册图片并加密保存，不会上传到任何服务器。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { permissionLauncher.launch(permission) }) {
                            Text("授予相册访问权限")
                        }
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = { systemPicker.launch("image/*") }) {
                            Text("改用系统相册选择器")
                        }
                    }
                }

                loading -> {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }

                images.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text("相册里没有找到图片", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "可改用系统相册选择器试试",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(12.dp))
                        TextButton(onClick = { systemPicker.launch("image/*") }) {
                            Text("改用系统相册选择器")
                        }
                    }
                }

                else -> {
                    val selectedSet = selected.toSet()
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(images, key = { it.id }) { image ->
                            AlbumThumbCell(
                                image = image,
                                thumbnailCache = thumbnailCache,
                                selectedIndex = selected.indexOf(image.id).takeIf { image.id in selectedSet } ?: -1,
                                onClick = {
                                    if (image.id in selectedSet) selected.remove(image.id)
                                    else selected.add(image.id)
                                }
                            )
                        }
                    }
                }
            }
        }

        if (granted && images.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 8.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            if (selected.size == images.size) {
                                selected.clear()
                            } else {
                                selected.clear()
                                selected.addAll(images.map { it.id })
                            }
                        }) {
                            Text(if (selected.size == images.size) "取消全选" else "全选")
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "已选 ${selected.size} / ${images.size} 张",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = {
                            val chosen = images.filter { it.id in selected }.map { it.uri }
                            if (chosen.isNotEmpty()) onConfirm(chosen)
                        },
                        enabled = selected.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("加密所选图片（${selected.size} 张）")
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumThumbCell(
    image: AlbumImage,
    thumbnailCache: LruCache<Long, ImageBitmap>,
    selectedIndex: Int,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var thumb by remember(image.id) { mutableStateOf<ImageBitmap?>(thumbnailCache.get(image.id)) }

    LaunchedEffect(image.id) {
        if (thumb == null) {
            val bitmap = MediaAlbumService.loadThumbnail(context, image.uri)
            val imageBitmap = bitmap?.asImageBitmap()
            if (imageBitmap != null) {
                thumbnailCache.put(image.id, imageBitmap)
                thumb = imageBitmap
            }
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!,
                contentDescription = image.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center).size(20.dp),
                strokeWidth = 2.dp
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(
                    if (selectedIndex >= 0) MaterialTheme.colorScheme.primary
                    else Color.Black.copy(alpha = 0.35f)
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
                    .border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
            )
        }
    }
}
