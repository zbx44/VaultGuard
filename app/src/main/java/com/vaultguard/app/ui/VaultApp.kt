package com.vaultguard.app.ui

import android.Manifest
import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vaultguard.app.core.ai.aiUnavailableReason
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.VaultItem
import com.vaultguard.app.core.storage.MediaAlbumService
import com.vaultguard.app.ui.chat.ChatHistoryScreen
import com.vaultguard.app.ui.chat.ChatPhotoPickerScreen
import com.vaultguard.app.ui.chat.ChatScreen
import com.vaultguard.app.ui.chat.ChatVaultFilePickerScreen
import com.vaultguard.app.ui.chat.ChatVaultImagePickerScreen
import com.vaultguard.app.ui.chat.ChatViewModel
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.ConfirmDialog
import com.vaultguard.app.ui.common.ExternalLaunchNotifier
import com.vaultguard.app.ui.common.LocalExternalLaunchNotifier
import com.vaultguard.app.ui.files.FilePreviewScreen
import com.vaultguard.app.ui.files.FilesListScreen
import com.vaultguard.app.ui.media.AlbumPickerScreen
import com.vaultguard.app.ui.media.DuplicateScreen
import com.vaultguard.app.ui.media.MediaGalleryScreen
import com.vaultguard.app.ui.media.MediaViewerScreen
import com.vaultguard.app.ui.media.NoteViewerScreen
import com.vaultguard.app.ui.media.OrganizeAlbumScreen
import com.vaultguard.app.ui.media.TrashScreen
import com.vaultguard.app.ui.media.VideoGalleryScreen
import com.vaultguard.app.ui.media.VideoPickerScreen
import com.vaultguard.app.ui.media.VideoPlayerScreen
import com.vaultguard.app.ui.notes.NoteEditorScreen
import com.vaultguard.app.ui.notes.NotesListScreen
import com.vaultguard.app.ui.settings.AuditLogScreen
import com.vaultguard.app.ui.settings.SettingsScreen
import com.vaultguard.app.ui.theme.BrandColors
import com.vaultguard.app.ui.uc.UcImportScreen
import com.vaultguard.app.ui.unlock.UnlockScreen
import com.vaultguard.app.ui.vault.ItemDetailScreen
import com.vaultguard.app.ui.vault.ItemEditorScreen
import com.vaultguard.app.ui.vault.VaultListScreen

private sealed interface Route {
    data object Unlock : Route
    data object Home : Route
    data object List : Route
    data object Notes : Route
    data class NoteEditor(val id: String?) : Route
    data object Files : Route
    /** 应用内文件查看：fromChat 为 true 时返回聊天首页，否则返回加密文件列表 */
    data class FilePreview(val id: String, val fromChat: Boolean = false) : Route
    data object Media : Route
    data object PickAlbum : Route
    data class MediaViewer(val index: Int) : Route
    data object Duplicates : Route
    data object Video : Route
    data object PickVideo : Route
    data class VideoPlayer(val id: String, val startMs: Long = 0L) : Route
    data class Detail(val id: String) : Route
    data class NoteViewer(val itemId: String, val index: Int) : Route
    data class Editor(val id: String?) : Route
    data object Settings : Route
    data object Trash : Route
    data object UcImport : Route
    data object ChatHistory : Route
    data object ChatPhotoPicker : Route
    data object ChatVaultImages : Route
    data object ChatVaultFiles : Route
    data object AuditLog : Route
    data object OrganizeAlbum : Route
}

private fun Route.parent(): Route? = when (this) {
    Route.Unlock, Route.Home -> null
    Route.List, Route.Notes, Route.Files, Route.Media, Route.Settings, Route.Video, Route.Trash, Route.UcImport, Route.ChatHistory, Route.ChatPhotoPicker, Route.ChatVaultImages, Route.ChatVaultFiles -> Route.Home
    Route.PickAlbum, Route.OrganizeAlbum -> Route.Media
    Route.AuditLog -> Route.Settings
    is Route.FilePreview -> if (fromChat) Route.Home else Route.Files
    is Route.MediaViewer, Route.Duplicates -> Route.Media
    Route.PickVideo, is Route.VideoPlayer -> Route.Video
    is Route.NoteViewer -> Route.Detail(itemId)
    is Route.NoteEditor -> Route.Notes
    is Route.Detail, is Route.Editor -> Route.List
}

private fun Route.title(): String = when (this) {
    Route.Unlock -> "私语"
    Route.Home -> "私语"
    Route.List -> "个人信息"
    Route.Notes -> "笔记"
    is Route.NoteEditor -> if (id == null) "新建笔记" else "编辑笔记"
    Route.Files -> "加密文件"
    is Route.FilePreview -> "查看文件"
    Route.Media -> "加密相册"
    Route.PickAlbum -> "选择相册图片"
    is Route.MediaViewer -> "查看图片"
    Route.Duplicates -> "重复图片检查"
    Route.OrganizeAlbum -> "整理相册"
    Route.Video -> "加密视频"
    Route.PickVideo -> "选择视频"
    is Route.VideoPlayer -> "播放视频"
    is Route.Detail -> "条目详情"
    is Route.NoteViewer -> "查看备注图片"
    is Route.Editor -> "编辑条目"
    Route.Settings -> "设置"
    Route.Trash -> "回收站"
    Route.UcImport -> "导入 UC 视频"
    Route.ChatHistory -> "聊天记录"
    Route.ChatPhotoPicker -> "选择照片"
    Route.ChatVaultImages -> "从加密相册选择"
    Route.ChatVaultFiles -> "从加密文件选择"
    Route.AuditLog -> "最近操作"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultApp(viewModel: VaultViewModel, activity: ComponentActivity) {
    val state by viewModel.uiState.collectAsState()
    val chatViewModel: ChatViewModel = viewModel()
    val chatState by chatViewModel.uiState.collectAsState()
    var route by remember { mutableStateOf<Route>(if (state.unlocked) Route.Home else Route.Unlock) }
    var pendingVideoTrash by remember { mutableStateOf<MediaEntry?>(null) }
    var albumTargetVideo by remember { mutableStateOf<MediaEntry?>(null) }
    var albumInput by remember { mutableStateOf("") }
    var pendingMediaDelete by remember { mutableStateOf<MediaEntry?>(null) }
    var pendingNoteDelete by remember { mutableStateOf<Pair<String, MediaEntry>?>(null) }
    var deleteIsVideo by remember { mutableStateOf(false) }
    var playerFullscreen by remember { mutableStateOf(false) }
    // 本地 AI 当前是否可用（性能自检预算非「不可用」档）；不可用时关闭所有 AI 入口
    val aiAvailable = state.aiProfile?.budget?.available == true
    // UC 批量导入进行中：只允许点击导入页顶部的「取消导入」，顶栏返回也一并禁用
    val ucImporting = route == Route.UcImport && state.ucProgress != null
    // 流式加密/导入进行中：返回键同样不响应，避免中途离开页面
    val backBlocked = ucImporting || state.progressText != null

    // 系统返回键：子页面逐级返回上一页，只有回到主页（Route.Home）时再按返回才退出应用；
    // 解锁页不拦截（直接退出应用），导入进行中则屏蔽返回键。
    BackHandler(enabled = backBlocked) { /* 导入进行中忽略返回 */ }
    BackHandler(enabled = route != Route.Unlock && route != Route.Home && !backBlocked) {
        val parent = route.parent()
        if (parent != null) {
            if (route is Route.VideoPlayer) playerFullscreen = false
            route = parent
        }
    }

    LaunchedEffect(state.unlocked) {
        if (!state.unlocked) {
            viewModel.clearImageCache()
            chatViewModel.onLocked()
            playerFullscreen = false
            route = Route.Unlock
        } else {
            chatViewModel.onUnlocked()
            if (route == Route.Unlock) {
                route = Route.Home
            }
        }
    }

    // 聊天里的写操作（新增条目 / 回收媒体等）后，进入/切换页面时刷新兜底入口的数据
    LaunchedEffect(route) {
        if (state.unlocked && route != Route.Unlock) viewModel.refresh()
    }

    // 离开播放页时复位全屏状态
    LaunchedEffect(route) {
        if (route !is Route.VideoPlayer) playerFullscreen = false
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.toast) {
        state.toast?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissToast()
        }
    }

    val deleteLauncher: ActivityResultLauncher<IntentSenderRequest> =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            viewModel.onAlbumDeleteResult(result.resultCode == Activity.RESULT_OK, deleteIsVideo)
        }

    // Android 9 保存到公共相册需要写权限；Android 10+ 走 MediaStore 无需申请
    var pendingDownload by remember { mutableStateOf<MediaEntry?>(null) }
    var pendingDownloadNoteItemId by remember { mutableStateOf<String?>(null) }
    val writePermissionLauncher: ActivityResultLauncher<String> =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val target = pendingDownload
            val noteItemId = pendingDownloadNoteItemId
            pendingDownload = null
            pendingDownloadNoteItemId = null
            if (granted && target != null) {
                when {
                    noteItemId != null -> viewModel.downloadNoteImage(activity, noteItemId, target)
                    target.isVideo -> viewModel.downloadVideo(activity, target)
                    else -> viewModel.downloadMediaImage(activity, target)
                }
            } else if (!granted) {
                viewModel.showToast("未授予存储权限，无法保存到系统相册")
            }
        }

    val view = LocalView.current
    // 解锁页和播放页是深色底，其余页面是浅色纸张底：同步切换状态栏 / 导航栏图标深浅
    SideEffect {
        val controller = WindowCompat.getInsetsController(activity.window, view)
        val lightBackground = route != Route.Unlock && route !is Route.VideoPlayer
        controller.isAppearanceLightStatusBars = lightBackground
        controller.isAppearanceLightNavigationBars = lightBackground
    }

    val externalNotifier = remember(viewModel) {
        ExternalLaunchNotifier { viewModel.onExternalLauncherStarted() }
    }
    // 文件页通过系统文件选择器（SAF）导入已有文件，可多选；只复制密文，不需要额外存储权限
    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importFiles(activity, uris)
    }
    // 文件下载：系统「另存为」选择保存位置（SAF CreateDocument），流式解密写入用户选定的位置
    var pendingFileDownload by remember { mutableStateOf<FileMeta?>(null) }
    val fileSaveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val target = pendingFileDownload
        pendingFileDownload = null
        if (uri != null && target != null) viewModel.downloadFile(activity, target, uri)
    }
    CompositionLocalProvider(LocalExternalLaunchNotifier provides externalNotifier) {
    Scaffold(
        containerColor = when (route) {
            Route.Unlock -> BrandColors.InkDeep
            is Route.VideoPlayer -> Color.Black
            else -> MaterialTheme.colorScheme.background
        },
        topBar = {
            if (route != Route.Unlock && route !is Route.VideoPlayer) {
                TopAppBar(
                    title = {
                        // 主页自带品牌标题，顶栏只保留右侧操作按钮
                        if (route != Route.Home) {
                            Text(
                                text = route.title(),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.background,
                        navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                        actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    navigationIcon = {
                        val parent = route.parent()
                        if (parent != null) {
                            IconButton(
                                onClick = { if (!ucImporting) route = parent },
                                enabled = !ucImporting
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                            }
                        }
                    },
                    actions = {
                        if (route == Route.Home || route == Route.List || route == Route.Notes || route == Route.Files) {
                            IconButton(onClick = { route = Route.Settings }) {
                                Icon(Icons.Rounded.Settings, contentDescription = "设置")
                            }
                        }
                        // 主页与列表页的立即锁定都放在顶栏，避免悬浮按钮遮挡聊天输入框/发送按钮
                        if (route == Route.Home || route == Route.List || route == Route.Notes || route == Route.Files) {
                            IconButton(onClick = { viewModel.lock() }) {
                                Icon(Icons.Rounded.Lock, contentDescription = "立即锁定")
                            }
                        }
                    }
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            when (route) {
                Route.List -> FloatingActionButton(
                    onClick = { route = Route.Editor(null) },
                    shape = RoundedCornerShape(18.dp),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 3.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "新增条目")
                }
                Route.Notes -> FloatingActionButton(
                    onClick = { route = Route.NoteEditor(null) },
                    shape = RoundedCornerShape(18.dp),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 3.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "新建笔记")
                }
                Route.Files -> FloatingActionButton(
                    onClick = {
                        externalNotifier.onLaunch()
                        filePickerLauncher.launch(arrayOf("*/*"))
                    },
                    shape = RoundedCornerShape(18.dp),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 3.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "导入文件")
                }
                else -> Unit
            }
        }
    ) { padding ->
        Box(Modifier.padding(padding)) {
            val currentRoute = route
            val current = when {
                currentRoute is Route.Detail && state.items.none { it.id == currentRoute.id } -> Route.List
                currentRoute is Route.MediaViewer && state.mediaEntries.isEmpty() -> Route.Media
                currentRoute is Route.VideoPlayer && state.videoEntries.none { it.id == currentRoute.id } -> Route.Video
                currentRoute is Route.NoteViewer && state.noteEntries[currentRoute.itemId].isNullOrEmpty() ->
                    Route.Detail(currentRoute.itemId)
                else -> currentRoute
            }
            when (current) {
                Route.Unlock -> UnlockScreen(
                    isSetup = !state.initialized,
                    busy = state.busy,
                    lockedOutUntil = state.lockedOutUntil,
                    failedAttempts = state.failedAttempts,
                    onCreate = { pwd -> viewModel.createVault(pwd) { ok -> if (ok) route = Route.Home } },
                    onUnlock = { pwd -> viewModel.unlockWithPassword(pwd) { ok -> if (ok) route = Route.Home } }
                )

                Route.Home -> ChatScreen(
                    state = chatState,
                    onInputChange = { chatViewModel.onInputChange(it) },
                    onSend = { chatViewModel.send() },
                    onAttachImage = { uri, tempFile -> chatViewModel.attachImage(uri, tempFile) },
                    onClearAttachment = { chatViewModel.clearAttachment() },
                    onOpenPhotoPicker = { route = Route.ChatPhotoPicker },
                    onOpenVaultImagePicker = { route = Route.ChatVaultImages },
                    onOpenVaultFilePicker = { route = Route.ChatVaultFiles },
                    onOpenHistory = { route = Route.ChatHistory },
                    onConfirm = { chatViewModel.confirm(it) },
                    onCancel = { chatViewModel.cancel(it) },
                    onMediaAction = { tool, ids, album, tags ->
                        chatViewModel.prepareMediaAction(tool, ids, album, tags)
                    },
                    onCopy = { text, label -> viewModel.copyToClipboard(activity, text, label) },
                    loadPhoto = { id, thumbnail -> chatViewModel.loadPhoto(id, thumbnail) },
                    loadVideoThumb = { id -> chatViewModel.loadVideoThumb(id) },
                    onOpenItem = { id -> route = Route.Detail(id) },
                    onOpenMedia = { item, tMs ->
                        if (item.isVideo) {
                            route = Route.VideoPlayer(item.id, tMs)
                        } else {
                            val index = state.mediaEntries.indexOfFirst { it.id == item.id }
                            if (index >= 0) {
                                route = Route.MediaViewer(index)
                            } else {
                                viewModel.showToast("这张图片可能已被移入回收站或删除")
                            }
                        }
                    },
                    onOpenItems = { route = Route.List },
                    onOpenNotes = { route = Route.Notes },
                    onOpenNote = { id -> route = Route.NoteEditor(id) },
                    onOpenFiles = {
                        viewModel.setFileFolder("")
                        route = Route.Files
                    },
                    onOpenFile = { file ->
                        route = Route.FilePreview(file.id, fromChat = true)
                    },
                    onOpenMediaGallery = { route = Route.Media },
                    onOpenVideos = { route = Route.Video },
                    onOpenTrash = { route = Route.Trash },
                    aiAvailable = aiAvailable,
                    aiUnavailableReason = aiUnavailableReason(
                        state.aiProfile,
                        state.llmStatus.installed,
                        state.aiChecking
                    )
                )

                Route.ChatHistory -> ChatHistoryScreen(
                    entries = chatState.history,
                    busy = chatState.thinking,
                    onClear = { chatViewModel.clearHistory() }
                )

                Route.ChatPhotoPicker -> ChatPhotoPickerScreen(
                    onPick = { uri ->
                        chatViewModel.attachImage(uri, null)
                        route = Route.Home
                    },
                    onMessage = { viewModel.showToast(it) }
                )

                Route.ChatVaultImages -> ChatVaultImagePickerScreen(
                    loadImages = { chatViewModel.loadVaultImages() },
                    loadThumb = { id -> chatViewModel.loadVaultImageThumb(id) },
                    onPick = { entry ->
                        chatViewModel.attachVaultImage(entry.id)
                        route = Route.Home
                    },
                    onMessage = { viewModel.showToast(it) }
                )

                Route.ChatVaultFiles -> ChatVaultFilePickerScreen(
                    loadFiles = { chatViewModel.loadVaultFiles() },
                    onPick = { meta ->
                        chatViewModel.attachVaultFile(meta.id)
                        route = Route.Home
                    },
                    onMessage = { viewModel.showToast(it) }
                )

                Route.List -> VaultListScreen(
                    items = state.items,
                    onOpenItem = { id -> route = Route.Detail(id) },
                    onAddItem = { route = Route.Editor(null) }
                )

                Route.Notes -> NotesListScreen(
                    notes = state.notes,
                    busy = state.busy,
                    onOpen = { id -> route = Route.NoteEditor(id) },
                    onDelete = { meta -> viewModel.deleteNote(meta.id) },
                    onSearch = { query -> viewModel.searchNotesForUi(query) }
                )

                is Route.NoteEditor -> {
                    val noteMeta = state.notes.firstOrNull { it.id == current.id }
                    NoteEditorScreen(
                        noteId = current.id,
                        busy = state.busy,
                        loadNote = { id -> viewModel.loadNoteForEdit(id) },
                        onSave = { id, title, content, tags ->
                            viewModel.saveNote(id, title, content, tags) { route = Route.Notes }
                        },
                        onDelete = { id -> viewModel.deleteNote(id) { route = Route.Notes } },
                        onBack = { route = Route.Notes },
                        aiSummary = noteMeta?.aiSummary.orEmpty(),
                        aiTags = noteMeta?.aiTags.orEmpty(),
                        onGenerateDigest = { id -> viewModel.generateNoteDigest(id) }
                    )
                }

                Route.Files -> FilesListScreen(
                    files = state.files,
                    currentFolder = state.fileFolder,
                    busy = state.busy,
                    onOpenFolder = { folder -> viewModel.setFileFolder(folder) },
                    onImport = {
                        externalNotifier.onLaunch()
                        filePickerLauncher.launch(arrayOf("*/*"))
                    },
                    onView = { meta -> route = Route.FilePreview(meta.id) },
                    onDownload = { meta ->
                        pendingFileDownload = meta
                        fileSaveLauncher.launch(meta.name)
                    },
                    onRename = { meta, name -> viewModel.renameFileEntry(meta.id, name) },
                    onMove = { meta, folder -> viewModel.moveFileEntry(meta.id, folder) },
                    onDelete = { meta -> viewModel.deleteFileEntry(meta.id) },
                    onSearch = { query -> viewModel.searchFilesForUi(query) }
                )

                is Route.FilePreview -> {
                    LaunchedEffect(current.id) { viewModel.loadFilePreview(current.id) }
                    val previewMeta = state.files.firstOrNull { it.id == current.id }
                    FilePreviewScreen(
                        preview = state.filePreview,
                        name = state.filePreviewName.ifBlank { previewMeta?.name.orEmpty() },
                        loading = state.filePreviewLoading,
                        onDownload = {
                            val meta = previewMeta ?: state.files.firstOrNull { it.id == current.id }
                            if (meta != null) {
                                pendingFileDownload = meta
                                fileSaveLauncher.launch(meta.name)
                            } else {
                                viewModel.showToast("找不到这个文件（可能已移入回收站）")
                            }
                        },
                        busy = state.busy,
                        aiSummary = previewMeta?.aiSummary.orEmpty(),
                        aiTags = previewMeta?.aiTags.orEmpty(),
                        onGenerateDigest = { viewModel.generateFileDigest(current.id) }
                    )
                }

                Route.Media -> MediaGalleryScreen(
                    entries = state.mediaEntries,
                    busy = state.busy,
                    loadThumbnail = { id -> viewModel.loadImage(id, thumbnail = true) },
                    onPickClick = { route = Route.PickAlbum },
                    onOpen = { index -> route = Route.MediaViewer(index) },
                    onDelete = { entry -> viewModel.deleteMediaImage(entry.id) {} },
                    onScanDuplicates = {
                        viewModel.scanDuplicates()
                        route = Route.Duplicates
                    },
                    onAnalyzeAll = { force -> viewModel.analyzeGalleryImages(force) },
                    onOrganize = { route = Route.OrganizeAlbum },
                    aiAvailable = aiAvailable,
                    photoVerticalSwipe = state.photoVerticalSwipe,
                    onPhotoVerticalSwipeChange = { viewModel.setPhotoVerticalSwipe(it) }
                )

                Route.OrganizeAlbum -> OrganizeAlbumScreen(
                    entries = state.mediaEntries,
                    busy = state.busy,
                    loadThumbnail = { id -> viewModel.loadImage(id, thumbnail = true) },
                    onSetAlbum = { ids, album -> viewModel.setMediaAlbum(ids, album) },
                    onAddTags = { ids, tags -> viewModel.addMediaTags(ids, tags) },
                    onTrash = { ids -> viewModel.trashMediaEntries(ids) }
                )

                Route.Duplicates -> DuplicateScreen(
                    groups = state.duplicateGroups ?: emptyList(),
                    busy = state.busy,
                    loadThumbnail = { id -> viewModel.loadImage(id, thumbnail = true) },
                    onDeleteSelected = { ids -> viewModel.deleteDuplicateImages(ids) }
                )

                Route.PickAlbum -> AlbumPickerScreen(
                    onConfirm = { uris ->
                        route = Route.Media
                        viewModel.pickAndEncryptImages(activity, uris) { pending ->
                            deleteIsVideo = false
                            deleteLauncher.launch(IntentSenderRequest.Builder(pending).build())
                        }
                    },
                    onMessage = { viewModel.showToast(it) }
                )

                Route.Video -> VideoGalleryScreen(
                    entries = state.videoEntries,
                    busy = state.busy,
                    loadThumbnail = { id -> viewModel.loadVideoThumbnail(id) },
                    onPickClick = { route = Route.PickVideo },
                    onOpen = { entry -> route = Route.VideoPlayer(entry.id) },
                    onDelete = { entry -> viewModel.deleteVideo(entry.id) {} },
                    onImportUc = { route = Route.UcImport },
                    videoIndexes = state.videoIndexes,
                    onStartIndex = { entry -> viewModel.startVideoIndex(entry) },
                    onPauseIndex = { id -> viewModel.pauseVideoIndex(id) },
                    onReindex = { entry -> viewModel.reindexVideo(entry) },
                    onDeleteIndex = { id -> viewModel.deleteVideoIndex(id) }
                )

                Route.PickVideo -> VideoPickerScreen(
                    onConfirm = { uris ->
                        route = Route.Video
                        viewModel.pickAndEncryptVideos(activity, uris) { pending ->
                            deleteIsVideo = true
                            deleteLauncher.launch(IntentSenderRequest.Builder(pending).build())
                        }
                    },
                    onMessage = { viewModel.showToast(it) }
                )

                is Route.VideoPlayer -> {
                    val entry = state.videoEntries.firstOrNull { it.id == current.id }
                    if (entry != null) {
                        VideoPlayerScreen(
                            entry = entry,
                            dataSourceFactory = viewModel.videoDataSourceFactory(entry.id),
                            fullscreen = playerFullscreen,
                            startPositionMs = current.startMs,
                            onToggleFullscreen = { playerFullscreen = !playerFullscreen },
                            onBack = {
                                playerFullscreen = false
                                route = Route.Video
                            },
                            onAddToAlbum = {
                                albumInput = entry.album
                                albumTargetVideo = entry
                            },
                            onTrash = { pendingVideoTrash = entry },
                            onDownload = {
                                if (MediaAlbumService.hasGalleryWritePermission(activity)) {
                                    viewModel.downloadVideo(activity, entry)
                                } else {
                                    pendingDownload = entry
                                    pendingDownloadNoteItemId = null
                                    writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                }
                            },
                            onMessage = { viewModel.showToast(it) },
                            videoIndex = state.videoIndexes[entry.id],
                            aiAvailable = aiAvailable,
                            onStartIndex = { viewModel.startVideoIndex(entry) },
                            onPauseIndex = { viewModel.pauseVideoIndex(entry.id) },
                            onReindex = { viewModel.reindexVideo(entry) },
                            onUpdateTags = { tags -> viewModel.updateVideoTags(entry, tags) }
                        )
                    }
                }

                is Route.MediaViewer -> MediaViewerScreen(
                    entries = state.mediaEntries,
                    initialIndex = current.index,
                    busy = state.busy,
                    loadImage = { id -> viewModel.loadImage(id, thumbnail = false) },
                    onDownload = { entry ->
                        if (MediaAlbumService.hasGalleryWritePermission(activity)) {
                            viewModel.downloadMediaImage(activity, entry)
                        } else {
                            pendingDownload = entry
                            pendingDownloadNoteItemId = null
                            writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        }
                    },
                    onDelete = { pendingMediaDelete = it },
                    onAnalyze = { entry -> viewModel.analyzeGalleryImage(entry) },
                    vertical = state.photoVerticalSwipe,
                    aiAvailable = aiAvailable
                )

                is Route.Detail -> {
                    val item: VaultItem = state.items.first { it.id == current.id }
                    ItemDetailScreen(
                        item = item,
                        noteEntries = state.noteEntries[item.id].orEmpty(),
                        loadNoteImage = { imageId, thumbnail ->
                            viewModel.loadNoteImage(item.id, imageId, thumbnail)
                        },
                        onOpenNoteImage = { index -> route = Route.NoteViewer(item.id, index) },
                        onCopy = { text, label -> viewModel.copyToClipboard(activity, text, label) },
                        onEdit = { route = Route.Editor(item.id) },
                        onDelete = {
                            viewModel.deleteItem(item.id) { route = Route.List }
                        }
                    )
                }

                is Route.NoteViewer -> {
                    val notes = state.noteEntries[current.itemId].orEmpty()
                    NoteViewerScreen(
                        entries = notes,
                        initialIndex = current.index,
                        busy = state.busy,
                        loadImage = { imageId ->
                            viewModel.loadNoteImage(current.itemId, imageId, thumbnail = false)
                        },
                        onDownload = { entry ->
                            if (MediaAlbumService.hasGalleryWritePermission(activity)) {
                                viewModel.downloadNoteImage(activity, current.itemId, entry)
                            } else {
                                pendingDownload = entry
                                pendingDownloadNoteItemId = current.itemId
                                writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            }
                        },
                        onDelete = { entry -> pendingNoteDelete = current.itemId to entry },
                        onAiDescribe = { entry -> viewModel.describeNoteImage(current.itemId, entry.id) },
                        aiAvailable = aiAvailable
                    )
                }

                is Route.Editor -> {
                    val initial = state.items.firstOrNull { it.id == current.id }
                    ItemEditorScreen(
                        initial = initial,
                        loadNoteImage = { itemId, imageId, thumbnail ->
                            viewModel.loadNoteImage(itemId, imageId, thumbnail)
                        },
                        onMessage = { viewModel.showToast(it) },
                        onRecognizeImage = { stagedUri, itemId, imageId ->
                            viewModel.recognizeNoteForItem(activity, stagedUri, itemId, imageId)
                        },
                        onSave = { item, newUris, removedIds, tempFiles ->
                            viewModel.saveItem(activity, item, newUris, removedIds, tempFiles) {
                                route = Route.List
                            }
                        },
                        onCancel = { route = Route.List },
                        aiAvailable = aiAvailable
                    )
                }

                Route.Trash -> TrashScreen(
                    entries = state.trashEntries,
                    busy = state.busy,
                    loadThumbnail = { id ->
                        val entry = state.trashEntries.firstOrNull { it.id == id }
                        if (entry?.isVideo == true) {
                            viewModel.loadVideoThumbnail(id)
                        } else {
                            viewModel.loadImage(id, thumbnail = true)
                        }
                    },
                    onRestore = { entry -> viewModel.restoreTrashEntry(entry) },
                    onEmpty = { viewModel.emptyTrash() },
                    noteEntries = state.noteTrash,
                    onRestoreNote = { meta -> viewModel.restoreNote(meta) },
                    fileEntries = state.fileTrash,
                    onRestoreFile = { meta -> viewModel.restoreFile(meta) }
                )

                Route.UcImport -> UcImportScreen(
                    progress = state.ucProgress,
                    error = state.ucError,
                    onDismissError = { viewModel.dismissUcError() },
                    onStartImport = { requests, key, onFinished ->
                        viewModel.importUcVideos(activity, requests, key, onFinished)
                    },
                    onOpenAfterImport = { result ->
                        if (result.total == 1 && result.successIds.size == 1) {
                            route = Route.VideoPlayer(result.successIds.first())
                        } else if (result.successIds.isNotEmpty()) {
                            route = Route.Video
                        }
                    },
                    onCancelImport = { viewModel.cancelUcImport() }
                )

                Route.Settings -> SettingsScreen(
                    state = state,
                    onAutoLockChange = { viewModel.setAutoLock(it) },
                    onClipboardChange = { viewModel.setClipboardClear(it) },
                    onVideoAutoIndexChange = { viewModel.setVideoAutoIndex(it) },
                    onAiLowRiskAutoConfirmChange = { viewModel.setAiLowRiskAutoConfirm(it) },
                    onChangeMasterPassword = { old, new, done ->
                        viewModel.changeMasterPassword(old, new, done)
                    },
                    onShareExport = { viewModel.shareExport(activity) },
                    onExportToUri = { uri -> viewModel.exportToUri(activity, uri) },
                    onImport = { uri, pwd, done -> viewModel.importFromUri(activity, uri, pwd, done) },
                    onImportLlmModels = { uris -> viewModel.importLlmModels(uris) },
                    onReleaseLlmMemory = { viewModel.releaseLlmMemory() },
                    onDeleteLlmModels = { viewModel.deleteLlmModels() },
                    onRunAiSelfCheck = { viewModel.runAiSelfCheck() },
                    onOpenAudit = { route = Route.AuditLog }
                )

                Route.AuditLog -> {
                    LaunchedEffect(Unit) { viewModel.loadAuditLog(100) }
                    AuditLogScreen(
                        entries = state.auditEntries,
                        onClear = { viewModel.clearAuditLog() }
                    )
                }
            }

            // 视频流式加密进度遮罩（防止加密过程中误触其他操作）
            state.progressText?.let { text ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f))
                        .pointerInput(Unit) { detectTapGestures { } },
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 8.dp
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator(strokeWidth = 3.dp)
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }
    }
    }

    pendingNoteDelete?.let { (itemId, entry) ->
        ConfirmDialog(
            title = "删除这张图片备注？",
            message = "删除后该图片密文会从条目中移除，无法恢复。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                pendingNoteDelete = null
                viewModel.deleteNoteImage(itemId, entry.id) {}
            },
            onDismiss = { pendingNoteDelete = null }
        )
    }

    state.aiResult?.let { result ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissAiResult() },
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("AI 识别结果", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column {
                    Text(
                        text = result.caption.ifBlank { "（模型未给出描述）" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (result.category.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "类别：${result.category}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (result.tags.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "标签：${result.tags.joinToString("、")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "结果已加密保存；可把描述追加到条目的文字备注（不会改动密码、卡号等字段）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                if (result.itemId != null) {
                    AppButton(
                        text = "写入条目备注",
                        onClick = { viewModel.appendAiResultToNote(result) }
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissAiResult() }) { Text("关闭") }
            }
        )
    }

    pendingMediaDelete?.let { entry ->
        ConfirmDialog(
            title = "把这张图片移入回收站？",
            message = "图片会移入回收站，可在回收站恢复；清空回收站后才会永久删除。",
            confirmText = "移入回收站",
            danger = true,
            onConfirm = {
                pendingMediaDelete = null
                route = Route.Media
                viewModel.deleteMediaImage(entry.id) {}
            },
            onDismiss = { pendingMediaDelete = null }
        )
    }

    pendingVideoTrash?.let { entry ->
        ConfirmDialog(
            title = "把这个视频移入回收站？",
            message = "视频会移入回收站，可在回收站恢复；清空回收站后才会永久删除。",
            confirmText = "移入回收站",
            danger = true,
            onConfirm = {
                pendingVideoTrash = null
                playerFullscreen = false
                route = Route.Video
                viewModel.trashMediaEntries(listOf(entry.id))
            },
            onDismiss = { pendingVideoTrash = null }
        )
    }

    albumTargetVideo?.let { entry ->
        AlertDialog(
            onDismissRequest = { albumTargetVideo = null },
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("加入相册", style = MaterialTheme.typography.titleLarge) },
            text = {
                OutlinedTextField(
                    value = albumInput,
                    onValueChange = { albumInput = it },
                    label = { Text("相册名（最多 40 字，留空表示移出相册）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val album = albumInput.trim().take(40)
                    albumTargetVideo = null
                    viewModel.setMediaAlbum(listOf(entry.id), album)
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { albumTargetVideo = null }) { Text("取消") } }
        )
    }
}
