package com.vaultguard.app.ui.vault

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.model.CustomField
import com.vaultguard.app.core.model.FieldKind
import com.vaultguard.app.core.model.ItemType
import com.vaultguard.app.core.model.VaultItem
import com.vaultguard.app.core.util.GeneratorOptions
import com.vaultguard.app.core.util.PasswordTools
import com.vaultguard.app.core.util.TotpGenerator
import com.vaultguard.app.ui.common.ConfirmDialog
import com.vaultguard.app.ui.common.VaultTextField
import kotlin.math.roundToInt

@Composable
fun ItemDetailScreen(
    item: VaultItem,
    onCopy: (String, String) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    var reveal by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val fields = remember(item) { fieldsFor(item) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        InfoCard(label = "标题", value = item.title.ifBlank { "未命名条目" }, onCopy = null)
        InfoCard(label = "类型", value = item.type.displayName, onCopy = null)

        if (item.type == ItemType.OTP && item.otpSecret.isNotBlank()) {
            TotpCard(item = item, onCopy = onCopy)
        }

        if (fields.any { it.secret && it.value.isNotBlank() }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("保密字段默认隐藏", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { reveal = !reveal }) {
                    Text(if (reveal) "隐藏保密字段" else "显示保密字段")
                }
            }
        }

        fields.forEach { field ->
            if (field.value.isBlank()) return@forEach
            val text = if (field.secret && !reveal) "••••••••••••" else field.value
            InfoCard(
                label = field.label,
                value = text,
                onCopy = { onCopy(field.value, field.label) }
            )
        }
        item.customFields.forEach { field ->
            val text = if (field.kind == FieldKind.SECRET && !reveal) "••••••••" else field.value
            InfoCard(
                label = field.label,
                value = text,
                onCopy = { onCopy(field.value, field.label) }
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onEdit, modifier = Modifier.weight(1f)) { Text("编辑") }
            OutlinedButton(onClick = { showDeleteConfirm = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.Delete, contentDescription = null)
                Text("  删除")
            }
        }
    }

    if (showDeleteConfirm) {
        ConfirmDialog(
            title = "删除该条目？",
            message = "删除后密文会立即从保险箱文件中移除，无法恢复。",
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
            kotlinx.coroutines.delay(1000L)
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

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("当前动态口令", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer)
                Spacer(Modifier.weight(1f))
                if (code != null) {
                    IconButton(onClick = { onCopy(code, "动态口令") }) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "复制动态口令",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
            }
            Text(
                text = code ?: "密钥格式无效，请填写 Base32 密钥",
                style = MaterialTheme.typography.headlineMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            if (code != null) {
                LinearProgressIndicator(
                    progress = { remaining.toFloat() / period },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "$remaining 秒后刷新 · ${item.otpAlgorithm} · ${item.otpDigits} 位 · 每 $period 秒",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}

@Composable
private fun InfoCard(label: String, value: String, onCopy: (() -> Unit)?) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                if (onCopy != null) {
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onCopy) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "复制$label")
                    }
                }
            }
            Text(value, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
fun ItemEditorScreen(
    initial: VaultItem?,
    onSave: (VaultItem) -> Unit,
    onCancel: () -> Unit
) {
    var item by remember(initial) { mutableStateOf(initial ?: VaultItem()) }
    var reveal by remember { mutableStateOf(false) }
    var generatorKey by remember { mutableStateOf<String?>(null) }
    val fields = remember(item.type) { fieldsFor(item) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("条目类型", style = MaterialTheme.typography.labelLarge)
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
                    label = { Text(type.displayName) }
                )
            }
        }
        VaultTextField(
            value = item.title,
            onValueChange = { item = item.copy(title = it) },
            label = "标题 *",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
        )

        fields.forEach { field ->
            if (field.choices.isNotEmpty()) {
                Text(field.label, style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    field.choices.forEach { choice ->
                        FilterChip(
                            selected = field.value == choice,
                            onClick = { item = updateField(item, field.key, choice) },
                            label = { Text(choice) }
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
                                        Text("生成", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                if (field.secret) {
                                    IconButton(onClick = { reveal = !reveal }) {
                                        Icon(
                                            if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = "显示或隐藏"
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

        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("自定义字段", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = {
                item = item.copy(customFields = item.customFields + CustomField("", ""))
            }) { Text("+ 添加") }
        }
        item.customFields.forEachIndexed { index, field ->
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
                    singleLine = true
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
                    singleLine = true
                )
                IconButton(onClick = {
                    item = item.copy(customFields = item.customFields.toMutableList().also { it.removeAt(index) })
                }) {
                    Icon(Icons.Rounded.Delete, contentDescription = "删除字段")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("保密字段", style = MaterialTheme.typography.labelSmall)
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
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("取消") }
            Button(
                onClick = { onSave(item.copy(title = item.title.ifBlank { "未命名条目" })) },
                enabled = item.title.isNotBlank(),
                modifier = Modifier.weight(1f)
            ) { Text("保存") }
        }
    }
}

@Composable
private fun GeneratorPanel(onGenerated: (String) -> Unit) {
    var length by remember { mutableIntStateOf(20) }
    var options by remember { mutableStateOf(GeneratorOptions()) }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("安全密码生成器", style = MaterialTheme.typography.titleSmall)
            Text("长度：${length} 位")
            Slider(
                value = length.toFloat(),
                onValueChange = { length = it.roundToInt() },
                valueRange = 8f..48f,
                steps = 40
            )
            OptionSwitch("大写字母", options.upper) { options = options.copy(upper = it) }
            OptionSwitch("小写字母", options.lower) { options = options.copy(lower = it) }
            OptionSwitch("数字", options.digits) { options = options.copy(digits = it) }
            OptionSwitch("符号", options.symbols) { options = options.copy(symbols = it) }
            OptionSwitch("排除易混淆字符", options.excludeAmbiguous) {
                options = options.copy(excludeAmbiguous = it)
            }
            Button(
                onClick = { onGenerated(PasswordTools.generate(options.copy(length = length))) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("生成并填入") }
        }
    }
}

@Composable
private fun OptionSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
