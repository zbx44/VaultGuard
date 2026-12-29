package com.vaultguard.app.ui.vault

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddAPhoto
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.vaultguard.app.core.ai.ItemExtraction
import com.vaultguard.app.core.media.NoteImageProcessor
import com.vaultguard.app.core.model.CustomField
import com.vaultguard.app.core.model.FieldKind
import com.vaultguard.app.core.model.ItemType
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.VaultItem
import com.vaultguard.app.core.util.GeneratorOptions
import com.vaultguard.app.core.util.PasswordTools
import com.vaultguard.app.core.util.TotpGenerator
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.AppOutlinedButton
import com.vaultguard.app.ui.common.ConfirmDialog
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.common.LocalExternalLaunchNotifier
import com.vaultguard.app.ui.common.PillBadge
import com.vaultguard.app.ui.common.SectionCard
import com.vaultguard.app.ui.common.VaultTextField
import com.vaultguard.app.ui.media.AlbumPickerScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

@Composable
fun ItemDetailScreen(
    item: VaultItem,
    noteEntries: List<MediaEntry> = emptyList(),
    loadNoteImage: suspend (String, Boolean) -> ImageBitmap? = { _, _ -> null },
    onOpenNoteImage: (Int) -> Unit = {},
    onCopy: (String, String) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    var reveal by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val fields = remember(item) { fieldsFor(item) }
    val visual = typeVisual(item.type)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 顶部摘要卡：类型图标 + 标题 + 类型标签
        Card(
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconTile(
                    icon = visual.icon,
                    size = 52.dp,
                    iconSize = 26.dp,
                    container = visual.container,
                    tint = visual.tint,
                    shape = RoundedCornerShape(16.dp)
                )
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = item.title.ifBlank { "未命名条目" },
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(8.dp))
                    PillBadge(text = item.type.displayName)
                }
            }
        }

        if (item.type == ItemType.OTP && item.otpSecret.isNotBlank()) {
            TotpCard(item = item, onCopy = onCopy)
        }

        if (fields.any { it.secret && it.value.isNotBlank() }) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (reveal) "保密字段已显示" else "保密字段默认隐藏",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { reveal = !reveal }) {
                    Icon(
                        imageVector = if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (reveal) "隐藏保密字段" else "显示保密字段")
                }
            }
        }

        fields.forEach { field ->
            if (field.value.isBlank()) return@forEach
            val hidden = field.secret && !reveal
            InfoCard(
                label = field.label,
                value = if (hidden) "••••••••••••" else field.value,
                masked = hidden,
                onCopy = { onCopy(field.value, field.label) }
            )
        }
        item.customFields.forEach { field ->
            if (field.label.isBlank() && field.value.isBlank()) return@forEach
            val hidden = field.kind == FieldKind.SECRET && !reveal
            InfoCard(
                label = field.label.ifBlank { "自定义字段" },
                value = if (hidden) "••••••••••••" else field.value,
                masked = hidden,
                onCopy = { onCopy(field.value, field.label) }
            )
        }
        SectionCard("图片备注（${noteEntries.size}）") {
            if (noteEntries.isEmpty()) {
                Text(
                    text = "暂无图片备注。编辑条目时可以从相册多选或拍照添加，保存后自动加密。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                var flatIndex = 0
                noteEntries.chunked(3).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        row.forEach { entry ->
                            val index = flatIndex++
                            NoteThumbnail(
                                key = "detail:${entry.id}",
                                load = { loadNoteImage(entry.id, true) },
                                onClick = { onOpenNoteImage(index) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                Text(
                    text = "点按缩略图可放大查看、下载到系统相册或删除。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppButton(
                text = "编辑",
                onClick = onEdit,
                modifier = Modifier.weight(1f)
            )
            AppOutlinedButton(
                text = "删除",
                onClick = { showDeleteConfirm = true },
                icon = Icons.Rounded.Delete,
                danger = true,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(8.dp))
    }

    if (showDeleteConfirm) {
        ConfirmDialog(
            title = "删除该条目？",
            message = if (noteEntries.isNotEmpty()) {
                "删除后密文会立即从保险箱文件中移除，绑定的 ${noteEntries.size} 张图片备注也会一并删除，无法恢复。"
            } else {
                "删除后密文会立即从保险箱文件中移除，无法恢复。"
            },
            confirmText = "删除",
            danger = true,
            onConfirm = { showDeleteConfirm = false; onDelete() },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}

@Composable
private fun TotpCard(item: VaultItem, onCopy: (String, String) -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000L)
        }
    }
    val period = item.otpPeriod.coerceIn(15, 120)
    val code = remember(item.otpSecret, period, item.otpDigits, item.otpAlgorithm, now / 1000L) {
        TotpGenerator.generate(
            secretBase32 = item.otpSecret,
            period = period,
            digits = item.otpDigits,
            algorithm = item.otpAlgorithm,
            timeMillis = now
        )
    }
    val remaining = TotpGenerator.secondsRemaining(period, now)

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "当前动态口令",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                )
                Spacer(Modifier.weight(1f))
                if (code != null) {
                    IconButton(onClick = { onCopy(code, "动态口令") }) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "复制动态口令",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
            Text(
                text = code ?: "密钥格式无效，请填写 Base32 密钥",
                style = MaterialTheme.typography.headlineMedium.copy(letterSpacing = 3.sp),
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            if (code != null) {
                // 倒计时进度条（自绘轨道，避免不同版本进度条默认样式差异）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.14f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(remaining.toFloat() / period)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(3.dp))
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
                Text(
                    text = "$remaining 秒后刷新 · ${item.otpAlgorithm} · ${item.otpDigits} 位 · 每 $period 秒",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                )
            }
        }
    }
}

@Composable
private fun InfoCard(
    label: String,
    value: String,
    masked: Boolean = false,
    onCopy: (() -> Unit)? = null
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (onCopy != null) {
                    IconButton(onClick = onCopy) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "复制$label",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
            Text(
                text = value,
                style = if (masked) {
                    MaterialTheme.typography.bodyLarge.copy(letterSpacing = 1.5.sp)
                } else {
                    MaterialTheme.typography.bodyLarge
                },
                color = if (masked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(end = 8.dp)
            )
        }
    }
}

@Composable
fun ItemEditorScreen(
    initial: VaultItem?,
    loadNoteImage: suspend (String, String, Boolean) -> ImageBitmap?,
    onMessage: (String) -> Unit,
    onRecognizeImage: suspend (stagedUri: Uri?, itemId: String?, imageId: String?) -> ItemExtraction,
    onSave: (VaultItem, List<Uri>, List<String>, List<File>) -> Unit,
    onCancel: () -> Unit,
    aiAvailable: Boolean = true
) {
    val context = LocalContext.current
    val externalNotifier = LocalExternalLaunchNotifier.current
    val scope = rememberCoroutineScope()
    var item by remember(initial) { mutableStateOf(initial ?: VaultItem()) }
    var reveal by remember { mutableStateOf(false) }
    var recognizing by remember { mutableStateOf(false) }
    var generatorKey by remember { mutableStateOf<String?>(null) }
    val initialNoteIds = remember(initial) { initial?.noteImageIds.orEmpty() }
    val stagedUris = remember { mutableStateListOf<Uri>() }
    val removedNoteIds = remember { mutableStateListOf<String>() }
    val cameraFiles = remember { mutableStateMapOf<String, File>() }
    var showAlbumPicker by remember { mutableStateOf(false) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    val takePictureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { ok ->
        val uri = pendingCameraUri
        if (ok && uri != null) {
            stagedUris.add(uri)
        } else if (uri != null) {
            cameraFiles.remove(uri.toString())?.let { runCatching { it.delete() } }
        }
        pendingCameraUri = null
    }
    // 未保存就离开编辑页时清理拍照临时文件（相册 URI 无需处理）
    DisposableEffect(Unit) {
        onDispose {
            cameraFiles.values.forEach { runCatching { it.delete() } }
        }
    }
    // 注意：不能 remember(item.type) 缓存字段列表——否则输入后字段仍持有旧值，
    // 重组时会把输入框内容重置为空，表现为“无法输入”
    val fields = fieldsFor(item)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard("条目类型") {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ItemType.SELECTABLE.forEach { type ->
                    FilterChip(
                        selected = item.type == type,
                        onClick = {
                            item = item.copy(type = type)
                            generatorKey = null
                            reveal = false
                        },
                        label = { Text(type.displayName) },
                        shape = RoundedCornerShape(10.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                        )
                    )
                }
            }
            VaultTextField(
                value = item.title,
                onValueChange = { item = item.copy(title = it) },
                label = "标题 *",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
            )
        }

        SectionCard("详细信息") {
            fields.forEach { field ->
                if (field.choices.isNotEmpty()) {
                    Text(field.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        field.choices.forEach { choice ->
                            FilterChip(
                                selected = field.value == choice,
                                onClick = { item = updateField(item, field.key, choice) },
                                label = { Text(choice) },
                                shape = RoundedCornerShape(10.dp),
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                                )
                            )
                        }
                    }
                } else {
                    VaultTextField(
                        value = field.value,
                        onValueChange = { item = updateField(item, field.key, it) },
                        label = field.label,
                        singleLine = !field.multiline,
                        visualTransformation = if (field.secret && !reveal) {
                            PasswordVisualTransformation()
                        } else VisualTransformation.None,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = when {
                                field.key == "cardNumber" || field.key == "idNumber" -> KeyboardType.Number
                                field.secret -> KeyboardType.Password
                                else -> KeyboardType.Text
                            },
                            imeAction = if (field.multiline) ImeAction.Default else ImeAction.Next
                        ),
                        trailingIcon = if (field.secret || field.canGenerate) {
                            {
                                Row {
                                    if (field.canGenerate) {
                                        IconButton(onClick = {
                                            generatorKey = if (generatorKey == field.key) null else field.key
                                        }) {
                                            Text(
                                                text = "生成",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    if (field.secret) {
                                        IconButton(onClick = { reveal = !reveal }) {
                                            Icon(
                                                if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                                contentDescription = "显示或隐藏",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        } else null
                    )
                    if (generatorKey == field.key) {
                        GeneratorPanel(onGenerated = { generated ->
                            item = updateField(item, field.key, generated)
                            reveal = true
                            generatorKey = null
                        })
                    }
                }
            }
        }

        SectionCard("自定义字段") {
            item.customFields.forEachIndexed { index, field ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = field.label,
                            onValueChange = { value ->
                                item = item.copy(
                                    customFields = item.customFields.toMutableList().also { it[index] = field.copy(label = value) }
                                )
                            },
                            label = { Text("字段名") },
                            modifier = Modifier.weight(0.9f),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = field.value,
                            onValueChange = { value ->
                                item = item.copy(
                                    customFields = item.customFields.toMutableList().also { it[index] = field.copy(value = value) }
                                )
                            },
                            label = { Text("内容") },
                            modifier = Modifier.weight(1.1f),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )
                        IconButton(onClick = {
                            item = item.copy(customFields = item.customFields.toMutableList().also { it.removeAt(index) })
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "删除字段",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "保密字段（默认隐藏，点按显示）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = field.kind == FieldKind.SECRET,
                            onCheckedChange = { checked ->
                                item = item.copy(
                                    customFields = item.customFields.toMutableList().also {
                                        it[index] = field.copy(kind = if (checked) FieldKind.SECRET else FieldKind.TEXT)
                                    }
                                )
                            }
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            TextButton(onClick = {
                item = item.copy(customFields = item.customFields + CustomField("", ""))
            }) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("添加自定义字段")
            }
        }

        SectionCard("图片备注") {
            Text(
                text = "每个条目可添加多张图片备注（如银行卡卡面、证件照片）。保存时加密写入，自动去除 EXIF 与定位信息，长边压缩到 2048。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val visibleExisting = initialNoteIds.filterNot { it in removedNoteIds }
            if (visibleExisting.isNotEmpty() || stagedUris.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    visibleExisting.forEach { imageId ->
                        NoteThumbnail(
                            key = "edit:existing:$imageId",
                            load = { loadNoteImage(item.id, imageId, true) },
                            onRemove = { removedNoteIds.add(imageId) },
                            modifier = Modifier.size(96.dp)
                        )
                    }
                    stagedUris.forEachIndexed { index, uri ->
                        NoteThumbnail(
                            key = "edit:staged:$index:$uri",
                            load = { NoteImageProcessor.loadLocalThumbnail(context, uri)?.asImageBitmap() },
                            onRemove = {
                                val removed = stagedUris.removeAt(index)
                                cameraFiles.remove(removed.toString())?.let { runCatching { it.delete() } }
                            },
                            modifier = Modifier.size(96.dp)
                        )
                    }
                }
            } else {
                Text(
                    text = "尚未添加图片备注",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AppButton(
                text = when {
                    recognizing -> "正在识别图片（首次需加载模型）…"
                    !aiAvailable -> "AI 识别图片并填写条目（AI 不可用）"
                    else -> "AI 识别图片并填写条目"
                },
                icon = Icons.Rounded.AutoAwesome,
                onClick = {
                    if (recognizing) return@AppButton
                    if (!aiAvailable) {
                        onMessage("本地 AI 当前不可用，请到「设置 → 本地 AI 性能自检」重新检测")
                        return@AppButton
                    }
                    val staged = stagedUris.lastOrNull()
                    val existing = visibleExisting.lastOrNull()
                    if (staged == null && existing == null) {
                        onMessage("请先添加一张图片备注")
                        return@AppButton
                    }
                    scope.launch {
                        recognizing = true
                        val outcome = runCatching {
                            onRecognizeImage(
                                staged,
                                if (staged == null) item.id else null,
                                if (staged == null) existing else null
                            )
                        }
                        recognizing = false
                        outcome.onSuccess { extraction ->
                            item = applyExtraction(item, extraction, isNew = initial == null)
                            onMessage("已根据图片自动填写，请核对后保存")
                        }.onFailure { t ->
                            onMessage("识别失败：${t.message ?: "未知错误"}")
                        }
                    }
                },
                enabled = !recognizing && aiAvailable && (visibleExisting.isNotEmpty() || stagedUris.isNotEmpty()),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "会自动识别最新一张备注图片（账号截图、银行卡卡面、证件或其他备注）并填写类型与字段；请核对后再保存，原始图片不会上传。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppOutlinedButton(
                    text = "从相册添加",
                    onClick = { showAlbumPicker = true },
                    icon = Icons.Rounded.PhotoLibrary,
                    modifier = Modifier.weight(1f)
                )
                AppOutlinedButton(
                    text = "拍照",
                    onClick = {
                        val dir = File(context.cacheDir, "note-camera").apply { mkdirs() }
                        val file = File(dir, "note-${UUID.randomUUID()}.jpg")
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file
                        )
                        cameraFiles[uri.toString()] = file
                        pendingCameraUri = uri
                        externalNotifier.onLaunch()
                        takePictureLauncher.launch(uri)
                    },
                    icon = Icons.Rounded.AddAPhoto,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppOutlinedButton(
                text = "取消",
                onClick = {
                    cameraFiles.values.forEach { runCatching { it.delete() } }
                    onCancel()
                },
                modifier = Modifier.weight(1f)
            )
            AppButton(
                text = "保存",
                onClick = {
                    onSave(
                        item.copy(title = item.title.ifBlank { "未命名条目" }),
                        stagedUris.toList(),
                        removedNoteIds.toList(),
                        cameraFiles.values.toList()
                    )
                },
                enabled = item.title.isNotBlank(),
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(8.dp))
    }

    if (showAlbumPicker) {
        Dialog(
            onDismissRequest = { showAlbumPicker = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "选择备注图片",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { showAlbumPicker = false }) {
                            Icon(Icons.Rounded.Close, contentDescription = "关闭")
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        AlbumPickerScreen(
                            onConfirm = { uris ->
                                stagedUris.addAll(uris)
                                showAlbumPicker = false
                            },
                            onMessage = onMessage,
                            confirmLabel = "添加所选图片",
                            hintText = "所选照片将在保存条目时加密写入，不会删除相册原图。"
                        )
                    }
                }
            }
        }
    }
}

/** 把 AI 识别结果写回编辑中的条目：只覆盖识别到的非空字段，未识别到的保持原值 */
private fun applyExtraction(item: VaultItem, ex: ItemExtraction, isNew: Boolean = false): VaultItem {
    // 「其他备注」识别结果只写备注：编辑已有账号/银行卡/证件时不要把类型改成其他而隐藏原字段
    val applyType = ex.type != ItemType.CUSTOM || isNew
    var updated = if (applyType) item.copy(type = ex.type) else item
    if (ex.title.isNotBlank() && (applyType || item.title.isBlank())) updated = updated.copy(title = ex.title)
    when (ex.type) {
        ItemType.CARD -> {
            if (ex.bankName.isNotBlank()) updated = updated.copy(bankName = ex.bankName)
            if (ex.branchName.isNotBlank()) updated = updated.copy(branchName = ex.branchName)
            if (ex.cardNumber.isNotBlank()) updated = updated.copy(cardNumber = ex.cardNumber)
            if (ex.cardHolder.isNotBlank()) updated = updated.copy(cardHolder = ex.cardHolder)
        }
        ItemType.IDENTITY -> {
            if (ex.realName.isNotBlank()) updated = updated.copy(realName = ex.realName)
            if (ex.idNumber.isNotBlank()) updated = updated.copy(idNumber = ex.idNumber)
        }
        ItemType.CUSTOM, ItemType.SECURE_NOTE -> Unit
        else -> {
            if (ex.username.isNotBlank()) updated = updated.copy(username = ex.username)
            if (ex.password.isNotBlank()) updated = updated.copy(password = ex.password)
            if (ex.url.isNotBlank()) updated = updated.copy(url = ex.url)
        }
    }
    if (ex.note.isNotBlank()) {
        updated = updated.copy(note = if (item.note.isBlank()) ex.note else item.note.trimEnd() + "\n" + ex.note)
    }
    return updated
}

@Composable
private fun GeneratorPanel(onGenerated: (String) -> Unit) {
    var length by remember { mutableIntStateOf(PasswordTools.DEFAULT_GENERATOR_LENGTH) }
    var options by remember { mutableStateOf(GeneratorOptions(length = PasswordTools.DEFAULT_GENERATOR_LENGTH)) }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "安全密码生成器",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "长度：${length} 位（${PasswordTools.MIN_GENERATOR_LENGTH}–${PasswordTools.MAX_GENERATOR_LENGTH}）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = length.toFloat(),
                onValueChange = { length = it.roundToInt() },
                valueRange = PasswordTools.MIN_GENERATOR_LENGTH.toFloat()..PasswordTools.MAX_GENERATOR_LENGTH.toFloat(),
                steps = PasswordTools.MAX_GENERATOR_LENGTH - PasswordTools.MIN_GENERATOR_LENGTH - 1
            )
            OptionSwitch("大写字母", options.upper) { options = options.copy(upper = it) }
            OptionSwitch("小写字母", options.lower) { options = options.copy(lower = it) }
            OptionSwitch("数字", options.digits) { options = options.copy(digits = it) }
            OptionSwitch("符号", options.symbols) { options = options.copy(symbols = it) }
            OptionSwitch("排除易混淆字符", options.excludeAmbiguous) {
                options = options.copy(excludeAmbiguous = it)
            }
            AppButton(
                text = "生成并填入",
                onClick = { onGenerated(PasswordTools.generate(options.copy(length = length))) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun OptionSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private data class TypeVisual(val icon: ImageVector, val container: Color, val tint: Color)

@Composable
private fun typeVisual(type: ItemType): TypeVisual = when (type) {
    ItemType.PASSWORD -> TypeVisual(
        Icons.Rounded.Password,
        MaterialTheme.colorScheme.primaryContainer,
        MaterialTheme.colorScheme.onPrimaryContainer
    )
    ItemType.CARD -> TypeVisual(
        Icons.Rounded.CreditCard,
        MaterialTheme.colorScheme.secondaryContainer,
        MaterialTheme.colorScheme.onSecondaryContainer
    )
    ItemType.IDENTITY -> TypeVisual(
        Icons.Rounded.Badge,
        MaterialTheme.colorScheme.tertiaryContainer,
        MaterialTheme.colorScheme.onTertiaryContainer
    )
    ItemType.OTP -> TypeVisual(
        Icons.Rounded.Timer,
        MaterialTheme.colorScheme.surfaceVariant,
        MaterialTheme.colorScheme.primary
    )
    ItemType.SECURE_NOTE, ItemType.CUSTOM -> TypeVisual(
        Icons.AutoMirrored.Rounded.Notes,
        MaterialTheme.colorScheme.surfaceVariant,
        MaterialTheme.colorScheme.onSurfaceVariant
    )
}
