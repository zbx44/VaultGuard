# ARCHITECTURE.md — 私语（Siyu / VaultGuard）

> 项目：`D:\workbuddy工作区\个人密码保险箱\VaultGuard`
> 版本基线：v1.19.0（versionCode 37）
> 本文描述**代码实际如何组织与运行**；产品范围与阶段目标见 [PRODUCT.md](./PRODUCT.md)，下一步路线见 [ROADMAP.md](./ROADMAP.md)，本地 0.8B 效率优化方案见 [AI_EFFICIENCY.md](./AI_EFFICIENCY.md)。
> 最近一次对照源码核对：2027-01-02。

---

## 1. 概览

「私语」是一款定位为**本地私有加密资产 + AI 辅助录入 / 查询 / 智能检索**的 Android 应用（数据不出手机，没网也能用）：账号密码、银行卡、身份信息、动态口令等条目，以及加密后的图片、视频，全部以密文保存在应用私有目录；解锁唯一凭据是主密码（不落盘、不联网、无指纹）；手机丢失时磁盘上只有密文。本地 AI（Qwen3.5-0.8B，`:llm` 独立进程）仅通过 `VaultService` 白名单门面访问这些资产，写操作需界面确认并记入加密审计。

技术栈：

| 项 | 选型 |
|---|---|
| 语言 | Kotlin 2.0.21 |
| UI | Jetpack Compose + Material 3（Compose BOM 2024.12.01），单 Activity |
| 构建 | AGP 8.7.3，Gradle 8.9，JDK 17 |
| 系统范围 | minSdk 28（Android 9），targetSdk / compileSdk 35（Android 15） |
| 架构 | 手写依赖注入（`AppContainer`）+ 单 `AndroidViewModel` + `StateFlow` + Repository + 无第三方加密库 |
| 序列化 | `kotlinx.serialization-json` 1.7.3 |
| 视频播放 | Media3 ExoPlayer + Media3 UI 1.5.0（自定义解密 `DataSource`） |
| 异步 | Kotlin Coroutines 1.9.0 |
| 本地多模态 AI | llama.cpp（`a08d6ab`）+ mtmd 交叉编译为 `libvaultllm.so`（arm64-v8a，CMake/Ninja/NDK r27c）；模型 Qwen3.5-0.8B Q4_K_M + mmproj-F16 |
| 测试 | JUnit4 + `kotlinx-coroutines-test`（JVM 单元测试 30 个） |
| 包名 / 应用名 | `com.vaultguard.app` / 私语 |

---

## 2. 目录结构

```
VaultGuard/
├── build.gradle.kts / settings.gradle.kts / gradle.properties
├── gradlew / gradlew.bat / gradle/wrapper/          # Gradle 8.9 Wrapper；仓库走国内镜像
├── keystore.properties                              # 正式签名配置（.gitignore，绝不入库）
├── keystore/siyu-release.jks                        # 正式签名密钥库（.gitignore）
├── release-mapping/mapping-1.6.0.txt                # R8 混淆映射（.gitignore，本地留存）
├── .build-tools/                                    # 本机 JDK17 / SDK35 / Gradle / NDK r27c / CMake / llama.cpp（.gitignore）
├── llm/
│   ├── native/CMakeLists.txt                        # 独立 CMake 工程：add_subdirectory(llama.cpp) + JNI 桥接
│   ├── native/llm_bridge.cpp                        # JNI：加载模型/mmproj、图片预处理、预填充、采样循环
│   ├── build-android.sh                             # 交叉编译 → llmcore/src/main/jniLibs/arm64-v8a/libvaultllm.so
│   └── (llama.cpp 源码在 .build-tools/llama.cpp，不随仓库提交)
├── llmcore/                                         # 可复用 Android Library（可打包 AAR 给其他应用）
│   ├── build.gradle.kts                             # com.android.library（根 build.gradle.kts 以 classpath 提供 AGP，适配离线）
│   ├── consumer-rules.pro                           # 保留 LlmNative（JNI）/ LlmService（独立进程）
│   └── src/main/
│       ├── AndroidManifest.xml                      # 声明 LlmService，android:process=":llm"
│       ├── java/com/vaultguard/llm/
│       │   ├── LlmService.kt                        # :llm 进程绑定服务：单线程串行执行 load/describe/release/status
│       │   ├── LlmClient.kt                         # 对外客户端：Messenger IPC + 超时 + 断连重连
│       │   ├── LlmConfig.kt                         # threads/nCtx/nBatch/imageMaxTokens 默认值
│       │   └── LlmNative.kt                         # object：System.loadLibrary("vaultllm") 与 5 个 external 方法
│       └── jniLibs/arm64-v8a/libvaultllm.so         # 预编译原生库（约 9.15 MB，已 strip，仅导出 5 个 JNI 符号）
├── README.md
├── PRODUCT.md
└── app/
    ├── build.gradle.kts                             # 依赖（含 project(":llmcore")）、签名、R8、资源收缩
    ├── proguard-rules.pro                           # 序列化 / 枚举 / 密文字段名 / Media3 保留规则
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml                  # 权限（无网络）、FileProvider、allowBackup=false
        │   ├── res/xml/{data_extraction_rules,file_paths}.xml
        │   └── java/com/vaultguard/app/
        │       ├── VaultApplication.kt              # Application：创建 AppContainer
        │       ├── AppContainer.kt                  # 手动 DI 容器（服务单例装配）
        │       ├── MainActivity.kt                  # 单 Activity：FLAG_SECURE、前后台观察、setContent
        │       ├── core/
        │       │   ├── ai/
        │       │   │   ├── LocalLlm.kt              # 应用侧门面：模型导入(SHA/GGUF 魔数/空间校验)、状态、识别、释放
        │       │   │   ├── AiResultParser.kt        # 解析「描述/标签/类别」三行输出（宽松兜底）
        │       │   │   └── AiModels.kt              # AiRecognition + AiPromptTemplates
        │       │   ├── crypto/
        │       │   │   ├── CryptoConstants.kt       # 迭代次数、AAD 命名空间、连续输错策略（UnlockPolicy）
        │       │   │   ├── KeyDerivation.kt         # PBKDF2-HMAC-SHA256 → KEK
        │       │   │   ├── AesGcmCipher.kt          # AES-256-GCM + Base64 + wipe()
        │       │   │   ├── VaultEnvelope.kt         # VaultFile / SealedBlob / SealedItem / KdfParams
        │       │   │   ├── VaultCryptoService.kt    # 信封加密：建库/解锁/改主密码/条目封解
        │       │   │   ├── VaultSession.kt          # 仅内存会话：VMK + 明文条目
        │       │   │   ├── MediaCrypto.kt           # 图片/视频缩略图/媒体索引加解密
        │       │   │   ├── VideoCrypto.kt           # SYV1 分块视频加密格式 + 随机读 Reader
        │       │   │   └── LegacyKeyCleanup.kt      # 清理旧指纹 Keystore 包装密钥
        │       │   ├── media/
        │       │   │   ├── VideoDataSource.kt       # 给 ExoPlayer 的按需分块解密数据源
        │       │   │   ├── NoteImageProcessor.kt    # 备注图：方向旋正、长边≤2048、JPEG88、剥离 EXIF（纯内存）
        │       │   │   ├── LlmImagePreparer.kt      # 送入本地模型前：长边≤768、JPEG82（纯内存）
        │       │   │   ├── ImageFingerprint.kt      # SHA-256 精确 + dHash 64 位感知哈希
        │       │   │   └── DuplicateFinder.kt       # 纯算法查重：并查集 + 汉明距离阈值 + 连通分量（JVM 可测）
        │       │   ├── model/
        │       │   │   ├── VaultItem.kt             # 条目模型 / ItemType / CustomField
        │       │   │   └── EncryptedMedia.kt        # MediaEntry / MediaIndex / 导出附件模型
        │       │   ├── storage/
        │       │   │   ├── VaultStore.kt            # vault.enc.json 原子写（tmp+fsync+rename）
        │       │   │   ├── EncryptedMediaStore.kt   # filesDir/vault/media/<uuid>.enc 读写
        │       │   │   ├── SettingsStore.kt         # SharedPreferences 非敏感偏好
        │       │   │   ├── MediaAlbumService.kt     # 系统相册/视频库访问、保存到相册、删除请求
        │       │   │   ├── ExportImportService.kt   # .vault 单 JSON / ZIP 容器导入导出
        │       │   │   ├── VaultRepository.kt       # 领域入口：会话、CRUD、媒体、备份、退避
        │       │   │   └── VaultSyncAdapter.kt      # 预留同步接口（只搬运密文）
        │       │   └── util/
        │       │       ├── PasswordTools.kt         # 主密码规则/强度评估、安全密码生成器
        │       │       └── TotpGenerator.kt         # RFC 6238 TOTP + Base32
        │       └── ui/
        │           ├── VaultApp.kt                  # 顶层导航 Route、Scaffold、权限/删除启动器
        │           ├── VaultViewModel.kt            # VaultUiState + 所有用户动作
        │           ├── common/Components.kt         # 通用卡片/按钮/对话框/输入框等
        │           ├── theme/Theme.kt               # 墨蓝 + 暖金 + 宣纸白配色与排版
        │           ├── unlock/UnlockScreen.kt       # 创建主密码 / 解锁（失败倒计时）
        │           ├── home/HomeScreen.kt           # 主页三入口卡片
        │           ├── vault/
        │           │   ├── VaultListScreen.kt       # 条目列表 + 搜索
        │           │   ├── ItemScreen.kt            # 条目详情（含实时 TOTP）/ 编辑页（含生成器）
        │           │   └── VaultItemFields.kt       # 按类型生成字段规格与字段更新
        │           ├── media/
        │           │   ├── AlbumPickerScreen.kt     # 相册内多选页（MediaStore 网格）
        │           │   ├── MediaScreens.kt          # 加密相册网格 / 全屏查看器（缩放、滑动、下载、删除）
        │           │   ├── VideoScreens.kt          # 加密视频网格 / 视频选择页（夸克筛选、SAF 兜底）
        │           │   └── VideoPlayerScreen.kt     # ExoPlayer 播放页（全屏横屏、后台暂停）
        │           └── settings/SettingsScreen.kt   # 设置：自动锁定、剪贴板、改主密码、导出导入
        └── test/java/com/vaultguard/app/core/crypto/CryptoCoreTest.kt   # 20 个 JVM 单测
```

---

## 3. 分层与依赖方向

```
┌──────────────────────────── UI 层（ui/）────────────────────────────┐
│ MainActivity（FLAG_SECURE / 生命周期）                               │
│   └─ VaultApp：Route 状态机 + Scaffold + 系统权限/删除 Intent 启动器    │
│        └─ 各 Screen（Compose 无状态尽量下沉，事件回调给 ViewModel）        │
│ VaultViewModel：StateFlow<VaultUiState>，协程调 Repository，管理缓存/计时  │
└───────────────────────────────┬─────────────────────────────────────┘
                                │ 方法调用（同进程）
┌───────────────────────────────▼─────────────────────────────────────┐
│ 领域层：VaultRepository                                              │
│  内存 VaultSession（VMK + 明文条目）、cachedFile、mediaIndexCache      │
│  条目 CRUD / 图片与视频增删读 / 失败退避 / 导入导出 / 锁库               │
└───────┬──────────────────────┬──────────────────────┬───────────────┘
        ▼                      ▼                      ▼
┌───────────────┐   ┌──────────────────────┐   ┌──────────────────────┐
│ crypto/       │   │ storage/             │   │ model/ util/         │
│ 纯算法与格式   │   │ 文件、相册、备份适配   │   │ 序列化模型、TOTP、密码 │
│ 不依赖 UI/IO   │   │ VaultStore、MediaStore│   │ 生成器                │
└───────────────┘   └──────────────────────┘   └──────────────────────┘
        ▲                      ▲
        └──── media/VideoDataSource（ExoPlayer 数据源，按块调用 VideoCrypto）────┘
```

依赖规则：

- `core/crypto` 不依赖 Android UI 与存储（只用 `javax.crypto` 与纯 Kotlin），因此可在 JVM 单测直接跑。
- `core/storage` 依赖 Android API（MediaStore、ContentResolver、Context、SharedPreferences）与 crypto。
- `ui` 只依赖 `VaultViewModel` 与 `core/model`，不直接碰 `VaultRepository` / 文件系统；系统对话框、权限、删除 Intent 由 `VaultApp` 统一发起。
- `AppContainer` 是唯一装配点：`crypto / store / mediaStore / settings / exportImport / repository` 全部单例，由 `VaultApplication` 创建；`VaultViewModel` 通过 `(application as VaultApplication).container.repository` 取用。

---

## 4. 安全与密码学架构

### 4.1 信封加密（Envelope Encryption）

```
主密码 ──PBKDF2-HMAC-SHA256(600,000 次, 16B 随机盐)──► KEK(32B)
KEK ──AES-256-GCM(AAD="vaultguard:master-key:v1")──► wrappedMasterKey（封装随机 VMK 32B）
VMK ──AES-256-GCM(每条 12B 独立随机 IV + AAD="vaultguard:item:v1:<id>")──► 条目密文
```

- 主密码只在解锁/改密瞬间参与派生；`KeyDerivation.derive` 用完 `PBEKeySpec.clearPassword()`，KEK/VMK/明文缓冲用完 `wipe()` 清零。
- 每条 `VaultItem` 整体（含标题、类型、全部字段）JSON 序列化后加密为 `SealedItem{id, blob{iv, ciphertext}}`；磁盘 `vault.enc.json` 只暴露格式版本、KDF 盐/迭代次数、封装密钥、条目 UUID 列表与随机 IV、密文，**不暴露标题/类型/数量以外的语义**。
- 改主密码只换 salt/KEK 重封装 VMK，不重加密所有条目/媒体。
- 所有 AAD 命名空间集中在 `CryptoConstants`：

| 用途 | AAD |
|---|---|
| 封装 VMK | `vaultguard:master-key:v1` |
| 导出整体（预留） | `vaultguard:export:v1` |
| 媒体索引 | `vaultguard:media-index:v1` |
| 条目 | `vaultguard:item:v1:<itemId>` |
| 图片 / 视频主文件 | `vaultguard:media:v1:<mediaId>` |
| 视频缩略图 | `vaultguard:media:v1:thumb:<mediaId>` |
| 视频分块 | `vaultguard:video-chunk:v1:<id>:<saltHex>:<chunkIndex>:<chunkSize>` |
| 视频头元数据 | `vaultguard:video-header:v1:<id>:<saltHex>` |

GCM 认证失败（`AEADBadTagException`）= 密码错误或密文被篡改；任何 AAD 不匹配（例如把 A 条目的密文挪到 B 条目、把缩略图当主文件、互换视频块、把某条目的图片备注挪到另一条目）都会被拒绝。条目图片备注使用独立命名空间 `vaultguard:note:v1:<itemId>:<imageId>`（`MediaCrypto.sealNote/openNote`）。

### 4.2 失败退避与锁定

- `CryptoConstants.LOCKOUT_STEPS_MS = [0, 30s, 2min, 10min, 30min]`，`MAX_FAILED_ATTEMPTS = 20`。
- 每次错误密码：`failedAttempts+1`，按阶梯设置 `lockedUntil`（写入 `vault.enc.json`，重启仍然生效）；`lockedUntil` 未到期时解锁直接返回 `LockedOut`。
- 解锁成功清零 `failedAttempts/lockedUntil`；改主密码成功也清零。
- 后台自动锁定：`VaultViewModel.onAppBackground()` 记录 `SystemClock.elapsedRealtime()`；`onAppForeground()` 若后台时长 ≥ `autoLockSeconds`（或设置为 0 = 立即）则 `lock()` 并提示。默认 60 秒，选项 0/30/60/300/900。

### 4.3 锁库与内存清理

- `VaultRepository.lock()`：`VaultSession.lock()` 将 VMK 数组逐字节清零并 `items.clear()`；丢弃 `session / cachedFile / indexCache`。
- `VaultViewModel.lock()`：额外清空缩略图缓存 `thumbnailCache`、取消剪贴板定时任务并立即清空剪贴板。
- `VaultSession.isLocked` 置位后 `requireSession()` 直接报错，所有加密/解密操作中止；正在播放的视频因 `keyProvider()` 取不到 VMK 而无法继续解密。
- 切换前后台与锁库后，`VaultApp` 通过 `LaunchedEffect(state.unlocked)` 自动回到 `Route.Unlock`。

### 4.4 媒体加密

- **图片**：`MediaCrypto.seal(vmk, id, bytes)` → 文件布局 `[12B IV][密文 + 16B GCM Tag]`，写 `filesDir/vault/media/<uuid>.enc`；整张图片按字节加密，当前实现一次读入内存（单张）。
- **媒体索引**：`MediaIndex{entries[]}` 整体 JSON 由 VMK + `AAD_MEDIA_INDEX` 加密后放入 `VaultFile.sealedMediaIndex`；`MediaEntry` 含 `id/name/mime/size/addedAt/kind/durationMs/width/height/ownerItemId`，旧条目缺省 `kind=image`、`ownerItemId=null`。`ownerItemId` 非空表示条目图片备注（不进入加密相册列表），`VaultItem.noteImageIds` 保存该条目备注图的展示顺序；备注图片密文与相册图片共用 `filesDir/vault/media/<uuid>.enc`，但 AAD 使用 `note:<itemId>:<imageId>` 命名空间，跨条目/跨图片 ID 打开均认证失败；备份 ZIP/单 JSON 同时包含备注图，无视频但全部媒体密文 > 8 MiB 也改用 ZIP。
- **视频（SYV1 分块格式）**：`VideoCrypto` 按 1 MiB 分块（16 KiB–8 MiB 可配）流式加密；每块独立随机 IV，AAD 绑定 videoId + 文件 salt + 块序号 + chunkSize；块数/明文总长写入 44B 加密头；读取时校验 magic/version/块大小/块数/文件长度（防篡改、重排、截断、追加、跨文件拼接）。支持按明文偏移随机读（块级缓存 1 块），供播放器 seek。
- **缩略图**：视频首帧缩放后 JPEG(72) → `MediaCrypto.sealThumb`（AAD 带 `thumb:` 前缀）写 `<uuid>.thumb.enc`。

### 4.5 平台与运行期加固

| 措施 | 位置 |
|---|---|
| `FLAG_SECURE` 禁截屏/录屏/最近任务预览 | `MainActivity.onCreate` |
| `allowBackup=false` + `fullBackupContent=false` + `dataExtractionRules` | Manifest / res/xml |
| 不申请网络权限；`usesCleartextTraffic=false`；用 `tools:node="remove"` 移除 Media3 合并的 `ACCESS_NETWORK_STATE` | Manifest |
| 媒体权限最小化：`READ_MEDIA_IMAGES`、`READ_MEDIA_VIDEO`、`READ_EXTERNAL_STORAGE(≤32)`、`WRITE_EXTERNAL_STORAGE(≤28)` | Manifest |
| 启动时删除旧版指纹 Keystore 包装密钥 `vaultguard_biometric_wrap_v1` | `LegacyKeyCleanup`（`AppContainer.init` 调用） |
| 复制敏感内容后按 `clipboardClearSeconds`（默认 30s）自动清空剪贴板；锁库/退后台清理 | `VaultViewModel.copyToClipboard/lock` |
| 私有存储写入采用 `tmp + fsync + rename` 原子替换（`VaultStore`/`EncryptedMediaStore`），`VaultStore` 替换前留 `vault.enc.bak` | storage |
| R8 混淆 + 资源收缩，保留 `@Serializable` 序列化器、枚举常量名与密文 JSON 字段名，保证旧密文可读 | `app/build.gradle.kts`、`proguard-rules.pro` |

---

## 5. 本地数据布局

所有路径基于应用私有目录 `context.filesDir`（`/data/data/com.vaultguard.app/files/`）：

| 路径 | 内容 | 是否加密 |
|---|---|---|
| `vault/vault.enc.json` | `VaultFile` 主密文文件（单文件） | 条目/媒体索引/VMK 均为密文；KDF 参数、UUID、失败计数为明文元数据 |
| `vault/vault.enc.bak` | 上次主文件副本（原子替换前） | 同主文件 |
| `vault/vault.enc.tmp` | 写入临时文件 | 同主文件 |
| `vault/media/<uuid>.enc` | 图片密文 或 视频 SYV1 密文 | 是（VMK + GCM） |
| `vault/media/<uuid>.thumb.enc` | 视频缩略图密文 | 是（VMK + GCM） |
| `vault/notes/<uuid>.enc.json` | 单条笔记密文（`SealedBlob` JSON，`Note` 的标题/正文/标签/回收站时间） | 是（VMK + AAD 绑定 noteId） |
| `vault/notes/notes-index.enc.json` | 笔记元数据索引（`NoteIndex(metas)`：标题/标签/字数/预览/创建与更新时间/回收站时间） | 是（VMK + `AAD_NOTE_INDEX`） |
| `vault/index/notes-fulltext.enc.json` | 笔记全文倒排索引（`NoteFulltextIndex`：postings / tokensByNote / version） | 是（VMK + `AAD_NOTE_FULLTEXT`） |
| `vault/index/video_segments/<videoId>.enc.json` | 视频 AI 片段索引（每 60s 一帧） | 是（VMK + 绑定 videoId 的 AAD） |
| `vault/files/<uuid>.enc` | 加密文件内容（SYV1 分块密文，AAD 命名空间 `file:<fileId>`） | 是（VMK + GCM，AAD 绑定 `file:<fileId>`、salt 与块序号） |
| `vault/files/files-index.enc.json` | 文件元数据清单（`FileIndex(files)`：文件名/虚拟文件夹/类型/大小/时间/回收站时间；文件名唯一来源） | 是（VMK + `AAD_FILE_INDEX`） |
| `vault/index/files-fulltext.enc.json` | 文件全文倒排索引（`FileFulltextIndex`：postings / tokensByFile / version；可由清单重建） | 是（VMK + `AAD_FILE_FULLTEXT`） |
| `cacheDir/exports/vaultguard-<时间>.vault` | 分享导出用的临时备份文件 | 是（整包密文） |
| `cacheDir/import-<uuid>/` | ZIP 备份解包临时目录，导入结束 `deleteRecursively` | 解包出的仍是密文 |
| `llm/qwen3.5-0.8b-q4_k_m.gguf` | 本地多模态主模型（Qwen3.5-0.8B Q4_K_M，约 508 MB），用户经 SAF 导入后复制到此，固定文件名 | 否（公开开源模型，不含用户数据；不随 APK 打包、不参与备份） |
| `llm/mmproj-f16.gguf` | 视觉投影模型（mmproj-F16，约 196 MB） | 否 |
| `cacheDir/note-camera/` | 条目图片备注「拍照」临时文件（FileProvider 授权相机写入），保存成功或取消后删除 | 拍照原图明文（临时） |
| SharedPreferences `vaultguard_prefs` | `auto_lock_seconds`(默认 60)、`clipboard_clear_seconds`(默认 30) | 非敏感偏好 |

### 5.1 `VaultFile`（`vault.enc.json`）字段

```jsonc
{
  "format": "vaultguard.encrypted.v1",
  "version": 1,
  "kdf": { "algorithm": "PBKDF2WithHmacSHA256", "iterations": 600000, "salt": "<base64 16B>" },
  "wrappedMasterKey": { "iv": "<12B>", "ciphertext": "<GCM 密文+Tag>" },
  "items": [ { "id": "<uuid>", "blob": { "iv": "...", "ciphertext": "..." } } ],
  "sealedMediaIndex": { "iv": "...", "ciphertext": "..." },   // 可空；旧库/未用图片视频时为 null
  "mediaArchives": null,                                       // 仅导出时有值（旧版单 JSON 备份）
  "failedAttempts": 0,
  "lockedUntil": 0,
  "updatedAt": 0
}
```

- `JsonCodec`：`ignoreUnknownKeys=true, encodeDefaults=true`，因此旧版 `biometricWrappedMasterKey/biometricMode` 等字段会被忽略并在重写时丢弃。
- 本地 RAG（v1.13.0）：不新增仓储方法与持久化文件；`VaultService.knowledgeDocs()` 默认返回空列表，`RepositoryVaultService` 覆盖为 `KnowledgeCorpus.build(items = items(), notes = noteByIds(noteMetas().map { it.id }), files = fileMetas(), media = searchableMedia().filterNot { it.isTrashed }, videoIndexes = 各视频 readVideoSegmentIndex 的内存结果)`；语料只在内存中临时组装（笔记按 240 字分块、文件仅元数据、账号仅非敏感字段、媒体描述与视频片段文本），不写盘、不进 DomainMemory（无跨调用缓存），锁定后自然释放。
- 文件查看 / 下载 / 文件正文 RAG（v1.15.0）：不新增持久化文件、不新增权限、不改密文格式与 `llmcore`；解密后的文件预览文本与 RAG 提取文本只存在内存 `VaultRepository.filePreviewCache`（按文件 ID 缓存，登记在 `DomainMemory` 的 `files` 域，锁定 / 导入备份时清空）；文件下载经 SAF `CreateDocument` 输出流、视频下载经 MediaStore `Movies/私语` 输出流流式写出，不落临时明文文件。
- AI 摘要与自动标签（v1.16.0）：不新增持久化文件、不新增权限、不改密文/备份格式与 `llmcore`；摘要与标签只保存在既有加密存储的新增字段中——笔记密文 `vault/notes/<id>.enc.json`（`Note.aiSummary/aiTags/aiSummaryAt/aiModel`）、加密笔记索引 `notes-index.enc.json`（`NoteMeta.aiSummary/aiTags`）与加密文件清单 `files-index.enc.json`（`FileMeta.aiSummary/aiTags/aiSummaryAt/aiModel`）；旧数据缺字段按默认值解码；`updateNote` 在正文变化时清空过期的 AI 摘要/标签，`saveNoteAiDigest`/`saveFileAiDigest` 只改 ai* 字段并同步更新倒排索引（`NoteFulltext` / `FileSearch` 的索引文本已包含 `aiTags` 与 `aiSummary`）。
- 视频索引稳定性与聊天附件（v1.17.0）：不新增持久化文件、不新增权限、不改密文/备份格式与 `llmcore`；视频索引文件仍为 `vault/index/video_segments/<videoId>.enc.json`，新增同目录临时文件 `.tmp` 与备份 `.bak`（主文件缺失/损坏时自动恢复并清理），写入改为原子替换；聊天附件原图/文件正文只在内存中经 `VaultService` 解密使用，不落临时明文，聊天记录仅新增 `attachmentLabel` 字符串。
- 统一路由词表与聊天入口误报收紧（v1.19.0）：不新增持久化文件、不新增权限、不改密文/备份格式与 `llmcore`；新增纯 Kotlin 单例 `VaultLexicon`（`core/ai/routing/VaultLexicon.kt`）作为 `ChatIntentRouter` / `DomainRouter` / `RulePlanner` 的唯一词表来源，选域打分与 v1.14 完全一致；`ChatScreen` 仅新增思考期文字提示与键盘发送 Toast，无状态/存储变化。
- 返回键、版本与密码错误策略（v1.18.0）：不新增持久化文件、不新增权限、不改密文/备份格式与 `llmcore`；`VaultFile.failedAttempts/lockedUntil` 沿用原字段保存连续输错次数与锁定截止时间；连续输错第 5 次时 `VaultRepository.wipeAllData()` 删除 `files/vault/` 下全部内容（重建立空 `media/` 目录）并清空 `SharedPreferences`（`vaultguard_prefs`），`VaultViewModel` 删除 `files/llm/` 模型文件与 `cache/`，应用回到首次安装状态；`VaultUiState` 新增 `failedAttempts` 与 `storagePath`（仅内存展示，不落盘）。
- 两阶段域路由与低风险免确认（v1.14.0）：不新增存储文件、不改 `VaultFile`/备份格式；唯一新增持久化是 `SettingsStore` 的 SharedPreferences 布尔偏好 `ai_low_risk_auto_confirm`（默认 `false`，不参与备份导出）。
- 备份：无视频时导出旧版单 JSON（图片密文 base64 放 `mediaArchives`）；含视频时导出 ZIP：`vault.json` + `media/<文件名>`（图片/视频/缩略图原始密文，流式写入）。
- 导入：读前 4 字节判断 `PK\x03\x04` 走 ZIP 否则按 JSON；ZIP 内文件名白名单 `[A-Za-z0-9._-]{1,96}` 防路径穿越，`vault.json` 限 64 MiB；校验格式 + 用输入密码解封 VMK 成功后才**整体覆盖**当前保险箱与媒体目录，再以该密码解锁。

---

## 6. 核心模块职责

### 6.1 入口与装配

| 文件 | 职责 |
|---|---|
| `VaultApplication` | 创建 `AppContainer(this)`，暴露给 ViewModel |
| `AppContainer` | 启动即清理旧指纹 Key；持有 `VaultCryptoService`、`VaultStore`、`EncryptedMediaStore`、`SettingsStore`、`ExportImportService`、`VaultRepository`、`LocalLlm` |
| `MainActivity` | 设置 `FLAG_SECURE`；注册 `DefaultLifecycleObserver`（`onStop→onAppBackground`、`onStart→onAppForeground`）；`setContent { VaultGuardTheme { VaultApp(viewModel, this) } }` |

### 6.2 Crypto 层

| 对象 | 关键方法 / 结构 |
|---|---|
| `CryptoConstants` | `KDF_ITERATIONS=600_000`、`SALT_BYTES=16`、`MASTER_KEY_BYTES=32`、`IV_BYTES=12`、`GCM_TAG_BITS=128`、AAD 常量与 `LOCKOUT_STEPS_MS` |
| `KeyDerivation` | `derive(password, salt, iterations)`：`PBKDF2WithHmacSHA256` → 32B KEK，要求迭代 ≥100k |
| `AesGcmCipher` | `encrypt/decrypt(key, data, aad)` → `SealedBlob`；`randomBytes`；扩展 `toBase64/fromBase64/wipe` |
| `VaultCryptoService` | `createVault(password)`；`unlockWithPassword(password,file)→Result<VaultSession>`（含 lockedUntil 检查）；`changeMasterPassword(old,new,file)`；`sealItem/openItem/sealAll/openItems`；`validateImport(file)` |
| `VaultSession` | 内存态：`masterKey`(VMK)、`items: MutableList<VaultItem>`；`upsert/remove/find/lock` |
| `MediaCrypto` | `seal/open(vmk,id,bytes)`、`sealThumb/openThumb`、`sealIndex/openIndex` |
| `VideoCrypto` | `encryptToFile(vmk,id,input,target,chunkSize)` 流式写临时文件并回填 fsync 头部；`openReader(file,vmk,id)` 校验头/长度返回 `Reader`；`Reader.read(offset,...)` 随机读；`decryptToStream` 顺序兜底；`HEADER_BYTES=73`，`RECORD_OVERHEAD=28` |
| `LegacyKeyCleanup` | 删除 AndroidKeyStore 别名 `vaultguard_biometric_wrap_v1` |

### 6.3 Storage / 媒体适配

| 对象 | 职责 |
|---|---|
| `VaultStore` | 主文件 `read()/readRaw()/write()/writeRaw()`，`Mutex` 串行化，tmp+fsync+rename 原子替换并保留 `.bak` |
| `EncryptedMediaStore` | `fileFor(id, suffix)`、`write`（原子）、`read`、`delete`（主文件+缩略图）、`purgeAll`、`restoreFile`（白名单文件名）、`usableSpace()` |
| `SettingsStore` | 读写 `autoLockSeconds`、`clipboardClearSeconds` 及可选值列表 |
| `MediaAlbumService` | 权限判断（图片/视频读、相册写）；`listImages/listVideos(onlyQuark)`；`loadThumbnail`；`readBytes/displayName/mimeType/readVideoInfo/extractVideoFrame`；`saveImageToGallery`（MediaStore `Pictures/私语`，Android 9 走文件+MediaScanner，原始字节无损）；`toMediaStoreUri` 归一化；`createDeleteRequest`（Android 11+ 系统弹窗）；`deleteLegacy`（≤Android 10）；`deleteSafDocument`；`isQuarkSource` 匹配路径/文件名含 `quark`/`夸克` |
| `ExportImportService` | `exportToUri/createShareFile(payload)`：无视频写 JSON、有视频流式写 ZIP；`readBackup(uri,tempDir)` 返回 `LegacyJson` 或 `Archive(vault,tempDir)`；`parse(raw)` |
| `VaultRepository` | 见 §6.4 |
| `VaultSyncAdapter` | 预留接口：`push(encryptedPayload)/pull()`，只传密文，当前无实现 |

### 6.4 `VaultRepository`（领域入口）

- 会话与文件：`createVault(password)`、`unlockWithPassword(password)`（含退避记录 `recordFailedAttempt`）、`lock()`、`changeMasterPassword(old,new)`；`currentFile()` 缓存 `cachedFile`。
- 条目：`items()`、`findItem(id)`、`addItem`、`updateItem`、`deleteItem` → `persist()` 用 VMK 重新 `sealAll` 并写盘。
- 媒体索引：`readMediaIndex`（内存缓存 `indexCache`）、`saveMediaIndex`（加密写入 `sealedMediaIndex`）。
- 图片：`addMediaFromUris`（逐张 `readBytes→seal→mediaStore.write`，成功后更新索引；返回 `MediaAddOutcome(added, failed, uris)`）；`readMediaBytes`；`deleteMedia`（删密文+删索引）。
- 视频：`addVideosFromUris`（逐个 `encryptToFile` 到 `.tmp` 再 rename；空间检查 `剩余空间 < 原大小 + 73B + 32MiB` 则跳过并计入 `insufficientSpace`；失败回滚临时/目标文件；成功后提取缩略图加密写 `.thumb.enc`、写 `MediaEntry(kind=video, duration, width, height)` 并**逐个**落盘索引；区分 `mediaStoreUris` / `otherUris`）；`videoEntries()`；`readMediaThumb`；`newVideoDataSource(id)`；`deleteMedia` 通用。
- 笔记（v1.11.0）：`createNote(title,content,tags)` / `updateNote(id,title?,content?,tags?)`（回收站内不可改；空标题保留原标题）/ `trashNotes(ids)`（置 `deletedAt` 并从全文索引移除）/ `restoreNotes(ids)`（清 `deletedAt` 并重新 upsert 全文索引）/ `purgeTrashedNotes(vmk,ids)`（永久删除密文与索引，仅由 `emptyTrash()` 调用）；查询 `noteMetas()`、`noteTrashMetas()`、`noteByIds(ids)`、`readNoteById(id)`、`searchNotes(query?,tag?,limit)`（返回 `NoteSummary`，只含标题/标签/摘要片段/字数/更新时间）。每步写盘顺序：笔记密文 → 元数据索引 → 全文索引，全部 `.tmp` + fsync + rename；内存缓存 `noteIndexCache / noteCache / noteFulltextCache` 在 `DomainMemory` 登记 `"notes"`。
- 文件（v1.12.0）：`importFilesFromUris(context, uris, folder, onProgress)`（逐个 `queryDisplayName→FileSearch.sanitizeName`、`declaredSize > MAX_FILE_BYTES(2GiB)` 记失败、`usableSpace < declaredSize + FILE_SPACE_MARGIN(32MiB)` 记 `insufficientSpace`、`FileCrypto.encryptToFile` 到 `files/<id>.enc.tmp` 后原子改名；返回 `FileImportOutcome(added, failed, insufficientSpace)`，只复制密文、不删改原文件）；查询 `fileMetas()`（按 updatedAt 倒序）、`fileTrashMetas()`、`fileMetaByIds(ids)`、`searchFiles(query?, folder?, limit)`（folder 先 `normalizeFolder` 再 `inFolder` 过滤，query 空按 updatedAt 倒序，否则用 `FileSearch.search(loadFileFulltext(...))` 按分数降序再按 updatedAt/fileId）；写操作 `renameFile(id, name)` / `moveFile(id, folder)`（`withFileMeta` 更新并 upsert 全文索引）、`trashFiles(ids)`（置 `deletedAt` 并从全文移除）、`restoreFiles(ids)`（清 `deletedAt` 重新 upsert）、`purgeTrashedFiles(vmk, ids)`（永久删密文与索引，仅由 `emptyTrash()` 调用）；`collectBackupFileData(vmk)` 收集有效且密文存在的文件密文与只含有效项的加密清单；`restoreFileFile(source)` 仅接受 `files-index.enc.json` 或 `FILE_CIPHER_NAME = [A-Za-z0-9_-]{1,64}\.enc`。写盘顺序：密文 → 清单 → 全文索引，均 `.tmp` + fsync + rename；`loadFileIndex` 读不到时返回空清单且**不覆盖磁盘**（文件名无法从密文恢复）；`loadFileFulltext` 版本不符/损坏时由清单重建并落盘；内存缓存 `fileIndexCache / fileFulltextCache` 在 `DomainMemory` 登记 `"files"`。
- 备份：`buildBackupPayload`（无视频、无笔记且无文件→JSON+图片 base64；有视频/笔记/文件→ZIP：`vault.json` + `media/` 原始加密媒体文件 + `notes/` 有效笔记密文 + `files/` 文件密文与 `files/files-index.enc.json`）、`exportToUri`、`createShareFile`、`importFromUri`（校验→验证密码→写主文件→清空并恢复媒体、笔记与文件（`vault/files` 删除重建，`readBackup` 把 `files/` 解到临时 `files/` 子目录）→解锁）。
- 新鲜度/竞态：视频导入每个文件开始前重新 `requireSession()`，中途锁库会立即中止；写盘统一在 `Dispatchers.IO`。

### 6.5 Util

- `PasswordTools`：`MIN_MASTER_PASSWORD_LENGTH=6`、`isAcceptableMasterPassword`（仅长度校验）、`assessMasterPassword`（熵+常见词+重复字符，仅提示不阻止）、`generate(GeneratorOptions)`（SecureRandom 无取模偏差、保证每个选中字符集至少一个、Fisher–Yates 洗牌，长度 8–64）。
- `TotpGenerator`：RFC 6238，Base32 宽松解码，支持 SHA1/SHA256/SHA512、6/8 位、15–120s 周期；`secondsRemaining`。

### 6.6 模型

- `ItemType`：`PASSWORD、SECURE_NOTE(selectable=false)、CARD、IDENTITY、OTP、CUSTOM`；`SELECTABLE` 过滤掉安全笔记（保留枚举值兼容旧备份）。
- `VaultItem`：通用 `title/username/password/url/note`；银行卡 `bankName/branchName/cardNumber/cardHolder`；身份 `identityOwner(默认"本人")/realName/idNumber`；OTP `otpIssuer/otpAccount/otpSecret/otpPeriod/otpDigits/otpAlgorithm`；`customFields: List<CustomField(label,value,kind)>`；`createdAt/updatedAt`；`subtitle` 生成列表副标题。
- `MediaEntry / MediaIndex / SealedMediaArchive / MediaKind`。
- 笔记（v1.11.0，v1.16.0 增加 AI 字段）：`Note(id, title, content, tags, createdAt, updatedAt, deletedAt=0L, aiSummary="", aiTags=emptyList(), aiSummaryAt=0L, aiModel="")`（`isTrashed`、`charCount`、`allTags`（用户标签 + AI 标签，保序去重）、`toMeta()`、`preview()`）；`NoteMeta(id, title, tags, createdAt, updatedAt, deletedAt, charCount, preview, aiSummary="", aiTags=emptyList())`（`allTags`）；`NoteIndex(notes)`；`NoteFulltextIndex(version, updatedAt, postings: Map<token, List<noteId>>, tokensByNote: Map<noteId, List<token>>)`。
- 文件（v1.12.0）：`FileEntry(id=UUID, name, folder="", mime="application/octet-stream", size=0L, addedAt, updatedAt, deletedAt=0L)`（`isTrashed`、`toMeta()`）；`FileMeta` 同字段（`addedAt/updatedAt` 默认 0，v1.16.0 增加 `aiSummary/aiTags/aiSummaryAt/aiModel`，默认空串/空表/0）；`FileIndex(files)`；`FileFulltextIndex(version, updatedAt, postings: Map<token, List<fileId>>, tokensByFile: Map<fileId, List<token>>)`。
- 本地 RAG（v1.13.0）：`KnowledgeKind { NOTE("笔记"), FILE("文件"), ACCOUNT("账号"), MEDIA("媒体") }`；`KnowledgeDoc(id, kind, refId, title, text, tags, updatedAt, folder, chunkIndex)`；`RagHit(doc, score, snippet, matchedTokens)`；`RagSource(kind, refId, title, snippet, folder, updatedAt)`（`VaultService.kt`，工具结果卡来源）；`RagIndex`（`LocalRag.kt` 内部索引结构）；`ResultCardData.Rag(answer, sources)`。
- 两阶段域路由与低风险免确认（v1.14.0）：`ToolDomain(val label)`（`ACCOUNT("账号")/MEDIA("照片/视频")/NOTE("笔记")/FILE("文件")/RAG("资料问答")`）；`enum class ToolRisk(val label) { LOW("低风险"), MEDIUM("中风险"), HIGH("高风险") }`；`ToolSpec.risk: ToolRisk = if (readOnly) ToolRisk.LOW else ToolRisk.HIGH`（只读工具恒为 LOW，未显式标注的写工具默认 HIGH）；`DomainRouter`（`core/ai/action/DomainRouter.kt`，`object`，纯规则按域词典选域）；`ToolExecutor(..., autoApproveLowRisk: () -> Boolean = { false })` 与 `ToolExecutor.ACTION_AUTO_APPROVE = "auto_approve"`；`SettingsStore.aiLowRiskAutoConfirm`（key `ai_low_risk_auto_confirm`，默认 `false`）与 `VaultUiState.aiLowRiskAutoConfirm`。
- 文件查看与下载（v1.15.0）：`FileViewKind { TEXT("纯文本"), MARKDOWN("Markdown 文本"), HTML("网页"), DOCX("Word 文档"), XLSX("Excel 表格"), PPTX("PowerPoint 演示文稿"), NONE("不支持直接查看") }`；`FileView(kind, text="", truncated=false, message=null)`（`viewable`）；`FilePreview`（`core/file/FilePreview.kt`，`object`，纯 Kotlin：`viewKind(name, mime)`、`canView`、`extractable`、`extract(kind, bytes, maxChars)`、`decodeText`、`htmlToText`；常量 `MAX_TEXT_BYTES=512KiB`、`MAX_OFFICE_BYTES=8MiB`、`MAX_TEXT_CHARS=20_000`、`MAX_RAG_CHARS=4_000`）；`VaultUiState.filePreview / filePreviewLoading / filePreviewName`；`Route.FilePreview(id, fromChat)`。
- 视频索引稳定性与聊天自由对话（v1.17.0）：`VaultRepository` 视频索引读写新增 `videoIndexIoLock`、`videoIndexTempFile/.bak`、`readIndexFile`、`readVideoIndexFile`（主文件→`.tmp`→`.bak` 恢复并回写）、`moveReplace`（`Files.move(ATOMIC_MOVE/REPLACE_EXISTING)` → 普通 move → `renameTo`）、`writeVideoIndexFile`（`.tmp` + fsync + 原子替换 + `.bak` 更新）、`deleteVideoIndexFile`（清理全部临时/备份）；`listVideoIndexes` 扫描 `.enc.json/.enc.json.tmp/.enc.json.bak`；`VideoIndexManager` 新增 `@Volatile epoch` 与 `markPaused(publish)`，`onLocked` 同步清空 `_indexes` 并递增 epoch，异步收尾仅在 epoch 未变且仍锁定时发布暂停状态。`ChatIntentRouter.isVaultOperation(raw)`（`core/ai/chat/ChatIntentRouter.kt`：`VAULT_OBJECTS` + `ACTIONS` 或 `SPECIAL_TRIGGERS` 或 `QUERY_SUFFIX` 短后缀查询）；`ChatEngine.ChatTurn` 新增 `unknownIntent`（CLARIFY 且 `plan == null || plan.intent == Intent.UNKNOWN`）；`FreeChat.kt`：`ChatExchange(user, assistant)`、`ChatLogLine`、`FreeChatLlm`/`FreeChatVision` 函数接口、`FreeChatPrompts`（`MAX_HISTORY_TURNS=3`、`MAX_HISTORY_TEXT=120`、`MAX_QUESTION=500`、`MAX_REPLY=600`、`MAX_FILE_CHARS=1500`、`buildChatPrompt`、`buildFilePrompt`、`cleanReply`、`sanitizeQuestion`）、`ChatHistoryWindow.recentExchanges(lines, limit=3)`、`FreeChatEngine.reply/answerFile/answerImage`（`DEFAULT_MAX_TOKENS=256`）；`VaultService.FileText(id, name, text, readable, message)` 与默认实现 `fileText(id)`、`mediaImageBytes(id)`；`StoredChatMessage.attachmentLabel`；`ItemChatIntent.isAddToPersonalInfo` 收紧为「个人信息名词 + 保存动词」或指向性保存短语并排除媒体动作词。UI：`ui/chat/ChatVaultPickerScreens.kt`（`ChatVaultImagePickerScreen` / `ChatVaultFilePickerScreen`），`ChatViewModel.ChatAttachment`（`LOCAL_IMAGE / VAULT_IMAGE / VAULT_FILE`，`attachVaultImage(mediaId)` / `attachVaultFile(fileId)` / `loadVaultImages` / `loadVaultImageThumb` / `loadVaultFiles`），`VaultApp.Route.ChatVaultImages / ChatVaultFiles`。
- 返回键、版本与密码错误策略（v1.18.0）：`UnlockPolicy`（`core/crypto/UnlockPolicy.kt`，`object`，纯 Kotlin：`MAX_FAILED_ATTEMPTS=5`、`LOCKOUT_STEPS_MS=longArrayOf(0L, 0L, 30_000L, 60_000L, 120_000L)`、`lockoutMillisAfter(failedAttempts)`、`shouldWipe(failedAttempts)`、`remainingAttempts(failedAttempts)`）；`CryptoConstants.LOCKOUT_STEPS_MS/MAX_FAILED_ATTEMPTS` 委托给该策略；`UnlockResult`：`WrongPassword(failedAttempts=1, remainingAttempts)`、`LockedOut(remainingMillis, failedAttempts)`、`Wiped`（连续输错 5 次数据已清空）；`VaultRepository.wipeAllData()`（锁定并清空会话、`domainMemory.clearAll()`、`mediaStore.purgeAll()`、删除 `store.rootDir` 全部子项后重建 `media/`、`settings.clear()`）、`storageRootPath`（`store.rootDir.absolutePath`）、`recordFailedAttempt` 改用 `UnlockPolicy`；`SettingsStore.clear()`；`VaultStore.writeRaw` 与 `EncryptedMediaStore.write` 写入前 `mkdirs()` 兜底；`VaultUiState.failedAttempts/storagePath`；`VaultViewModel.handleUnlockResult` 改为 `suspend`，处理 `Wiped`（取消自检、删除模型 `localLlm.deleteModels()`、`aiRuntime.reset()`、清理缓存与 AI 档案、刷新为未初始化并提示）；`UnlockScreen(failedAttempts)` 显示版本号与策略/剩余机会提示；`ChatScreen` 副标题带 `BuildConfig.VERSION_NAME`；`SettingsScreen` 安全状态新增「当前版本」与「文件存储路径（绝对路径）」`SelectionContainer` 文本块；`VaultApp` 全局 `BackHandler`（`route != Unlock && route != Home && !backBlocked` 时 `route = route.parent()`；`backBlocked = ucImporting || state.progressText != null` 时消费返回键；主页不拦截由系统退出）。
- 统一路由词表与聊天入口收紧（v1.19.0）：`VaultLexicon`（`object`，纯 Kotlin）分区定义：资产名词按域（`ACCOUNT_NOUNS`/`MEDIA_NOUNS`/`NOTE_NOUNS`/`FILE_NOUNS`/`RAG_NOUNS`/`SHARED_NOUNS`，其中账号域拆分为参与选域的 `ACCOUNT_DOMAIN_NOUNS` 与仅聊天层使用的 `ACCOUNT_CHAT_ONLY_NOUNS`）、域线索词（`ACCOUNT_CLUES`/`MEDIA_CLUES`/`NOTE_CREATE_PHRASES`/`FILE_CLUES`/`RAG_RECALL_PHRASES`）与 `domainSignals`、`vaultObjects`；聊天入口词（`lookupActions`/`writeActions`/`strongActions`/`questionWords`/`specialTriggers`/`querySuffixes`、`objectCompoundExclusions`/`actionCompoundExclusions`）；规则快路径词（`ruleAccountWords`/`ruleMediaWords`/`ruleBlockWords`）。`ChatIntentRouter.isVaultOperation`：特殊触发短语 → 短查询后缀（≤24 字）→ 遮蔽复合词后须含资产名词，再匹配强动作词（遮蔽动作复合词），弱疑问词仅在「查询后缀 + 疑问词」紧邻或含「我的/我们的」时命中；`DomainRouter.routeByRules` 直接读取 `VaultLexicon.domainSignals` 按字数求和；`RulePlanner` 的 `ACCOUNT_WORDS/MEDIA_WORDS/BLOCK_WORDS` 改为引用 `VaultLexicon.rule*`。`ChatScreen`：`sendWithBusyHint` 在 `state.thinking` 时弹出 Toast「回答中，请稍候…」，否则调用 `onSend()`（发送键与键盘发送共用），并在输入框上方显示「回答中，请稍候…发送键暂时不可用」。
- AI 摘要与自动标签（v1.16.0）：`AiDocDigest`（`core/ai/AiDocDigest.kt`，`object`，纯 Kotlin：`DocKind { NOTE("笔记"), FILE("文件") }`、`Digest(summary="", tags=emptyList())`、`buildPrompt(kind, title, content)`、`parse(raw)`、`cleanSummary`、`cleanTags`；常量 `MAX_INPUT_CHARS=600`、`MAX_TITLE_CHARS=60`、`MAX_SUMMARY=120`、`MAX_TAGS=5`、`MAX_TAG=12`）；`AiDigestCard(summary, tags, busy, canGenerate, onGenerate, modifier, blockedReason, emptyHint)` 与 `AiTagChips(tags, modifier, aiPrefix=true)`（`ui/common/AiDigest.kt`，标题「AI 摘要与标签」、`AI·tag` 胶囊用 `PillBadge` + `tertiaryContainer`）；`VaultService.NoteSummary` 增加 `aiSummary/aiTags`，`FileSummary` 增加 `tags`（AI 自动标签）与 `aiSummary`；`KnowledgeCorpus.MAX_AI_SUMMARY=120`；`VaultRepository.saveNoteAiDigest(id, summary, tags, model)` / `saveFileAiDigest(id, summary, tags, model)`；`VaultViewModel.generateNoteDigest(noteId)` / `generateFileDigest(id)`（token 预算 `(aiRuntime.budget.maxTokens + 64).coerceIn(112, 160)`）。
- UI 字段定义：`VaultItemFields.fieldsFor(item)` 按类型生成 `FieldSpec(key,label,value,secret,multiline,choices,canGenerate)`；`updateField` 写回；`searchableText` 供列表搜索（仅内存）。

### 6.7 `VaultViewModel`

- `VaultUiState`：`initialized, unlocked, items, mediaEntries, videoEntries, noteEntries, trashEntries, notes, noteTrash, files, fileTrash, fileFolder, busy, progressText, toast, lockedOutUntil, autoLockSeconds, clipboardClearSeconds, …`（`notes` / `noteTrash` 为 v1.11.0 笔记元数据；`files` / `fileTrash` 为 v1.12.0 文件元数据、`fileFolder` 为当前虚拟文件夹，锁定时清空；v1.15.0 新增 `filePreview/filePreviewLoading/filePreviewName` 并在锁定时清空）。
- 动作：`refresh`、`createVault`、`unlockWithPassword`（统一 `handleUnlockResult`）、`changeMasterPassword`、`saveItem`、`deleteItem`、设置更新、`copyToClipboard`、`shareExport/exportToUri/importFromUri`、`pickAndEncryptImages`（→ 请求删除原图）、`pickAndEncryptVideos`（→ 进度文本 → SAF 文件尝试删除 → 请求 MediaStore 删除）、`downloadMediaImage`（保存到 `Pictures/私语`）、`deleteMediaImage/deleteVideo`、`loadImage(id,thumbnail)`（缩略图按 ID 缓存）、`loadVideoThumbnail`、`videoDataSourceFactory`、笔记 `saveNote/deleteNote/restoreNote/loadNoteForEdit/searchNotesForUi`（v1.11.0）、文件 `setFileFolder/importFiles/renameFileEntry/moveFileEntry/deleteFileEntry/restoreFile/searchFilesForUi`（v1.12.0）、文件查看与下载 `loadFilePreview/downloadFile/downloadVideo`（v1.15.0；`filePreviewToken` 丢弃过期预览结果，锁定时清空预览与明文状态）、AI 摘要与自动标签 `generateNoteDigest/generateFileDigest`（v1.16.0；成功 toast「已生成 AI 摘要和 N 个标签」/「已生成 AI 摘要」并刷新）、聊天附件与自由对话 `attachVaultImage/attachVaultFile/loadVaultImages/loadVaultImageThumb/loadVaultFiles`（v1.17.0；`send` 无附件时按 `ChatIntentRouter` 分流，图片/文件附件走 `FreeChatEngine.answerImage/answerFile`，图片保存指令仍弹确认卡）、`onAppBackground/onAppForeground/lock`。
- `toast` 通过 `VaultApp` 的 `SnackbarHost` 展示 3.2 秒。

---

## 7. 页面与导航

单 Activity + 手写 `Route` 状态机（无 Navigation 库）：

| Route | 页面 | 返回父级 | 说明 |
|---|---|---|---|
| `Unlock` | `UnlockScreen` | — | `isSetup = !state.initialized`：创建主密码（输入两次+强度提示）或解锁（倒计时禁用） |
| `Home` | `HomeScreen` | — | 品牌区 + 安全状态条 + 三张入口卡片（查看个人信息/查看图片/查看视频，带数量角标） |
| `List` | `VaultListScreen` | Home | 条目列表 + 搜索 + 类型图标；右下 FAB 新增；顶栏设置与锁定 |
| `Notes` | `NotesListScreen` | Home | 笔记列表（v1.11.0）：搜索框走加密全文索引、卡片显示标题/预览/标签/更新时间/字数、删除二次确认进回收站；右下 FAB 新建；顶栏设置与锁定 |
| `NoteEditor(id?)` | `NoteEditorScreen` | Notes | 笔记新建/编辑（v1.11.0）：标题（可空自动取正文首行）、正文多行、标签输入；保存加密；已有笔记可移入回收站（二次确认）；不存在时提示返回 |
| `Files` | `FilesListScreen` | Home | 加密文件（v1.12.0）：搜索（文件名/文件夹/类型）、面包屑虚拟文件夹、导入多选（FAB 与「＋ 导入文件」）、文件操作框（改名 / 移动到文件夹 / 移入回收站二次确认）；顶栏设置与锁定 |
| `Detail(id)` | `ItemDetailScreen` | List | 字段展示/隐藏、复制（自动清剪贴板）、OTP 实时码与倒计时、编辑、删除确认 |
| `Editor(id?)` | `ItemEditorScreen` | List | 类型 Chip 切换、动态字段、密码显示切换、密码生成器、自定义字段增删 |
| `Media` | `MediaGalleryScreen` | Home | 图片缩略图网格、多选导入入口、删除确认 |
| `PickAlbum` | `AlbumPickerScreen` | Media | 自建 MediaStore 图片网格：多选/全选/继续追加，不依赖厂商选择器 |
| `MediaViewer(index)` | `MediaViewerScreen` | Media | 全屏黑底：双指缩放/拖动/双击、左右或上下翻页切换、下载到相册、删除 |
| `Video` | `VideoGalleryScreen` | Home | 2 列视频卡片（缩略图/时长）、选择入口、删除 |
| `PickVideo` | `VideoPickerScreen` | Video | 夸克下载 / 全部视频切换、全选、多选、SAF `OpenMultipleDocuments` 兜底 |
| `VideoPlayer(id)` | `VideoPlayerScreen` | Video | ExoPlayer 播放 SYV1 密文；全屏横屏、`ON_STOP` 暂停、离开释放 |
| `Settings` | `SettingsScreen` | Home | 解锁方式说明、自动锁定/剪贴板选项、改主密码、分享导出、导出到文件、导入备份 |

`VaultApp` 额外负责：

- 解锁态守卫：`state.unlocked == false` 强制回 `Unlock`；被删条目对应的 Detail/ Viewer/Player 自动回退。
- 主页右下角 `ExtendedFloatingActionButton`「一键锁定」；列表页顶栏锁定图标。
- 沉浸式外观：解锁页/播放页深色、其余浅色，同步状态栏图标深浅；播放页隐藏顶栏与底栏，全屏切换横屏+隐藏系统栏。
- 系统交互启动器：`createDeleteRequest` 生成的 `IntentSender`（区分原图/原视频提示）；Android 9 下载图片前申请 `WRITE_EXTERNAL_STORAGE`。
- 视频加密进度遮罩（`state.progressText` 非空时拦截触摸）。
- 删除确认对话框（全屏查看器内删除）。

---

## 8. 关键数据流

### 8.1 首次创建 / 解锁

```mermaid
sequenceDiagram
    participant U as UnlockScreen
    participant VM as VaultViewModel
    participant R as VaultRepository
    participant C as VaultCryptoService
    participant S as VaultStore
    U->>VM: onCreate(password) / onUnlock(password)
    VM->>R: createVault / unlockWithPassword
    R->>S: read()
    alt 创建
        R->>C: createVault(password) → salt+随机VMK→KEK→wrappedVMK
        R->>S: write(VaultFile)
        R->>R: unlockWithPassword(password)（立即解锁）
    else 解锁
        R->>C: unlockWithPassword(password, file)（检查 lockedUntil）
        C-->>R: Session(VMK, 解密条目) 或 失败
        alt 失败
            R->>S: 写回 failedAttempts/lockedUntil
        else 成功
            R->>S: 写回清零计数
        end
    end
    R-->>VM: UnlockResult
    VM-->>U: refresh / toast / 进入 Home
```

### 8.2 条目新增 / 编辑

`ItemEditorScreen` 本地状态编辑 → 保存回调 `saveItem(item)` → `VaultRepository.addItem/updateItem` 更新内存 `VaultSession.items` → `persist()` 用 VMK `sealAll` → `VaultFile.items` 更新 → `VaultStore.write`（tmp+fsync+rename，旧文件备份为 `.bak`）→ `refresh()`。

### 8.3 加密图片：导入与回删原图

```mermaid
sequenceDiagram
    participant P as AlbumPickerScreen
    participant VA as VaultApp
    participant VM as VaultViewModel
    participant R as VaultRepository
    participant M as MediaAlbumService
    participant S as EncryptedMediaStore
    P->>VA: onConfirm(uris)（可任意多张）
    VA->>VM: pickAndEncryptImages(context, uris)
    loop 每张 uri
        VM->>R: addMediaFromUris
        R->>M: readBytes(uri) / displayName / mimeType
        R->>R: MediaCrypto.seal(VMK, 新UUID, bytes)
        R->>S: write(id, sealed) → vault/media/<id>.enc
        R->>R: entries += MediaEntry(kind=image)
    end
    R->>S: 更新 vault 文件中的 sealedMediaIndex（加密）
    R-->>VM: MediaAddOutcome(added, failed, succeededUris)
    VM->>VA: 仅对加密成功的 uris 调 createDeleteRequest
    VA->>M: Android 11+ 系统确认框；≤Android 10 deleteLegacy
    M-->>VM: onAlbumDeleteResult(success)
```

查看：`MediaGalleryScreen` 用 `loadImage(id, thumbnail=true)` 采样解码缓存；点击进入 `MediaViewerScreen`，`loadImage(id,false)` 解全图；底部「下载」→ `downloadMediaImage` 解密→`saveImageToGallery` 写 `Pictures/私语`（原始字节无损）；删除→`deleteMedia` 删密文+缩略图+更新索引。

### 8.4 加密视频：导入、加密、删除原视频

```mermaid
sequenceDiagram
    participant P as VideoPickerScreen
    participant VM as VaultViewModel
    participant R as VaultRepository
    participant VC as VideoCrypto
    participant M as MediaAlbumService
    participant S as EncryptedMediaStore
    P->>VM: pickAndEncryptVideos(uris)
    VM->>VM: progressText = 正在加密 i/n
    loop 每个视频
        VM->>R: addVideosFromUris
        R->>M: readVideoInfo(uri)（时长/尺寸/大小）
        alt 剩余空间 < 原大小 + 73B + 32MiB
            R->>R: failed++ / insufficientSpace++
        else 空间足够
            R->>VC: encryptToFile(VMK, id, inputStream, tmp)
            VC-->>R: Meta(chunkSize, chunkCount, plaintextSize)
            R->>S: rename tmp → vault/media/<id>.enc
            R->>M: extractVideoFrame → JPEG → MediaCrypto.sealThumb
            R->>S: write(id, sealedThumb, ".thumb")
            R->>S: saveMediaIndex(entries)（每个视频后落盘）
        end
    end
    R-->>VM: VideoAddOutcome(added, failed, storeUris, otherUris, lowSpace)
    VM->>M: otherUris 尝试 deleteSafDocument
    VM->>M: storeUris → createDeleteRequest（或 deleteLegacy）
```

### 8.5 视频播放（不落明文）

```mermaid
sequenceDiagram
    participant VS as VideoPlayerScreen
    participant EX as ExoPlayer(Media3)
    participant DS as VideoDataSource
    participant VC as VideoCrypto.Reader
    VS->>EX: ProgressiveMediaSource(DataSource.Factory)
    EX->>DS: open(DataSpec position/length)
    DS->>VC: openReader(file, keyProvider(), id)
    VC->>VC: 校验 SYV1 头/元数据/文件长度
    loop 播放与 seek
        EX->>DS: read(buffer, offset, length)
        DS->>VC: read(position, buffer, ...)
        VC->>VC: 按块号读取 [IV][密文+Tag]，验证 AAD 后解密（缓存最近 1 块）
        VC-->>DS: 明文片段（仅在内存）
        DS-->>EX: 明文片段
    end
    VS->>VS: ON_STOP → pause；离页/锁库 → release + 清缓冲
```

### 8.6 备份导出 / 导入

- **导出**：设置页「分享导出」→ `createShareFile` 写入 `cacheDir/exports/…vault` → `FileProvider` 授权的 `ACTION_SEND` 选择器；或「导出到文件」→ SAF `CreateDocument` → `exportToUri`。Payload 的生成规则见 §5.1。
- **导入**：SAF `OpenDocument` → 密码对话框 → `importFromUri`：`readBackup` 解到 `cacheDir/import-<uuid>` → `validateImport` → `unlockWithPassword` 验证密码 → 写新 `VaultFile` → `purgeAll` 媒体 → 还原媒体密文（旧 JSON 走 base64、ZIP 走 `restoreFile`）→ 重新解锁 → 清理临时目录。

### 8.7 锁库

手动：主页右下「一键锁定」/ 列表页锁图标 → `VaultViewModel.lock()`（VMK 清零、清缓存、清剪贴板、刷新 → `Route.Unlock`）。
自动：`MainActivity` 的 `onStop` 记时间、`onStart` 比较 `autoLockSeconds` → `lock()` 并提示「已自动锁定」；`VaultRepository.lock()` 同步失效所有会话引用。

---

### 8.8 条目图片备注（v1.6.0）

```mermaid
sequenceDiagram
    actor U as 用户
    participant E as ItemEditorScreen
    participant P as AlbumPickerDialog
    participant VM as VaultViewModel
    participant R as VaultRepository
    participant N as NoteImageProcessor
    participant M as EncryptedMediaStore
    participant V as VaultStore
    U->>E: 点「从相册添加」（Dialog 内 AlbumPickerScreen 多选）或「拍照」（TakePicture → cache/note-camera）
    E->>E: stagedUris 暂存；编辑页显示本地缩略图与已有备注缩略图（可标记移除）
    U->>E: 点「保存」
    E->>VM: saveItem(item, newUris, removedIds, tempFiles)
    VM->>R: saveItemWithNoteImages(...)
    loop 每张新图
        R->>N: prepare(uri)：采样解码 → EXIF 旋正 → 长边≤2048 JPEG88（剥离 EXIF）
        R->>R: MediaCrypto.sealNote(VMK, itemId, imageId, bytes)（AAD 绑定条目+图片）
        R->>M: write(imageId, sealed)
    end
    R->>R: active.upsert(item.copy(noteImageIds = keep + added))
    R->>V: persistAll(remainingEntries)：一次性写入条目密文 + 媒体索引密文
    R->>M: 删除被移除/级联的密文文件
    VM->>VM: 删除拍照临时明文文件、清缓存、refresh（mediaEntries 排除备注图，noteEntries 重建）
    VM-->>E: onDone → 返回列表；失败则留在编辑页并提示
```

- 编辑器（`ItemEditorScreen`）新增 `loadNoteImage / onMessage / onSave(item, newUris, removedIds, tempFiles)` 参数与「图片备注」区；相册多选复用 `AlbumPickerScreen(confirmLabel, hintText)` 嵌入全屏 `Dialog`；拍照用 `ActivityResultContracts.TakePicture` + 现有 `FileProvider`（`xml/file_paths.xml` 新增 `note-camera/`），不申请 `CAMERA` 权限。
- 详情页（`ItemDetailScreen`）新增 `noteEntries/loadNoteImage/onOpenNoteImage`，三列网格缩略图；`Route.NoteViewer(itemId, index)` → `NoteViewerScreen`（复用 `MediaZoomPage` 缩放，支持下载到相册与删除确认）；删除条目/删除单图的确认框会提示关联备注图一并删除。
- 仓库新增：`NoteSaveOutcome`、`saveItemWithNoteImages`、`noteEntries`、`allNoteEntries`、`readNoteImageBytes`、`deleteNoteImage`；`deleteItem` 级联删除 `ownerItemId == id` 与 `noteImageIds` 的密文；`mediaEntries()` 只返回 `ownerItemId == null` 的相册图片；`persistAll(entries?)` 把条目密文与媒体索引密文一次落盘。`NoteImageProcessor` 负责压缩/旋正/剥离 EXIF（明文只在内存，完成后 `wipe`）。
- `VaultViewModel`：`VaultUiState.noteEntries` 映射；`saveItem(context, item, newUris, removedIds, tempFiles, onDone)` 带进度遮罩（`progressText = 正在加密图片备注 i/n`），成功才删拍照临时文件；新增 `loadNoteImage`（缩略图缓存 key=`note:<id>`）、`downloadNoteImage`、`deleteNoteImage`。

---

### 8.9 本地多模态 AI 与重复检查（v1.6.0）

**目标**：在无网络权限的前提下，用手机本地小模型完成「条目图片备注识别」与「加密相册图片 AI 分析、重复检查」，模型内存可与主进程隔离、可复用。

1. **模型与运行时**
   - 模型：Qwen3.5-0.8B（Unsloth `Qwen3.5-0.8B-GGUF`），主模型 `Qwen3.5-0.8B-Q4_K_M.gguf`（532,517,120 字节，SHA-256 `bd258782…21dc517`）+ 视觉投影 `mmproj-F16.gguf`（204,987,232 字节，SHA-256 `56e4c6cf…a2453`），Apache-2.0；`general.architecture=qwen35`。
   - 运行时：llama.cpp（HEAD `a08d6ab`，含 `tools/mtmd` 多模态 C API）用 NDK r27c + CMake 3.31 + Ninja 交叉编译为单一 `libvaultllm.so`（arm64-v8a，android-28，`c++_static`，`GGML_OPENMP=OFF`、`GGML_NATIVE=OFF`、`LLAMA_BUILD_TOOLS/TESTS/EXAMPLES/SERVER/APP=OFF`、`LLAMA_BUILD_MTMD=ON`、`MTMD_VIDEO=OFF`），静态链接 `mtmd + llama + ggml + vendor-*`，`--gc-sections` + `llvm-strip --strip-debug` 后约 9.15 MB，仅导出 5 个 JNI 符号。
   - JNI 桥接：`llm/native/llm_bridge.cpp`（`com.vaultguard.llm.LlmNative`）：`nativeLoad(model, mmproj, threads, nCtx, nBatch, imageMaxTokens)`、`nativeDescribe(jpeg, prompt, maxTokens)`、`nativeRelease`、`nativeIsLoaded`、`nativeLastError`。全局单实例 + `std::mutex` 串行。
   - 请求流程（native）：`llama_model_load_from_file`（CPU，自动 mmap）→ `llama_init_from_model`（`n_ctx=2048`、`n_batch=512`、`no_perf=true`）→ `mtmd_init_from_file`（`use_gpu=false`、`image_max_tokens=256`）→ 采样链 `penalties(64,1.05) → top_k(40) → top_p(0.9) → temp(0.3) → dist(seed)` + `llama_batch_ext`。每次识别：`llama_memory_clear` → `llama_sampler_reset` → `mtmd_helper_bitmap_init_from_buf`（Wuffs 解码 JPEG）→ `mtmd_tokenize`（文本含 `<__media__>`）→ `mtmd_helper_eval_chunks` → 逐 token 采样（终止于 EOG 或 `<|im_end|>` 或达到上限）。
   - 提示词包装：native 侧按 Qwen3.5 ChatML 非思考模式拼接 `<|im_start|>user\n<__media__>\n{指令}<|im_end|>\n<|im_start|>assistant\n thinking\n\n</think>\n\n`（`add_special=true`），避免 0.8B 基础补全跑偏；Kotlin 侧只提供 `<__media__>` 占位标记 + 中文指令。

2. **`:llm` 独立进程与可复用模块 `:llmcore`**
   - `llmcore` 是 Android Library，被 `:app` 以 `implementation(project(":llmcore"))` 引用；其他应用可直接依赖其 AAR（含 `.so`、Manifest 与混淆规则），无需重写推理代码。
   - 库内 Manifest 声明 `com.vaultguard.llm.LlmService`（`android:exported=false`、`android:process=":llm"`）；模型常驻 `:llm` 进程，主进程只负责 UI。应用锁定、设置点「释放模型内存」或进程被回收即释放；模型加载失败/内存不足以负错误码 + 中文原因返回。
   - IPC：`LlmClient`（suspend）→ `Messenger` + `Bundle`（byte[] 传 768px JPEG）→ `LlmService` 单线程 `ExecutorService` 串行处理 `MSG_LOAD / MSG_DESCRIBE / MSG_RELEASE / MSG_STATUS`，`replyTo` 回传 `ok/error/text`。客户端按 `bindService(BIND_AUTO_CREATE)` 懒绑定，`onServiceDisconnected` 清空 messenger 下次重连；`loadModel` 幂等（服务记录已加载 key，参数一致直接返回）。
   - 文件：`LlmService.kt`（服务实现）、`LlmClient.kt`（客户端，`LlmConfig(threads=4, nCtx=2048, nBatch=512, imageMaxTokens=256)`）、`LlmNative.kt`（JNI 声明，`loadLibrary("vaultllm")`）、`LlmConfig.kt`。
   - 复用约定：模型文件路径由调用方传入；VaultGuard 约定放 `filesDir/llm/`，其他应用可放自己的目录或共享位置。注意 `.so` 目前仅 `arm64-v8a`。

3. **模型管理（应用侧 `LocalLlm`）**
   - 设置 →「本地 AI 模型（离线）」：「导入模型文件」用 SAF `OpenMultipleDocuments` 一次多选主模型 + mmproj（按文件名含 `mmproj` 区分，均需 `.gguf`）；导入前释放 `:llm` 内旧模型、检查可用空间（文件大小 + 128 MB 余量）；流式复制到 `*.part` → 校验 GGUF 魔数 + 最小 1 MB → 原子改名到固定文件名；`*/*` 选择器，不申请存储权限（SAF 授权）。
   - 「释放模型内存」→ `LlmClient.releaseModel()`；「删除模型」→ 释放 + 删除两个文件；`refresh()` 时刷新 `VaultUiState.llmStatus`。

4. **条目图片备注 AI 识别**
   - `NoteViewerScreen` 底部「AI 识别这张图片 / 重新 AI 识别」→ `VaultViewModel.describeNoteImage(itemId, imageId)` → `readNoteImageBytes` 解密 → `LlmImagePreparer`（长边 ≤768、JPEG82，纯内存，用完 `wipe`）→ `LocalLlm.describeImage(bytes, AiPromptTemplates.NOTE_INSTRUCTION)` → `AiResultParser.parse`（宽松解析「描述/标签/类别」，失败退化为首行）→ `saveMediaAiResult` 写回加密媒体索引 → `VaultUiState.aiResult` 弹出确认框：显示描述/类别/标签，可「写入条目备注」→ `appendItemNote(itemId, "AI识别：<描述>")`（只追加 `note` 字段，不动任何敏感字段），或「关闭」。
   - 备注图 AI 结果也随 `MediaEntry.aiCaption/aiTags/aiCategory/aiAnalyzedAt/aiModel` 加密保存，`NoteViewerScreen` 在图片下方展示。

5. **加密相册图片 AI 分析**
   - 相册页「AI 分析图片」→ `VaultViewModel.analyzeGalleryImages()`：对 `aiCaption` 为空的相册图片（不含视频、不含备注图）逐张 `readMediaBytes` → 预处理 → `GALLERY_INSTRUCTION` → 解析 → `saveMediaAiResult`，进度遮罩显示 `正在分析图片 i/n`，单张失败继续；完成后刷新列表，`MediaViewerScreen` 底部显示 `AI：描述 · 类别 · 标签`。
   - 模型未安装时提示先到设置导入。

6. **重复图片检查（v1.6.0）**
   - 指纹：`ImageFingerprint.compute(bytes)` = 明文 SHA-256（精确）+ dHash 64 位（9×8 灰度相邻比较，16 位十六进制）。新导入图片在 `addMediaFromUris` 入库时计算；历史图片首次查重由 `ensureGalleryFingerprints` 逐张解密补算并写回索引。
   - 算法：`DuplicateFinder.group(digests, threshold=8)`（纯 Kotlin、无 Android 依赖、已单测）：SHA-256 相同或 dHash 汉明距离 ≤8 的图片两两并查集合并，返回 ≥2 张的连通分量，按「完全相同优先 → 组大小 → 最小距离」排序。
   - UI：相册页「重复图片检查」→ `scanDuplicates()`（进度 `正在比对图片指纹 i/n`）→ `Route.Duplicates` → `DuplicateScreen`：每组第一张默认保留，其余默认勾选「待删除」；每组全部勾选时禁用删除并提示；「删除所选 K 张」→ `deleteGalleryImages(ids)`（只删相册图片，不删备注图/视频；一次落盘索引后删除密文）→ 自动重扫刷新结果。扫描结果存 `VaultUiState.duplicateGroups`，相册增删图片或锁定时清空。

7. **安全边界**
   - 全程无网络权限；图片、模型、AI 结果都不出设备；送模型的图片只在内存中以 768px JPEG 存在，用后清零；AI 结果与指纹仅写入已加密的媒体索引；模型文件不打包进 APK、不参与备份。

## 9. 构建、签名与发布

### 9.1 工具链与命令

- JDK 17（本机 `.build-tools` 内为 17.0.21.1+2）、Gradle 8.9、Android SDK Platform 35、Build-Tools 35.0.0。
- 常用命令（在 `VaultGuard/` 下）：

```bash
./gradlew testDebugUnitTest     # JVM 单测（373 个）
./gradlew assembleDebug         # 调试包 → app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease       # 正式包（R8+资源收缩+签名）→ app/build/outputs/apk/release/app-release.apk
```

- Windows 下若中文路径导致 AAPT/测试执行器异常，本机使用 ASCII 镜像目录 `D:\vaultguard-build\project`（`D:\vaultguard-build` 为联接）构建；工具链与 Gradle 缓存位于 `.build-tools` / `gradle-home`。
- `settings.gradle.kts` 使用阿里云 / 腾讯云 Maven 镜像；依赖解析不需要外网缓存以外的配置。
- `:llmcore` 模块：根 `build.gradle.kts` 的 `buildscript` 以 `classpath("com.android.tools.build:gradle:8.7.3")` 引入 AGP，子模块 `plugins { id("com.android.library") }` 不写版本、不再解析插件标记，保证离线构建可用；并显式 `buildToolsVersion = "35.0.0"`、`minSdk = 28`。
- 原生库构建（需要 `.build-tools/llama.cpp`、`android-ndk-r27c`、`cmake-pkg/bin/{cmake,ninja}`）：

```bash
bash llm/build-android.sh
# 等价的 CMake 配置（本机在 D://vaultguard-build 用 ASCII 路径执行）：
#   cmake -G Ninja -S llm/native -B <build> -DCMAKE_TOOLCHAIN_FILE=<ndk>/build/cmake/android.toolchain.cmake \
#     -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_static \
#     -DCMAKE_BUILD_TYPE=Release -DLLAMA_SRC=<llama.cpp 路径>
#   cmake --build <build> --target vaultllm -j 8
# 产物：libvaultllm.so → llmcore/src/main/jniLibs/arm64-v8a/libvaultllm.so
```

- 模型文件（不随仓库/APK）：`D://workbuddy工作区//个人密码保险箱//模型//Qwen3.5-0.8B//{Qwen3.5-0.8B-Q4_K_M.gguf, mmproj-F16.gguf}`，来自 `hf-mirror.com/unsloth/Qwen3.5-0.8B-GGUF`；用户复制到手机后在应用内设置页一次多选导入。

### 9.2 签名与混淆

- 正式签名读取根目录 `keystore.properties`（`storeFile/storePassword/keyAlias/keyPassword`，已 `.gitignore`）指向 `keystore/siyu-release.jks`（RSA 4096、PKCS12、别名 `siyu`、10000 天）；仅启用 v2+v3（minSdk 28 无需 v1）。
- Release 构建：`isMinifyEnabled=true`、`isShrinkResources=true`、`resourceConfigurations=["zh","zh-rCN","en"]`、打包排除常见 META-INF 冗余。
- `proguard-rules.pro` 关键保留：`kotlinx.serialization` 的 `Companion`/`serializer()`；应用内 `$$serializer`；枚举全部成员（密文 JSON 里落盘的是 `PASSWORD/CARD/...` 常量名）；`VideoDataSource` 兜底。
- 混淆映射输出到 `release-mapping/mapping-<version>.txt`（本地留存，用于还原线上崩溃堆栈；不入库）。
- 交付流程：构建 → `apksigner verify`（v2/v3）与 `zipalign -c` 校验 → 复制 `app-release.apk` 为 `安装包/私语-v<version>-release.apk`；旧版本包与映射是否保留以用户指示为准。

### 9.3 当前交付基线（v1.19.0）

- APK：`D://workbuddy工作区//个人密码保险箱//安装包//私语-v1.19.0-release.apk`（13,898,935 字节 ≈13.26 MiB，含 `lib/arm64-v8a/libvaultllm.so`），SHA-256 `291c8c12687e84fb6f9d69012aea4f838f5cf415eda678f8a89e038431ff9e57`，v2+v3 签名（证书 SHA-256 `fe400d117636797e8d53b342a7970241a78989d2a0304f4f3b6300e2d69cc21e`，与 v1.14.1 同证书可覆盖升级），versionCode 37 / versionName 1.19.0。
- 权限不变：`READ_MEDIA_IMAGES`、`READ_MEDIA_VIDEO`、`READ_EXTERNAL_STORAGE(≤32)`、`WRITE_EXTERNAL_STORAGE(≤28)`、`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`；无网络权限；不新增 `CAMERA`。本地 AI 依赖 `arm64-v8a`（其他 ABI 无 `libvaultllm.so`）。
- 测试：`testDebugUnitTest` 373/373 通过（v1.19.0 增补：`VaultLexiconTest` 6、`ChatIntentRouterTest` +2；此前 v1.18.0 的 `UnlockPolicyTest` 6、v1.17.0 的 `ChatIntentRouterTest` 4、`FreeChatTest` 8、`VideoIndexManagerTest` +2 等与各域测试保持不变，明细见 §10）；`assembleRelease` 成功。
- 模型文件：`模型\Qwen3.5-0.8B\Qwen3.5-0.8B-Q4_K_M.gguf`（532,517,120 B，SHA-256 `bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517`）、`mmproj-F16.gguf`（204,987,232 B，SHA-256 `56e4c6cfe73b0c82e3e82bc518d7591997e61d81f723fc41a586f4fa69ea2453`）；需用户手动导入应用（不随 APK）。
- 未做：真机/模拟器实测（本机无设备）——v1.19.0 的误报话术直接自由对话与真实保险箱话术回归、思考期提示；系统返回键逐级返回与主页退出、解锁页/主页/设置版本显示、连续输错 2/3/4 次锁定提示与第 5 次清空重置（含模型文件删除后重新导入）、设置页绝对存储路径展示与复制、视频索引锁定/解锁快速切换、0.8B 自由对话/图片问答/文件问答效果、原生推理耗时与超时取消（B3）、域内短提示词选对率、Office 大文件提取耗时、摘要质量均待真机验证；PDF / 旧版二进制 Office 不支持内置提取文字（也不支持生成 AI 摘要与文件问答正文提取）；m3u8/HLS 仍未支持。下一步计划见 [ROADMAP.md](./ROADMAP.md) 与 [AI_EFFICIENCY.md](./AI_EFFICIENCY.md)。

### 9.4 Git 提交与远端同步

- 远端：`origin` → `https://github.com/zbx44/VaultGuard.git`（public），默认分支 `main`；本地仓库位于 `D:\workbuddy工作区\个人密码保险箱\VaultGuard`。
- **硬性规则：每次更新（代码/资源/文档/配置）完成并验证后，必须提交并推送到 `origin main`，不得只留在本地。** 提交信息格式：`<type>: <变更摘要>（v<版本>，如适用）`，常用 `feat` / `fix` / `docs` / `build` / `refactor` / `test` / `chore`。
- 提交前检查：`git status --short` 核对改动范围；确认 `ARCHITECTURE.md`、`PRODUCT.md`、`README.md` / `说明.md` 已同步；确认暂存区不含 `keystore.properties`、`keystore/`、`release-mapping/`、`*.apk`、`.build-tools/`（均已在 `.gitignore`）。
- 推送后核对：`git rev-parse HEAD` 与 `git ls-remote origin refs/heads/main` 一致，`git status -sb` 显示与 `origin/main` 同步。
- 本机访问 GitHub 的 TLS 变通（代理导致 schannel 证书吊销检查失败时必需）：

```bash
GIT_TERMINAL_PROMPT=0 GIT_SSL_NO_VERIFY=0 \
  git -c http.schannelCheckRevoke=false -c http.schannelUseSSLCAInfo=false push -u origin main
```

- 认证依赖 Windows 凭据管理器中 `zbx44` 的 PAT（repo 权限）；推送 401/403 时停下来向用户索要新 PAT，不把令牌写进仓库、命令行历史或文档。
- 禁止 force push 与改写已推送历史；若远端已有新提交，先 `fetch` 查看再合并/变基解决。

---

## 10. 测试覆盖

`app/src/test/.../CryptoCoreTest.kt`（JVM，无 Android 依赖）：

1. PBKDF2 稳定派生、错误密码不同。
2. AES-GCM AAD 往返、密文被改/AAD 不匹配抛 `AEADBadTagException`。
3. `VaultFile` JSON 往返且不含 `password` 字样。
4. 密码生成器默认 10 位、范围 6~20 位（超界自动夹取）、选项/字符集齐全；主密码强度评估；6 位最低规则与弱密码提示。
5. 旧 `biometric*` JSON 字段被忽略且重写后消失。
6. TOTP 符合 RFC 6238 测试向量、Base32 非法/6 位/剩余秒数。
7. 图片加密往返与 ID 绑定；媒体索引往返；旧 `VaultItem` JSON 缺省字段兼容。
8. 旧 `MediaEntry` JSON 默认按图片；图片/视频往返。
9. 视频分块往返、跨块顺序读、随机偏移读、ID/密钥绑定。
10. 视频密文篡改、块重排、截断、头部 salt 篡改、尾部追加均被拒绝。
11. 空视频（仅头）与缩略图 AAD 绑定。
12. 条目图片备注 AAD 绑定条目 ID 与图片 ID（换条目/换图片/按相册 AAD 打开均失败）；旧 `VaultItem`/`MediaEntry` 缺省 `noteImageIds`/`ownerItemId` 兼容。

13. `DuplicateFinderTest`（4 个，JVM 无 Android 依赖）：SHA-256 相同即使无感知哈希也成组；dHash 阈值内（距离 2）成组而距离 16 不成组；空感知哈希不参与近似匹配、`hammingHex` 对非 16 位输入返回 65、全 0 与全 1 距离 64；阈值包含边界且传递链（a-b=4, b-c=4, a-c=8）合并为一组。
14. `AiResultParserTest`（5 个）：标准三行（含 `<|im_start|>`/`<|im_end|>`）解析；编号/英文冒号/Tags 前缀与标签去重；非结构化输出退化为首行描述；纯特殊 token 输出为空；`LocalLlm.cleanOutput` 去特殊 token 与截断后缀。
15. 文件域（v1.12.0，JVM 无 Android 依赖）：`FileCipherTest`（6 个：清单往返且不含文件名/文件夹明文与随机 IV、回收站字段往返、错密钥/篡改/非 JSON 失败、全文索引往返且不含明文、清单/全文/笔记索引密文 AAD 互不可解、空索引往返）；`FileCryptoTest`（3 个：文件密文 SYV1 往返 + 随机块读取 + 尾部读取、`file:` 命名空间与视频密文互不可解 / 错密钥 / 错 fileId 拒绝、空文件）；`FileSearchTest`（10 个：文件名合法性、导入名清洗与超长保扩展名、文件夹归一（别名/斜杠/非法字符/30 字段/5 级/100 字）、导航辅助（folderLabel/parentFolder/childName/inFolder）、类型标签、文件名/文件夹/类型三类检索 + 英文大小写不敏感、打分排序与同分 fileId 升序 + 仅权重 2 词元生效、改名/移动清旧词元 + 重复 upsert 幂等、回收站移除与恢复/永久删除、超长查询截断）；`FileToolsTest`（16 个：搜索卡片与模型视图（type/size/updatedAt）、folder 范围与默认 limit 20、空结果提示、「加密文件」引导，改名先确认后执行且确认卡/审计/modelView 正确、取消不改动、回收站文件不可改名、移动（含多级文件夹）、根目录别名归一、目标缺失回执，删除进回收站与缺失 ID 文案、全部非法参数（缺 fileId/newName/folder/fileIds、非法字符、超长、非法 ID、超 50 项、limit 越界、不支持参数）均不触碰存储、一行式指令解析与路径样值拒绝、规划器对文件写工具强制确认、spec 指南与提示词规则）。
16. 本地 RAG（v1.13.0，JVM 无 Android 依赖）：`LocalRagTest`（13 个：中英数混合分词与标点忽略、字符 bigram、中文关键词排序与片段、标题命中优于正文、标签命中召回、英文大小写不敏感与半词不命中、字符通道召回换位拼写、无关查询不召回、单字退回 unigram、每对象片段上限与 limit 夹取、同分排序、空输入与超长查询、空正文仅标题召回）；`KnowledgeCorpusTest`（8 个：长笔记分块与重叠、句边界断开、空正文与无标题、文件类型/文件夹与根目录、账号敏感字段（密码/完整卡号/证件号/OTP 密钥/SECRET 字段）绝不进入语料、各类型标题回退与安全笔记跳过、媒体描述/标签/视频片段文本、回收站/备注图跳过与超长截断）；`RagPromptsTest`（5 个：提示词规则与最多 5 条资料、单条资料截断与缺片段回退、摘录降级、cleanAnswer 前缀/代码围栏/控制符/引号/截断、问题清洗）；`RagToolsTest`（8 个：回答与 Rag 卡片/提示词/modelView 不回传正文、来源多类型与同 refId 去重、回答器异常或空白时降级、无命中与空语料不调模型、全部非法参数不触碰存储、limit 与默认 5、紧凑指令解析/路径样值拒绝/规划器按只读执行、spec 指南与 7 条示例裁剪）。
17. 笔记域（v1.11.0，JVM 无 Android 依赖）：`NoteFulltextTest`（10 个：中文单字/双字权重与英文单词小写、检索加权排序与单字不误召回、标题/标签入索引、upsert 替换旧词元与 remove 清空 postings、回收站不入索引、超长截断至 4000 字、snippet 居中与省略号、derive/normalize 标题、标签清洗、正文规范化）；`NoteCipherTest`（6 个：笔记密文往返且不含明文、随机 IV、回收站字段往返、错密钥/错 noteId/篡改密文失败、索引与全文索引 AAD 互相隔离、空索引往返）；`NoteToolsTest`（12 个：新建确认后执行且确认卡/审计/模型视图不含正文、取消不写入、搜索卡片与片段、修改确认与目标标题、找不到笔记、删除进回收站与缺失 ID、参数校验、一行式指令含花括号与标签、正文允许路径样字符而标题不允许、规划器对笔记写工具强制确认）。
18. 两阶段域路由与低风险免确认（v1.14.0，JVM 无 Android 依赖）：`DomainRouterTest`（4 个：14 条明确请求按域路由、长词条压过短词条重叠、歧义/无信号返回 null 走单阶段（含“我上周记的笔记是什么”“把文档中台的密码转给同事”“找一下有账号的照片”与空串）、英文关键词大小写不敏感）；`ActionPlannerRoutingTest`（12 个：MEDIA 域提示词只含 2 条工具说明行且不含跨域工具、RAG 域只暴露 `ask_vault`、歧义输入走全量单阶段提示词且 1 次调用、LOW 预算跳过路由仍走单阶段、各域提示词明显短于全量且工具更少（ACCOUNT 1 / MEDIA 2 / NOTE 4 / FILE 4 / RAG 1，长度 < 全量的 0.65）、域内提示词只带本域规则、域内解析失败用全量提示词重试一次、两次失败不再第三次调用、域内 unknown 直接追问不二次调用、域内超时按不可用兜底、域内示例按域选取且编号仍为 1~7、用户文本清洗）；`RouteBenchmarkTest`（1 个：14 条用例的理想模型对比，两阶段平均候选 3.3 vs 单阶段 12、平均提示词 646 字符 vs 1732、预期识别率 0.82 vs 0.43，每句仍 1 次调用）；`ToolExecutorTest` 新增 5 个（默认关闭仍出确认卡；开关打开时 `update_tags/add_to_album/rename_file` 直接执行并审计 `auto_approve/ok/AI/null`；MEDIUM/HIGH 写操作仍待确认；开关每次调用实时读取；免确认执行异常返回「执行失败：…」并审计 `auto_approve/error:`）；`ChatEngineTest` 新增 2 个（低风险免确认跳过确认卡落为 `EXECUTED`；非低风险写仍确认且只审计 `prepare`）；`ToolRegistryTest` 新增 1 个（仅 `update_tags/add_to_album/rename_file` 为 LOW 可免确认，其余写工具为 MEDIUM/HIGH）；`ActionPlannerBudgetTest` 的 HIGH 用例改为断言域内提示词、新增歧义输入回退全量用例。

19. 视频描述与文件导入修复（v1.14.1，JVM 无 Android 依赖）：`VideoIndexModelsTest` +2（44 字完整药名列举不再被 30 字上限截成半句；结尾悬空顿号/逗号清理；超长描述优先在完整句末或分句处截断并加省略号，长度 ≤ `MAX_DESC` 且不以 `、`/`，` 结尾；提示词版本为 2、要求不超过 60 字且不再出现“不超过 30 字”）；`VideoIndexerTest` 续跑用例改用 `VideoSegmentPrompts.PROMPT_VERSION`；`VideoIndexManagerTest` +2（过期的已完成索引在自动索引开启且高/中档位时解锁自动重建；关闭自动索引时保留旧索引，手动 `reindex` 后按新规则重建）；`FileSpaceTest`（3 个：不存在的嵌套 `vault/files` 先建目录再测空间、不再误判为 0；需求为 0/负数或空间可测时不误拦截；ENOSPC / No space left 沿异常链识别，普通 IOException 不误判）。

20. 文件查看、下载与文件正文 RAG（v1.15.0，JVM 无 Android 依赖）：`FilePreviewTest`（9 个：txt/md/html/docx/xlsx/pptx 可查看类型与无扩展名 MIME 兜底、PDF/旧版 doc/xls/ppt/zip/apk/图片视频不可直接查看；UTF-8 / UTF-8 BOM / UTF-16 BOM / GB18030 回退解码；HTML 去 script/style/注释与标签、实体解码、块级换行与表格分隔；docx 段落提取；xlsx 共享字符串/数字/布尔/内联字符串与多工作表顺序；pptx 幻灯片顺序与段落合并；长文本按行截断并标记 truncated；损坏 zip / 缺少关键条目 / NONE 类型返回 null、空文本返回空串；安全上限常量）；`KnowledgeCorpusTest` +2（`fileDocs` 有正文时按 240 字切块并保留标题/文件夹，无正文回退 `file:<id>` 元数据文档；`build(fileTexts=…)` 纳入文件正文且回收站文件正文不入语料）；`RagToolsTest` +1（`KnowledgeCorpus.fileDocs` 生成的文件片段经 `ask_vault` 命中并作答，来源为 `FILE` 且带文件名/文件夹/摘录，正文不进 modelView）；`RagToolsTest` 无命中提示断言更新为「文件内容」。全套 `testDebugUnitTest` **331/331** 通过。

21. 笔记与可读文件的 AI 摘要与自动标签（v1.16.0，JVM 无 Android 依赖）：`AiDocDigestTest`（6 个：提示词含「摘要」「标签」规则与标题、正文截断到 600 字、长度预算；结构化两行解析与加粗/编号/中英文冒号/`#标签`/回显「输出：」等脏输出；非结构化输出退化为首句摘要与 `#tag` 提取；空输入与纯特殊 token 返回空；摘要 ≤120 字截断并加省略号、标签 ≤5 个各 ≤12 字去重过滤纯符号）；`NoteCipherTest` +1（aiSummary/aiTags/aiSummaryAt/aiModel 加密往返保留）；`FileCipherTest` +1（文件清单 ai* 字段加密往返保留）；`NoteFulltextTest` +1（aiSummary 与自动标签入倒排可检索、正文变更清空后旧 AI 词元失效）；`FileSearchTest` +1（文件 AI 摘要与标签入索引可被检索且卡片带 `aiSummary/tags`）；`KnowledgeCorpusTest` +1（笔记/文件片段以「摘要：…」开头并带合并标签，无摘要时保持原文本）；`FileToolsTest` +1（`search_files` 卡片与模型视图输出 `summary` 与自动标签）；`NoteToolsTest` +1（`search_notes` 模型视图输出合并标签与 `summary`）。全套 `testDebugUnitTest` **344/344** 通过。
22. 视频索引稳定性与主聊天自由对话 / 附件问答（v1.17.0，JVM 无 Android 依赖）：`VideoIndexManagerTest` +2（锁定后立刻解锁时旧协程收尾不会把已完成索引误改为暂停/清空；完成索引经历锁定解锁周期后仍为 COMPLETED 且不重复入队）；`ChatIntentRouterTest`（4 个：「找一下预算表的文件」「把文件 f-1 改名为年度预算」等保险箱操作命中；普通聊天「我忘记密码了怎么办」「今天天气怎么样」不命中；空白返回 false）；`FreeChatTest`（8 个：提示词带前 3 轮历史、无历史时不出现历史段、单轮文本与问题截断、`cleanReply` 清理特殊 token/前缀/空白并截断 600 字、文件提示词含文件名与截断正文、图片问题原样传给 vision、引擎缺 vision 报错与输出清理、`recentExchanges` 只配对用户+助手并取最近 3 轮）；`ChatEngineTest` 2 项补 `unknownIntent` 断言（低置信度澄清为 false，未知意图澄清为 true）；`ItemChatIntentTest` +1（「这张图片里有什么」「帮我识别这张图里的文字」「这张图里加了几个人」「图片中保存的是什么」「总结一下这张图片的内容」均不判为保存到个人信息）。全套 `testDebugUnitTest` **359/359** 通过。
23. 返回键、版本与主密码连续输错策略（v1.18.0，JVM 无 Android 依赖）：`UnlockPolicyTest`（6 个：第 1 次输错不锁定且剩余 4 次；第 2 次锁定 30 秒；第 3 次锁定 1 分钟；第 4 次锁定 2 分钟；第 5 次清空重置且超过 5 次同样清空；`CryptoConstants` 透传 5 次上限与 `[0,0,30s,60s,120s]` 阶梯、0 次不锁定）。全套 `testDebugUnitTest` **365/365** 通过。
24. 统一路由词表与聊天入口误报收紧（v1.19.0，JVM 无 Android 依赖）：`VaultLexiconTest`（6 个：五个域均有非空且不重复的信号词、共享资产名词去重且包含各域名词、触发短语包含笔记创建短语且去重、规则快路径账号/媒体词来自资产名词域线索、核心写操作词同时在规则拦截词与聊天写动作中、强动作与弱疑问词不重叠、复合词遮蔽后不触发）；`ChatIntentRouterTest` +2（7 个知识问题/过宽触发不命中：「密码学是什么」「文件加密是什么」「文件系统是什么」「文件是什么」「我记得密码学很有趣」「复利是怎么记的」「他之前说今天会下雨」；6 个收紧后仍命中：「我的银行卡是什么」「文档中台密码是多少」「我的文件有哪些」「我记过的东西里有没有报销流程」「我之前写过什么」「给加密相册里的照片加旅行标签」）。全套 `testDebugUnitTest` **373/373** 通过。
Android 仪器测试依赖已在 `build.gradle.kts` 声明但当前没有 `androidTest` 用例；真机交互验证由用户完成。

---

## 11. 已知限制、风险与技术债

- **测试边界**：现有 373 个用例均为 JVM 单测（覆盖加密/算法/存储信封/检索/AI 解析与规划/工具链与审计等纯逻辑），**没有 Android `androidTest` 仪器测试**；ViewModel、媒体导入、相册删除弹窗、ExoPlayer 播放、备份 ZIP 大文件路径、`llmcore`/native 真实推理均未经自动化真机验证（v1.5.0 起的真机项仍待设备实测反馈）。
- **本地 AI 时延与技术债（v1.14.0 基线）**：`nativeGenerate/nativeDescribe` 每次 `llama_memory_clear` 清空 KV 后整段重算预填充、无前缀缓存；解码只在 EOG/`<|im_end|>`/达到 `maxTokens` 时停止，无停止序列；Kotlin 侧 `withTimeout` 超时后 native 推理不会中止，`:llm` 单线程队列会让下一次请求排队；`LlmConfig(threads=4, nCtx=2048, nBatch=512, imageMaxTokens=256)` 固定未按设备调优；`no_perf=true` 无计时回传，自检的首 token 延迟用极短提示词、速度口径含预填充；`ActionPlanner` 无规划结果缓存，`RulePlanner` 仅覆盖账号快路径；`ItemExtractor` 对账号图片最多 3 次多模态推理（每次重新预填充图片）。v1.19.0 已收紧聊天入口规则误判（减少误入规划器导致的双重等待），但超时取消中断（B3）仍未实现。优化方案与验收口径见 [AI_EFFICIENCY.md](./AI_EFFICIENCY.md)。
- **视频格式**：`ProgressiveMediaSource` 只支持渐进式容器，**m3u8/HLS 分片视频不支持**（夸克等下载的分片视频可能无法播放）；无硬件解码/DRM 适配，超高清/特殊编码可能卡顿或黑屏（由 ExoPlayer 报错提示）。
- **夸克私有目录**：MediaStore 查不到的视频需在选择页用「文件选择器」SAF 兜底；SAF 选中的文件删除原文件为 best-effort，失败会提示手动删除。
- **图片加密内存占用**：图片整张读入内存后加密（`readBytes` + `seal`），超大图片/一次选很多张时内存峰值较高；图片导入无进度提示（视频有逐文件进度）。
- **备份**：导出为整体生成，含视频时 ZIP 无进度提示；导入会**整体覆盖**当前保险箱与媒体（仅在用备份密码验证成功后），不做合并；旧格式备份的图片密文 base64 会占较大内存；`MAX_VAULT_JSON_BYTES=64MiB` 上限。
- **并发**：`VaultRepository` 的 `cachedFile / indexCache` 为普通字段，依赖 ViewModel 单协程顺序调用；不要并发调用 Repository 的写操作；`VaultStore` 写有 `Mutex` 保护但读-改-写整体未加锁。
- **自动锁定计时**：基于 `SystemClock.elapsedRealtime` + 进程存活；进程被系统杀掉后需重新输入主密码（符合安全预期）；`autoLockSeconds=0` 表示切后台立即锁定。
- **Android 9 路径**：保存到相册与删除原图走旧 `WRITE_EXTERNAL_STORAGE` / `ContentResolver.delete` 分支，权限拒绝时仅提示，需实机确认。
- **旧指纹遗留**：只清理 Keystore 别名 `vaultguard_biometric_wrap_v1`；旧库中的 `biometric*` JSON 字段被反序列化忽略并在下次写盘丢弃，不破坏旧主密码解锁。
- **签名/映射**：`keystore.properties`、`keystore/`、`release-mapping/` 均不入库；本机若丢失将无法产出可覆盖升级的包，必须另行离线备份。R8 混淆后新加 `@Serializable` 类/枚举若未遵循现有 proguard 规则，可能导致旧密文读不出，改动数据模型时务必跑迁移测试。
- **权限**：不申请网络权限是刻意设计；任何引入联网 SDK/库都要确认不会合并网络权限并违背产品承诺。
- **README 与文档**：README 是面向使用者的概览；架构细节以本文件为准，出现差异先改文档再改代码或反之同步。
- **本地 AI（v1.6.0）**：`libvaultllm.so` 仅编译了 `arm64-v8a`（32 位/模拟器 x86 设备无法使用本地 AI）；模型 732 MB 需用户手动导入且占内部存储；Qwen3.5-0.8B 为 0.8B 小模型，识别描述质量与速度有限（4 线程预估数秒~数十秒/张，未经真机量化）；推理未在真机验证（`mtmd_helper_eval_chunks`/`llama_batch_ext` 流程仅编译通过，未运行）；首次加载模型会有数秒卡顿，批量 AI 分析逐张串行、耗时随张数线性增长；`LlmClient` 单连接、单请求超时 240s，若 `:llm` 进程被系统杀死会丢失已加载模型，下次调用自动重新加载；模型释放依赖锁库/手动/进程回收，未做低内存回调监听。
- **重复检查范围**：仅加密相册图片（不含条目备注图与视频）；dHash 对旋转/大幅裁剪/拼接不敏感，可能漏检或误报（阈值 8 可调）；历史图片首次扫描需逐张解密计算指纹，图多时有一次性耗时。

---

## 12. 扩展指南

### 新增条目类型
1. `ItemType` 追加枚举（中文 `displayName`，需要可创建则保持 `selectable=true`；当前 `SECURE_NOTE` 与 `OTP` 的 `selectable=false`，新建入口隐藏但旧数据仍可解码/展示）；同步确认 `proguard-rules.pro` 的枚举保留仍生效（针对整个包）。
2. `VaultItem` 追加带默认值的字段（保证旧密文可反序列化）。
3. `VaultItemFields.fieldsFor/updateField/searchableText` 补齐字段规格；`ItemScreen` 的 `ItemCard` 图标/详情展示按需补 `when` 分支；`VaultItem.subtitle` 补副标题。
4. 添加测试（旧 JSON 兼容、往返），构建 release 并人工核对旧库仍可解锁。
5. 数据格式无需改版本号（`ignoreUnknownKeys + 默认值` 已兼容）。

### 接入同步
实现 `VaultSyncAdapter`（`push/pull` 只收发密文字符串），在设置页增加入口；**禁止**上传明文、主密码、VMK；冲突策略必须显式设计（当前无合并逻辑，建议先做手动备份/恢复而非自动同步）。

### 新增媒体类型
在 `MediaKind` 增加常量；`EncryptedMediaStore` 已有 `suffix` 与通用 `fileFor`；在 `VaultRepository` 增加对应 `add…FromUris` 与 `…Entries`；如需流式加密可复用 `VideoCrypto` 的分块思路；别忘了 `EncryptedMediaStore.delete`、备份打包/还原与 `Import` 清理分支。

### 新增 AI 工具（v1.10 起 spec 驱动）
1. 在 `core/ai/tools/ToolRegistry.createDefault()` 中新增一个 `ToolSpec`：声明 `name/description/domain/keywords`、`argSchema`（参数名 → `ArgType`）、`readOnly/needConfirm/reversible/risk`；需要时补充 `argMaxLengths / argChoices / argIntRanges / argListItemMax / argListMaxSize / allowPathLikeArgs / requiredArgs / validateArgs / guide`。
2. 新域参数优先用 `ActionArgs.extra` + `withValue/text/items` 读写（或给 `ActionArgs` 加具名字段，但无需改解析器）；不要绕过 `VaultService` 直接碰路径、密钥或加密参数。
3. 写工具必须 `readOnly=false, needConfirm=true`，并显式标注 `risk`（v1.14.0 起）：仅「可逆、影响面小、目标明确」的写操作（如打标签、加相册、改名）可标 `ToolRisk.LOW` 并允许在用户开启「低风险写操作不再确认」时自动执行；新建/修改内容、移动、删除、清空、导入覆盖、新增个人信息一律 `MEDIUM` 或 `HIGH`，**必须保持人工确认**。通过 `resolveTargets` 返回受影响对象（`ToolTarget(id,label)`）并用 `confirmSummary` 生成确认卡文案；正文等长文本在 `auditExcludedArgs` 中排除审计。
4. 仅执行阶段的工具（结果卡/确认卡触发）设 `plannerVisible=false, stage=EXECUTE`；规划阶段可用的工具设默认值并在 `guide` 给出简洁的一行说明（新工具会按注册表自动进入提示词）。
5. 新资产域的存储与内存缓存：加密文件放 `store.rootDir` 对应子目录并采用「密文临时文件 + fsync + rename」原子写；内存缓存必须在 `VaultRepository` 的 `init` 块通过 `domainMemory.register("<domain>") { ... }` 登记清理动作；备份打包/导入与删除资产时的同步清理不要遗漏。
6. 补 JVM 单测：工具参数校验（`ToolRegistryTest`）、规划解析（`ActionPlanParserTest/ActionPlannerTest` 可用自定义 `ToolRegistry` 注入只属于测试的 spec）、写操作确认与审计不泄漏（`ToolExecutorTest`）。
7. 完整参考实现见 v1.11.0 笔记域与 v1.12.0 文件域：`core/model/{Note,FileDoc}.kt` + `core/{note,file}/…` + `VaultRepository` 对应域字段段 + `ToolRegistry` 4 个 `NOTE`/`FILE` 域 `ToolSpec` + `RepositoryVaultService` 覆盖 + `ui/{notes,files}/…Screens.kt` + 回收站/备份扩展；新增资产域按同一结构复制即可；只读检索型能力（如 v1.13.0 本地 RAG 的 `ask_vault`）可只加 `VaultService.knowledgeDocs()` 语料来源与一个只读 `ToolSpec`，不必新增持久化域。若新域需要按域裁剪提示词（缩短候选工具），只需在 `ToolDomain` 加枚举并往 `DomainRouter.LEXICON` 补词典、往 `ActionPrompts.DOMAIN_RULES` 补一条域规则、为 `EXAMPLE_DOMAINS` 指定示例（v1.14.0 两阶段路由参考实现）。

### 其他应用复用本地 LLM
1. 本地发布 `:llmcore` AAR（`./gradlew :llmcore:assembleRelease`，产物在 `llmcore/build/outputs/aar/`），或直接把 `llmcore/` 作为源码模块引入目标工程。
2. 目标工程 `implementation(project(":llmcore"))` 或 `implementation(files("libs/llmcore-release.aar"))`；依赖 `kotlinx-coroutines-android`；`:llm` 进程服务已由库 Manifest 自动合并，无需手动声明。
3. 调用 `LlmClient(context).loadModel(modelPath, mmprojPath)` → `describeImage(jpegBytes, "<__media__>\n指令")`；模型文件路径由调用方提供并自行负责导入/存储。修改原生部分后需重跑 `llm/build-android.sh` 并替换 `jniLibs`。

### 评审清单
改完任何功能必须过：`testDebugUnitTest` + `assembleRelease` → 检查 APK 权限/签名（无网络、无 USE_BIOMETRIC）→ 旧版数据/备份兼容 → 更新 `ARCHITECTURE.md`、`PRODUCT.md`、`README.md` / `说明.md`（如需）→ **提交并推送到 `origin main`，确认远端与本地 HEAD 一致**。


---

## 13. AI 原生交互（v1.7.0）

### 13.1 分层与文件

```
core/ai/action/ActionModels.kt      Intent、ActionArgs、ActionPlan、ActionDecision
core/ai/action/ActionPlanParser.kt  一行式指令 `工具|参数=值` 解析（`parseCompact`）+ 兼容完整 JSON 解析；参数白名单/类型/范围按 ToolRegistry 的 ToolSpec 校验（v1.10 起 spec 驱动，不再写死工具名）
core/ai/action/ActionPrompts.kt     few-shot 示例（7 条）+ 全量/域内两种提示词构建 + 重试提示词 + 用户文本清洗
core/ai/action/DomainRouter.kt      规则选域：按域词典（中文字数计分/英文小写包含）在有唯一最高分时返回域，否则 null（v1.14.0；v1.19.0 起词表来自 VaultLexicon）
core/ai/action/RulePlanner.kt       规则兜底规划器：模型误判 unknown/低置信度时把明显的账号查询还原为 search_accounts（剥离前后缀与停用词；写操作/媒体词不接管；v1.19.0 起词表来自 VaultLexicon）
core/ai/routing/VaultLexicon.kt    三路由共用的统一词表（资产名词/域信号/动作/触发/查询后缀/规则快路径词/复合词遮蔽表；v1.19.0）
core/ai/action/ActionPlanner.kt     ActionLlm 接口 + 规划决策（读取预算：maxTokens/超时/重试/few-shot；执行/追问/兜底）
core/ai/AiSelfCheck.kt              本地 AI 性能自检档案、4 档预算映射（AiTier/AiBudget/AiDegradation）与运行时预算状态
core/ai/ItemExtraction.kt          ItemExtraction + 分类型提示词（账号/银行卡/证件/其他）+ 宽松解析（别名、占位值、标题去标签、域名补网站名、补读合并）
core/ai/ItemExtractor.kt           图片分步识别：判类型 → 按类型提取 → 账号可疑时补读标题+账号（读取预算超时）
core/ai/ItemIntent.kt              聊天带图消息的新增意图规则（排除加标签/相册/删除等媒体操作）
core/ai/tools/VaultService.kt       领域门面接口（UI 与 AI 共用；AI 只能通过它访问存储）
core/ai/tools/ToolModels.kt         ToolSpec/ToolDomain/ToolRisk/ToolStage/PendingAction/ResultCardData/ToolOutput
core/ai/tools/ToolRegistry.kt       15 个工具（12 个可规划：search_accounts/search_media/update_tags/search_notes/create_note/update_note/delete_note/search_files/rename_file/move_file/delete_file/ask_vault；仅结果卡触发的 add_to_album/trash_media；仅聊天图片触发的 create_account）
core/ai/tools/ToolExecutor.kt       只读直接执行；低风险写操作在开关开启时免确认执行（审计 auto_approve）；其余写操作先待确认，confirm 后二次校验再执行
core/ai/tools/Audit.kt              AuditEntry/AuditFile/AuditLog/InMemoryAuditLog
core/ai/tools/RepositoryVaultService.kt  用 VaultRepository 实现 VaultService
core/ai/tools/RepositoryAuditLog.kt      审计落盘实现
core/ai/chat/ChatEngine.kt          handle / prepareAction / confirm / cancel → ChatTurn
ui/chat/ChatViewModel.kt / ChatScreen.kt 聊天首屏状态与界面
```

AppContainer 注册：`vaultService`、`auditLog`、`toolRegistry`、`toolExecutor`（v1.14.0 起注入 `autoApproveLowRisk = { settings.aiLowRiskAutoConfirm }`，每次执行实时读取开关）、`aiRuntime`（`AiBudgetState`）、`actionPlanner`（用 `LocalLlm.generateText` 适配 `ActionLlm`，`budgetProvider` 读取 `aiRuntime.budget`）、`chatEngine`。

### 13.2 指令格式与 ActionPlan 模型

模型主输出（v1.9.6 起）为一行指令，示例：

```
search_media|mediaType=photo|query=身份证|timeRange=last_week
ask_vault|question=报销流程
unknown
```

- 格式：`工具|参数=值|参数=值`，每行一条；`ActionPlanParser.parse` 先按紧凑格式逐行解析，再兼容完整 JSON（旧格式/测试可用）：

```json
{
  "intent": "search_media",
  "tool": "search_media",
  "args": { "mediaType": "any", "query": "身份证", "timeRange": "last_week", "limit": 20 },
  "confidence": 0.9,
  "needConfirm": false
}
```

- 可选工具与参数全部来自 `ToolRegistry` 中 `plannerVisible=true` 的 `ToolSpec`（当前 12 个：`search_accounts / search_media / update_tags / search_notes / create_note / update_note / delete_note / search_files / rename_file / move_file / delete_file / ask_vault`）；`add_to_album / trash_media`（结果卡触发）与 `create_account`（聊天图片触发）为 `plannerVisible=false`，模型无法点名。`Intent` 为枚举/值类，覆盖上述工具名与 `unknown`。
- 参数校验按 `ToolSpec.argSchema` 白名单（`ArgType`、`argMaxLengths / argChoices / argIntRanges / argListItemMax / argListMaxSize / allowPathLikeArgs / requiredArgs / validateArgs`）；默认规则仍拒绝参数名含 path/file/dir/uri/url/key/secret/password/token/vmk/kek/salt/iv/nonce/cipher/keystore，取值禁止 `content://`、`file://`、`/storage/`、`/sdcard/`、`/data/`、`/system/` 与反斜杠（笔记正文等长文本由 spec 的 `argMaxLengths` 显式放宽且用 `auditExcludedArgs` 排除出审计摘要）。
- 紧凑格式的 `confidence` 缺省为 0.9（JSON 输出缺省同值）；任何异常/越界参数返回 `PlanParseResult.Failure` 不抛出。`needConfirm` 由 `ActionPlanner.decide` 读取 `spec.readOnly/needConfirm` 决定，不信任模型输出。
- ActionPlanner：首次解析失败会用「重试提示词」再问一次；两次都失败→`Fallback`（模型不可用/解析失败时给兜底文案与人工入口）；`UNKNOWN`、低置信度→`Clarify` 追问，不猜。v1.9.0 起改为按 `AiBudgetState` 的预算执行：`maxTokens` 为输出上限，`timeoutMs` 为单次推理超时（`withTimeout`，超时也走兜底），`retries` 为解析失败后的重试次数（低频档为 0，只尝试一次），`fewShotCount` 决定 `ActionPrompts` 携带的示例数量；预算为「不可用」时不调用模型，直接返回规则兜底文案。v1.9.1 起模型对明显的账号查询误判 `UNKNOWN` 或低置信度时，`RulePlanner` 按规则还原为 `search_accounts`（如「文档中台密码」「个人信息里面文档中台密码」→ query=「文档中台」）；含修改/删除/转账/导出等写操作或照片/视频/标签等媒体词时不接管，仍走追问。`ToolRegistry` 规范化 `search_accounts.query` 时同样剥离「密码/账号/帮我查一下」等非关键词，避免整句塞进 query 检索不到标题。v1.14.0 起为两阶段路由：`ActionPlanner.plan` 在 `RulePlanner` 快路径之后、调模型之前用 `DomainRouter.routeByRules(input)` 选域；选中的域（且预算档不是 LOW）走 `planWithinDomain`——`ActionPrompts.buildDomainUserPrompt` 只列该域 2~4 个工具、仅该域规则与 2~3 条域内示例，解析失败时 `retryWithFullPrompt` 用全量提示词 `buildRetryPrompt` 重试一次；无信号/并列或 LOW 档走 `planSingleStage`（全量提示词，行为与旧版一致）；域内 `unknown`/低置信度直接 `Clarify` 不二次调用。最坏调用次数与 v1.13.0 相同。

### 13.3 工具注册与新增工具

每个工具是一个 `ToolSpec`：`name/description/domain/keywords/argSchema/readOnly/needConfirm/reversible/risk/plannerVisible/stage/execute`。`execute: suspend (ActionArgs, VaultService) -> ToolExecution`，只允许调用 `VaultService`，不得接触 `File`、密钥或加密参数。`risk: ToolRisk`（v1.14.0）默认 `if (readOnly) LOW else HIGH`；当前 LOW = `update_tags/add_to_album/rename_file`，MEDIUM = `create_note/update_note/move_file`，HIGH = `delete_note/delete_file/trash_media/create_account`。

新增工具步骤：
1. 在 `ToolRegistry.companion` 增加常量名与 `normalize…Args` 校验（只接受白名单字段并做范围限制）；
2. 在 `createDefault()` 追加 `ToolSpec`（只读 `readOnly=true`；写操作 `readOnly=false, needConfirm=true`，可撤销的设 `reversible=true`，并显式给出 `risk`）；规划阶段可用的工具保持 `plannerVisible=true`（默认值，会自动进入提示词与参数白名单），仅由结果卡/确认卡触发的工具设 `plannerVisible=false, stage=EXECUTE`（模型无法点名）；具体实现见 12 节「新增 AI 工具」与 v1.11.0 笔记域参考实现；
3. 在 `VaultService` 增加领域方法（参数只用 ID、查询词、标签、时间范围、limit、mediaType 等非敏感字段），并在 `RepositoryVaultService` 用带过滤的 `VaultRepository` 方法实现（不要暴露文件路径）；
4. 在 `ToolRegistry` 的 `execute…` 返回 `modelView`（只含安全字段的 JSON 字符串）+ `card: ResultCardData`（uiView）+ `text`（会进入聊天文本，禁止包含密码）；
5. 在 `ToolRegistryTest` / `ToolExecutorTest` 增加白名单、范围、确认、审计用例，在 `ChatScreen` 为新的 `ResultCardData` 变体增加卡片渲染。

### 13.4 确认与审计流程

1. `ToolExecutor.invoke(tool, args, actor)`：`registry.validate` 失败→审计 `invalid` + 可读错误；`spec.readOnly`→执行并审计 `execute/ok`，返回 `modelView + uiView`；v1.14.0 起再判 `canAutoApprove(spec)`（`!readOnly && needConfirm && risk == LOW && autoApproveLowRisk()`）→ `executeAutoApproved`：直接执行，成功审计 `auto_approve/ok`（`actor=AI`、`confirmationId=null`），返回文本带「已免确认直接执行（低风险）：…」；异常审计 `auto_approve/error:原因` 并返回「执行失败：…」；其余写工具→生成 `PendingAction`（`confirmationId`、摘要、`affectedIds/affectedLabels`、`reversible`、10 分钟 TTL），审计 `prepare/pending_confirm`，返回 `pending`（确认卡），**不执行**。
2. 用户点「确认执行」→ `ToolExecutor.confirm(confirmationId, MANUAL)`：一次性取出（重复确认报「确认已失效或不存在」）；过期→审计 `expired`；再次 `validate` 白名单与参数；执行；成功审计 `confirm/ok`，失败审计 `confirm/error`。
3. 用户点「取消」→ `ToolExecutor.cancel` 只移除待确认项并审计 `cancel/cancelled`。
4. 审计条目字段：`timestamp/actor(AI|MANUAL|SYSTEM)/tool/action/argsSummary/objectIds/result/confirmationId`。`argsSummary` 来自 `ActionArgs.summary()`，只含白名单参数；`result` 为 `ok/pending_confirm/cancelled/expired/invalid:原因/error:原因`。**任何字段都不写入密码、卡号、证件号或密钥**。
5. 审计存储：`vault/audit.enc.json`（独立于 `VaultFile`，不改现有密文格式），以 VMK 为密钥、AAD `vaultguard:audit:v1` 做 AES-256-GCM 加密；追加时读-改-写临时文件再原子改名，最多保留 300 条，文件超过 4 MiB 裁剪一半；导入备份时随 `mediaStore.purgeAll()` 一起删除。

### 13.5 聊天首屏与账号卡隐私边界

- `ChatEngine.handle` 返回 `ChatTurn(text, cards, pending, kind)`；`ChatViewModel` 映射为消息列表。`ChatScreen` 渲染消息气泡、账号卡、媒体卡、确认卡、执行结果卡与人工兜底入口（个人信息/加密相册/加密视频/回收站）；输入行左侧单个「+」按钮弹出「选择照片 / 拍照」菜单。
- v1.8.1：聊天选图改为应用内照片网格 `ChatPhotoPickerScreen`（读取 `MediaStore.Images`，权限 `READ_MEDIA_IMAGES`/`READ_EXTERNAL_STORAGE`，点选即返回聊天页作为待发送附件），不再经过系统文件选择器——规避部分华为/鸿蒙文件选择器首次进入缩略图空白、以及选图回来被自动锁定打断；拍照仍走系统相机（`TakePicture` + FileProvider `note-camera/`）。
- v1.8.1 外部界面豁免：`ui/common/ExternalFlow.kt` 提供 `LocalExternalLaunchNotifier`，由 `VaultApp` 注入 `VaultViewModel.onExternalLauncherStarted()`；所有会打开系统选择器/相机/文件选择器的按钮在 `launch` 前调用 `onLaunch()`，`VaultViewModel.onAppForeground()` 检测到 15 分钟内刚启动过外部界面时跳过这一次自动锁定（`lock()` 重置标记）——否则在「立即锁定」设置下选完照片/文件夹返回就会直接回到密码页。
- 账号卡（`AccountCard.fields`）中密码 `secret=true` 但**原值完整展示**，仅带「复制」按钮；`modelView`（JSON）只有 id/type/title/subtitle/tags，`ChatTurn.text` 与 AI 提示词/聊天记录都不包含密码值。用户问密码时，AI 只引导到账号卡由 UI 展示，不复述密码。
- 锁库时 `ChatViewModel.onLocked()` 清空消息与图片缓存；`VaultViewModel.lock()` 同时取消 UC 导入任务并清空进度状态。

### 13.6 本地模型文本生成扩展（与「不改 llmcore」约束的取舍）

M1 需要模型生成 ActionPlan 文本，而原 `llmcore` 只暴露多模态 `describeImage`。为保持现有接口与行为不变，仅做**向后兼容的新增**：
- `llm/native/llm_bridge.cpp` 新增导出 `Java_com_vaultguard_llm_LlmNative_nativeGenerate`（`llama_tokenize` 分词 → 分批 `llama_batch_ext_*` 预填充 → 采样到 EOG/`<|im_end|>`/maxTokens）；
- `LlmNative.nativeGenerate`、`LlmService.MSG_GENERATE`/`handleGenerate`、`LlmClient.generateText(prompt, maxTokens)`；
- App 侧 `LocalLlm.generateText(prompt, maxTokens)` 复用同一 `:llm` 进程与模型加载逻辑；无模型时抛中文异常由 ActionPlanner 走 `Fallback`。
- 原有 `loadModel/describeImage/releaseModel/isStatus` 方法签名、IPC 消息编号（1~4）与行为完全不变；`libvaultllm.so` 重新编译后仍只导出 6 个 JNI 符号、仅 `arm64-v8a`。

### 13.7 本地 AI 性能自检与预算分档（v1.9.0）

- 文件：`core/ai/AiSelfCheck.kt`（`AiTier` / `AiDegradation` / `AiBudget` / `AiSelfCheckProfile` / `AiSelfCheckEvaluator` / `AiBudgetState` / `aiUnavailableReason`）；`LocalLlm.measurePerformance()`、`deviceKey()`、`modelKey()`、`unavailableProfile()`；仓库 `vault/ai-profile.enc.json`（VMK + AAD `vaultguard:ai-profile:v1`）。
- 自检流程：模型已安装且没有当前设备/模型版本的有效档案时自动检测一次（`VaultViewModel.refresh → maybeAutoCheckAi → runAiSelfCheck`），设置页可点「重新检测」。测量项：模型加载耗时、首 token 延迟（1-token 最小生成，含预填充）、生成速度（固定提示词生成 64 token 上限，按估算 token 数 / 耗时计算；`estimateTokens` 为 CJK 1 token/字、其他 4 字符/token 的近似值，因 `llmcore` 不返回精确 token 数）、模型驻留后的系统可用内存（`ActivityManager.MemoryInfo`）。
- 分档门槛：高 = ≥6.0 token/s 且首 token ≤1000 ms 且内存余量 ≥700 MB；中 = ≥3.0 token/s 且 ≤2500 ms 且 ≥350 MB；低 = ≥1.0 token/s 且 ≤6000 ms 且 ≥150 MB；其余或加载/推理失败/超时为不可用。每档预算：高（maxTokens 220 / 超时 25s / 重试 1 / few-shot 5 / NONE）、中（192 / 35s / 1 / 3 / TRIM_PROMPT）、低（128 / 50s / 0 / 1 / SINGLE_ATTEMPT）、不可用（0 / 0 / 0 / 0 / RULE_FALLBACK）。
- 失效与预算：档案记录 `deviceKey`（厂商/型号/设备/硬件/API/内存总量）与 `modelKey`（模型文件名 + 主模型/mmproj 体积 + 头部 256 KiB/64 KiB 的 SHA-256 短哈希）；任一不匹配即视为失效，自动重新检测。解锁时读取有效档案写入 `aiRuntime`；自检完成写入并加密持久化；更换/删除模型与导入备份时清除；锁定时重置为不可用。`ActionPlanner` 每次规划读取 `aiRuntime.budget`。
- 不可用降级：`ChatScreen` 关闭输入框与「+」选图/拍照入口并显示原因横幅，`ChatViewModel` 拦截文本与图片消息返回规则兜底提示；`describeNoteImage` / `analyzeGalleryImages` / `recognizeNoteForItem` 同样拒绝执行；下方「个人信息 / 加密相册 / 加密视频 / 回收站」手动入口保留。设置页「本地 AI 性能自检」展示状态、模型版本、生成速度、首 token 延迟、内存余量、上次检测时间、当前预算与降级策略及「重新检测」按钮。

### 13.8 图片新增条目的分步识别（v1.9.2）

- 文件：`core/ai/ItemExtraction.kt`（`ItemExtraction`、`ItemExtractionPrompts`、`ItemExtractionParser`）、`core/ai/ItemExtractor.kt`、`core/ai/ItemIntent.kt`；`AppContainer.itemExtractor` 注入 `LocalLlm.describeImage` 与 `aiRuntime.budget`；`ChatViewModel.handleImageMessage`、`VaultViewModel.recognizeNoteForItem` 共用。
- 流程：① 规则意图 `ItemChatIntent.isAddToPersonalInfo`（空白默认加，含标签/相册/回收站/删除/移到等媒体操作词时返回 false，只做澄清）；② `ItemExtractor.classify` 用极短提示词只判类型（账号密码 / 银行卡 / 证件 / 其他备注；失败或超时降级为通用提示词）；③ 按类型选专用提示词（`ItemExtractionPrompts.instructionFor`）：账号密码含「帐户名称/站点/登录密码」别名规则与 GitHub 凭证卡片示例，银行卡/证件各有字段清单，其他备注只输出标题+备注；`parse` 以第一阶段类型为 `forcedType`，防止第二阶段类型漂移；④ 类型为账号密码且 `accountLooksUncertain`（账号为空或等于密码）时，用 `REPAIR_INSTRUCTION` 只补读「标题+账号」一次，补读失败/仍为密码则 `clearUncertainAccount` 清空账号，宁缺毋错；⑤ `ItemExtractionParser` 规范化：放宽字段别名（帐户名称/账号名称/站点/邮箱等）、过滤「无/未添加任何备注」等占位值、标题若为「密码/账号/用户名」等字段标签则丢弃、按 `titleFromUrl`（内置常见站名映射 + 主域名标签）补出网站名（github.com → GitHub）、标题缺失时优先按域名补而非用户名，用户名等于密码时标题不取用户名。
- 隐私与保存：识别结果仍只经 `create_account` 工具（需确认、不进规划白名单）保存，确认卡摘要、模型视图与审计不含密码/完整卡号/证件号；`create_account` 新增 `itemType=note` 映射 `ItemType.CUSTOM`（其他备注），`summarizeCreateAccount` 在未确认到账号时提示可保存后补充。补读/分类/提取各步沿用 `AiBudget.timeoutMs` 作为单次超时；图片识别流程在 `ChatViewModel.handleImageMessage` 与 `VaultViewModel.recognizeNoteForItem` 中执行，锁定时仍清空临时文件。编辑页回填 `applyExtraction` 对「其他备注」只写备注、不改已有条目的类型，避免隐藏原字段。
- 单测：`ItemExtractionParserTest`（含 GitHub 凭证卡片复现、字段别名、占位值、补读合并、其他备注、`parseType`）、`ItemExtractorTest`（分步调用、按类型提示词、补读失败清空账号、分类失败降级、超时可读错误）、`ItemChatIntentTest`。

---

## 14. UC 视频导入、回收站与播放页（v1.7.0）

### 14.1 UC 导入支持范围

| 输入形态 | 支持情况 | 说明 |
| --- | --- | --- |
| 单个可识别视频流文件（MP4 / TS / MKV / FLV / AVI / MPEG-PS 等，含明文的 `.dat`/`.uc`） | 支持 | 按内容嗅探（前 512 字节）；直接流式读取 `SafDocuments.openInputStream` |
| SAF 文件夹内 `m3u8 + ts` 分片集 | 支持 | 必须使用 `OpenDocumentTree` 授权文件夹；解析相对路径：分片与密钥可在 m3u8 同目录，也可在 m3u8 同级的子目录（如 `xxx.m3u8` + `xxx.m3u8_contents/0`、`0.key`，UC 新版导出结构）；子目录按需列举并缓存 |
| 标准 HLS `AES-128`（`#EXT-X-KEY:METHOD=AES-128`） | 支持 | 密钥来自与 m3u8 同目录（或同级子目录）的 `URI` 指向文件，或用户在导入页手动选择；接受 16 字节原始密钥或 32 位十六进制文本；缺省 IV 按分片序号（RFC 8216）推导 |
| 非标准加密（`SAMPLE-AES` 等）、`#EXT-X-MAP`（fMP4）、`#EXT-X-BYTERANGE`、主播放列表（`#EXT-X-STREAM-INF`） | 不支持，明确降级 | 抛出 `UcUnsupportedException`，UI 弹窗提示「请先在 UC 浏览器中导出为 MP4 再导入」 |
| 网络分片 / 网络密钥地址 | 不支持 | 离线产品不联网，提示导出 MP4 |
| UC 私有加密格式 | 不支持（不逆向） | 内容嗅探失败 → 统一引导「从 UC 导出为 MP4」，不静默失败 |

实现文件：`core/uc/HlsPlaylist.kt`（`HlsPlaylistParser`、`Aes128Key`）、`UcFormatDetector.kt`、`UcImporter.kt`（纯 Kotlin 可 JVM 单测）、`UcAndroid.kt`（SAF 列表/读取、`UcFolderResolver`、`UcLocalScan`）、`UcErrors.kt`；仓储存根 `VaultRepository.importUcVideo(context, request, userKeyBytes, onProgress)`；界面 `ui/uc/UcImportScreen.kt`、`VaultViewModel.importUcVideos/cancelUcImport`（v1.9.3 起批量）。

导入流程：`UcImporter` 用 `HlsConcatInputStream` 顺序合并分片（AES-128 分片用 `CipherInputStream` 流式解密，同一时刻只保留一个分片流）或包装单文件输入流，直接输入 `VideoCrypto.encryptToFile(..., CHUNK_SIZE=1 MiB)` 写入 `<id>.enc.tmp`，完成后 `renameTo(<id>.enc)`；全程不写明文临时文件。`importUcVideo` 在写索引前若异常/取消（`coroutineContext.ensureActive()` 抛出 `CancellationException`）会删除 `.tmp`、目标密文与缩略图，不写入媒体索引（无半成品条目）。入库元数据：`source=MediaSource.UC`、`tags=["UC"]`、`mime=video/mp2t`（分片合并）或按文件名推断、`durationMs` 来自 `#EXTINF` 累加或 `MediaMetadataRetriever`。v1.9.3 起缩略图统一在密文写入后从 SYV1 密文提取第一帧生成（`sealVideoThumbFromEncrypted`；单文件失败时回退原 URI）；旧版缺少缩略图的视频由 `readMediaThumb` 在列表加载时回填。密文即标准 SYV1，播放复用 `VideoDataSource` + ExoPlayer（随机 seek、暂停恢复、锁库后重新解锁再打开继续播放，无明文临时文件）。

`UcFolderResolver`（v1.8.1）解析顺序：① 按 SAF 文档 ID 精确匹配（m3u8 同目录文件）；② 将相对路径按 `/` 分段，从所选文件夹（即 m3u8 所在目录）沿名称逐级进入子目录查找（`SafDocuments.listChildren(context, treeUri, parentDocId)` 列出任意子目录，结果按目录 ID 缓存，避免 500+ 分片重复查询）；③ 最后在所选文件夹根目录按文件名兜底。密钥 URI 复用同一解析器，因此 `xxx.m3u8_contents/0.key` 也能自动定位。

`UcLocalScan` 仅尝试列出 `/storage/emulated/0/UCDownloads` 等候选目录文件名作提示；Android 11+ 通常无权读取，扫描为空不影响 SAF 流程，也不会申请 `MANAGE_EXTERNAL_STORAGE`。

### 14.2 如何新增其他浏览器来源

1. 在 `MediaSource` 增加常量与中文 label（如 `BAIDU -> "百度"`），`MediaEntry.source` 写入新值，`MediaSource.label` 兜底规则同步；
2. 若导出形态是标准单文件 MP4/TS，直接复用现有「选择单个视频文件」与 `UcImporter.importSingle`，无需新代码；
3. 若导出形态是标准 HLS（m3u8+ts，含或含标准 AES-128），直接复用 `HlsPlaylistParser + UcImporter.importHls + UcFolderResolver`；若目录结构/索引扩展名不同（如 `.m3u`、`.txt`），在 `UcImportScreen` 的 m3u8 过滤与 `VaultRepository.importUcVideo` 的扩展名替换处按来源放宽；
4. 若来源有自己的清单格式（JSON 等），在 `core/uc/` 新增解析器输出 `HlsPlaylist`/分片序列即可复用同一加密管道；若为私有加密，保持「不逆向」原则，仅给降级提示文案；
5. 在 `UcImportScreen`（或新增来源入口）补按钮，文案写明「请先从 XX 导出为 MP4」；
6. 为嗅探规则/解析器/回滚逻辑补 JVM 单测（参考 `UcImportTest`），并更新本节与 `说明.md`。

### 14.3 回收站

- `MediaEntry` 新增 `deletedAt: Long = 0`、`tags`、`source`、`album`（均为带默认值的兼容字段）；`isTrashed` 为 `deletedAt > 0`。
- `VaultRepository.trashMedia(ids)` 只写 `deletedAt`（可恢复）；`restoreTrash(ids)` 清零；`emptyTrash()` 先落盘新索引再删密文与缩略图。相册/视频列表（`allEntries`）、AI 可搜索媒体（`searchableMedia`）、查重、备份打包均过滤已移入回收站的条目。
- UI 删除入口（相册网格、查看页、视频列表、播放页、聊天卡片确认卡）统一调用 `trashMedia`/`trash_media`；回收站页 `ui/media/TrashScreen.kt` 支持逐条恢复与清空。条目图片备注仍为永久删除（绑定条目，不进入回收站）。
- 播放页顶部显示来源（UC / 夸克 / 本机）、标签与相册，提供「加入相册」（弹窗输入相册名，写入 `album`）与「移入回收站」（确认后 trash，可撤销）。

### 14.4 视频倍速、首帧缩略图与 UC 批量导入（v1.9.3）

- **倍速播放**：`ui/media/VideoPlayerScreen.kt` 维护 `playbackSpeed`（`rememberSaveable(entry.id)`，默认 `1f`，切换条目重置），顶栏 `TextButton` 弹出 `DropdownMenu`，可选 `0.5 / 0.75 / 1 / 1.25 / 1.5 / 2 / 3 / 5`；选择后调用 `ExoPlayer.setPlaybackSpeed()`，`LaunchedEffect(playbackSpeed, exoPlayer)` 保持同步。Media3 以 `PlaybackParameters` 支持 5f 速率并保持原音调，播放/暂停、拖动进度、全屏横屏不受影响。
- **首帧缩略图**：
  - 新增 `core/media/EncryptedVideoDataSource.kt`：继承 `android.media.MediaDataSource`，包装 `VideoCrypto.openReader(file, key, id)`，提供 `getSize()` 与按偏移的 `readAt()`（按需解密 SYV1 分块，读取/校验失败返回 -1），`close()` 释放 reader。
  - `MediaAlbumService.extractEncryptedVideoFrame(file, vmk, id, maxEdge)` 通过 `MediaMetadataRetriever.setDataSource(MediaDataSource)` 读取首帧，依次尝试 `getFrameAtTime(0L, OPTION_CLOSEST_SYNC)` → `getFrameAtTime(-1L)` → `getFrameAtTime(0L, OPTION_CLOSEST)`，再缩放至最长边 ≤ maxEdge；普通 URI 的 `extractVideoFrame` 复用同一取帧与缩放逻辑。
  - `VaultRepository.sealVideoThumbFromEncrypted` 把首帧压缩为 JPEG（质量 72）并用 `MediaCrypto.sealThumb` 加密；`importUcVideo` 对 m3u8 合并流与单文件统一从已写入的 SYV1 密文生成缩略图（单文件失败时回退到原 URI 提取），m3u8 不再使用占位图标。
  - `readMediaThumb` 读不到 `<id>.thumb.enc` 时，在 `thumbMutex` 保护下从加密视频回填第一帧并加密写盘（`thumbBackfillFailed` 记录无法解码的视频 ID，避免反复尝试；`lock()` 与导入备份时清空，且锁定状态下不记入失败表）。这样升级前已导入的 UC m3u8 视频在打开列表/回收站时自动补上缩略图，全程不产生明文临时文件。
- **批量导入与结果模型**：`core/uc/UcBatch.kt` 定义 `UcImportFailure(index, name, message)`、`UcImportBatchResult(total, successIds, succeededIndexes, failures, cancelled)` 与纯文案工具 `UcBatchText`（进度前缀、错误汇总、完成/取消提示）。`VaultViewModel.importUcVideos(context, requests, keyBytes, onFinished)` 逐项调用 `VaultRepository.importUcVideo`；单项失败仅记录并继续，`CancellationException` 置 `cancelled=true`，`finally` 中清理密钥副本、清空 `ucProgress`、清图片缓存并 `refresh()`；未取消时一次性同步 `videoEntries` 再调用 `onFinished(result)`。取消只回滚当前正在导入的视频（由仓库的取消清理逻辑保证），之前完成的保留。
- **导入页交互（`ui/uc/UcImportScreen.kt`）**：
  - 页面状态：`folderScan`（最近一次扫描的文件夹及 m3u8 列表）、`selectedDocs`（默认全选，可勾选/全选/取消全选）、`queue: List<UcQueueItem>`（`key` 去重；Playlist 的 key 为 `playlist:<treeUri>|<playlistUri>`，SingleFile 的 key 为 `file:<uri>`）。点「加入待导入清单」后清空当前文件夹列表，可继续选其他文件夹继续累积。
  - 「选择视频文件（可多选）」使用 `ActivityResultContracts.OpenMultipleDocuments()`；在 IO 线程读取每个文件前 512 字节用 `UcFormatDetector.sniff` 判定，`SINGLE_VIDEO` 加入队列，m3u8 提示改用文件夹方式，不支持/不可读分别计数提示。
  - 进度卡 `ImportProgressPanel` 位于页面最外层 Column 顶部（固定不滚动）；当 `progress != null`（即 `state.ucProgress != null`）时，下方滚动区域被 `matchParentSize` 的半透明 `Box` + `pointerInput` 消费全部指针事件覆盖，所有按钮/复选框/清单操作也额外设 `enabled = !importing`；`BackHandler(enabled = importing) {}` 拦截系统返回，`VaultApp` 在 `ucImporting` 时禁用顶栏返回按钮，确保除「取消导入」外不能执行其他操作。
  - 结果处理：`onFinished` 用 `succeededIndexes` 从 `queue` 中移除已成功项（失败/取消未完成项保留供重试）；`!cancelled && failures.isEmpty() && successIds.isNotEmpty()` 时由 `VaultApp.onOpenAfterImport` 决定跳转——单条进入播放页、多条返回视频列表；有失败时留在导入页并弹窗展示 `UcBatchText.errorSummary`（成功项已入库、失败项保留在清单）；全部失败同样弹窗并可调整后重试。
- **测试**：新增 `app/src/test/java/com/vaultguard/app/core/uc/UcBatchTest.kt`（进度文案、全部失败/部分失败汇总、取消/完成提示与 `allSucceeded` 语义）；既有 `UcImportTest` 覆盖单文件/m3u8/AES-128/取消回滚；全部 139 项 JVM 单测通过。

### 14.5 图片新增条目识别修复（v1.9.4）

- **触发的问题**：聊天/拍照“加到个人信息”对同一张密码详情页截图，分类阶段（`CLASSIFY_INSTRUCTION`）偶尔输出“其他备注”，于是按 `NOTE_INSTRUCTION` 只提取出 `标题/备注 = DemoPass123`，生成的条目退化为自定义备注；而编辑页「AI 识别」多数时候分类为“账号密码”，能得到用户名、密码、网址。两条路径共用 `ItemExtractor`，差异只来自分类结果不稳定。
- **分类提示词**：`ItemExtractionPrompts.CLASSIFY_INSTRUCTION` 增加规则——出现用户名/账号/密码/网站/邮箱/手机号/登录字段、顶部网站域名、或账号详情/密码卡片界面 → 账号密码；仅纯文字便签（WiFi/地址/门禁）→ 其他备注。
- **备注误分类兜底（`ItemExtractor.extract`）**：当分类结果为 `CUSTOM` 且 `ItemExtraction.noteMayBeAccountCard()` 为真（备注 ≤24 字、标题等于备注、或备注含账号/密码/网站线索）时，用 `safeExtractWith(PASSWORD)` 再识别一次；若 `ItemExtraction.looksLikeAccount()` 为真（`ItemExtractionParser.looksLikeSite(url)` 且账号或密码非空，或邮箱/手机号 + 密码）则改判为 `PASSWORD` 并采用新结果，否则保留备注结果。重读失败/超时静默降级（`safeCall`）。纯 IP（192.168.1.1）不算网站地址，避免 WiFi 便签被误判。
- **标题与解析**：`GENERIC_TITLES` 增补「密码保险箱界面 / 登录界面 / 账号详情 / ××页面 / ××截图」等界面描述词，并在 `sanitizeTitle` 中丢弃长度 ≤16 且以「界面 / 页面 / 截图 / 页」结尾的标题，回退到 `titleFromUrl`（www.example.net → example）；`PASSWORD_INSTRUCTION` 新增账号详情页示例并强调标题写域名主体、账号/密码/网址逐字符照抄（区分 z/c、0/o、1/l）。
- **新增解析辅助**：`ItemExtractionParser.looksLikeSite / looksLikeEmail / looksLikeMobile`（供账号特征判断复用）。
- **测试**：`ItemExtractorTest` 新增「误判为其他备注的账号截图经账号重读救回」「WiFi 备注带密码线索仍保持自定义」；`ItemExtractionParserTest` 新增「界面描述标题改用域名」「looksLikeAccount 需要真实网站或邮箱/手机号信号」。全部 143 项 JVM 单测通过（原 139 + 4）。

### 14.6 视频全屏跳首页修复与测试数据仿真化（v1.9.5）

- **根因**：`VideoPlayerScreen` 切换全屏时执行 `activity.requestedOrientation = SCREEN_ORIENTATION_SENSOR_LANDSCAPE`，`MainActivity` 未声明 `configChanges`，系统在旋转时重建 Activity；`VaultApp` 的 `route` 与 `playerFullscreen` 都是 `remember`（不跨 Activity 重建保存），重建后初始路由为 `Route.Home`，所以一进全屏就回到首页，ExoPlayer 也被释放重建。
- **修复**：`app/src/main/AndroidManifest.xml` 的 `MainActivity` 增加 `android:configChanges="orientation|screenSize|smallestScreenSize|screenLayout|keyboardHidden|keyboard|navigation|uiMode|density|fontScale"`。旋转与进入/退出全屏仅回调 `onConfigurationChanged`，不重建 Activity；`route`、`playerFullscreen`、ExoPlayer 与 `VideoPlayerScreen` 的全屏 `DisposableEffect` 保持存活，播放连续、退出全屏回到播放页。
- **测试数据仿真化**：仓库内（测试、提示词示例、README/PRODUCT/ARCHITECTURE 与说明文档）已清除真实手机号、密码、邮箱、用户名和站点域名，统一替换为 `13800138000` / `DemoPass123` / `demo_user` / `demo@example.com` / `www.example.net`（标题示例 `Example`）；提示词示例使用虚构域名 `example.net`。全部 143 项 JVM 单测通过。

### 14.7 聊天规划提速与等待提示（v1.9.6）

- **根因**：`ActionPrompts` 旧版为长说明 + 6 个长示例（约 900+ token），且要求完整 JSON（约 50 token）。0.8B 模型在手机上 6.1 token/s，生成约 8 秒、预填充再占数秒，`ChatViewModel` 只有静态「正在理解你的话…」，且明确账号查询也要先走模型（模型判 unknown 后再由 `RulePlanner` 兜底，等于白等一次）。
- **规则快路径**：`ActionPlanner.plan` 在预算可用性检查与空输入检查之后、调用模型之前执行 `RulePlanner.fallback(input)?.let { return ActionDecision.Execute(it) }`；`BLOCK_WORDS`/`MEDIA_WORDS` 仍保证写操作与媒体请求不被规则接管，不可用档位仍先返回 `Fallback`。
- **紧凑输出格式**：`ActionPrompts.TOOL_GUIDE` 精简为工具/参数说明与规则，`FEW_SHOT_EXAMPLES` 精简为 4 条（查条目密码、找照片、加标签、不支持意图），`buildUserPrompt/buildRetryPrompt` 结构不变；`ActionPlanParser.parse` 先按原 JSON 解析，失败或没有 JSON 时调用 `parseCompact` 逐行尝试一行式指令：
  - 格式 `tool|key=value|...`，未知工具用 `unknown`；`mediaIds/tags/add/remove` 用逗号（兼容中文逗号、顿号）分隔；`limit` 必须是 1..50 整数；`mediaType/timeRange` 校验枚举；参数名必须在工具白名单内，值受 `FORBIDDEN_VALUE`、长度与 `validatePerTool` 约束；
  - 紧凑解析成功时固定 `confidence = 0.9`；JSON 解析时缺少 `confidence` 也默认 `0.9`（`DEFAULT_CONFIDENCE`），`needConfirm` 仍由 `ActionPlanner.decide` 对写工具强制为 true。
- **预算调整**：`AiBudget` 默认/各档 `maxTokens` 96/80/64，`fewShotCount` 4/2/1；`AiSelfCheckTest` 与 `ActionPlannerBudgetTest` 同步断言。
- **交互**：`ChatScreen.ThinkingBubble` 用 `mutableIntStateOf` + 每秒 `delay` 显示已用秒数，3 秒后显示说明文案；其余按钮/输入禁用逻辑不变。
- **测试**：新增 `ActionPlannerTest.clearAccountQuerySkipsModelForInstantAnswer / acceptsCompactOneLinePlanWithoutJson / compactUnknownAsksForClarification`，`ActionPlanParserTest` 新增紧凑格式、噪音行跳过、非法紧凑指令、缺省 confidence 4 项；更新 `ChatEngineTest`、`ActionPlannerBudgetTest`、`AiSelfCheckTest` 的输入与预算断言。全部 150 项 JVM 单测通过。

### 14.8 照片重新 AI 分析与视频 AI 索引（v1.9.7）

- **相册重新分析**：`VaultViewModel.analyzeGalleryImages(forceReanalyze: Boolean = false)`；`MediaGalleryScreen` 在 `entries.all { it.aiCaption.isNotBlank() }` 时把按钮文案改为「重新 AI 分析全部」，点击弹 `ConfirmDialog` 后传 `true`；`forceReanalyze=true` 时目标为全部相册图片，逐张 `readMediaBytes → localLlm.describeImage → saveMediaAiResult` 覆盖写入，字节读完 `wipe()`。
- **模块划分（新增）**：
  - `core/ai/video/VideoIndexModels.kt`：`VideoIndexStatus`（QUEUED/RUNNING/PAUSED/COMPLETED/FAILED）、`VideoSegment`、`VideoSegmentIndex`（计算属性 `totalFrames/processedFrames/isComplete/isResumableAfterUnlock/isStale`）、`VideoIndexTimeline`（60s 间隔抽帧时间点）、`VideoSegmentParser`、`VideoSegmentPrompts`（PROMPT_VERSION=1，单帧 JSON 指令）、`VideoSegmentAggregator`（片段标签频次聚合建议）。
  - `core/ai/video/VideoIndexCipher.kt`：`seal(vmk, index)` / `open(vmk, videoId, text)`；明文索引 JSON → `AesGcmCipher.encrypt(vmk, plain, CryptoConstants.videoIndexAad(videoId))` → `SealedBlob` JSON；`CryptoConstants.AAD_VIDEO_INDEX = "vaultguard:video-index:v1"`、`videoIndexAad(videoId)` 绑定视频 ID。
  - `core/ai/video/VideoIndexEngine.kt`：`VideoSegmentAnalyzer`（`fun interface`，生产实现走 `localLlm.describeImage`，测试 fake）、`VideoIndexStore`（`load/save/delete/list` 抽象，索引器不碰路径/密钥）、`VideoIndexer`（run/processFrame/callModel；时间点生成 → 跳过已完成/已跳过 → 每帧取帧+识别+解析 → 立即 save → 最终 status 与建议标签；`MAX_ATTEMPTS=2`、`DEFAULT_MAX_TOKENS=96`、`DEFAULT_TIMEOUT_MS=60s`、`DEFAULT_MAX_EDGE=768`；帧字节 `fill(0)`）。
  - `core/ai/video/VideoIndexManager.kt`：后台队列与状态；`indexes: StateFlow<Map<String, VideoSegmentIndex>>`；`enqueueAfterImport`（开关 + 档位 HIGH/MEDIUM 才入队）、`start/resume/reindex/pause/deleteIndex/applySuggestions/onLocked/onUnlocked/refreshFromStore/clearMemory`；`workerJob` 串行消费 `ArrayDeque<QueueItem>`，`ensureWorker` 以 `synchronized` 防重入，取消收尾在 `finally` + `withContext(NonCancellable)` 中保存 `PAUSED` 或删除索引。
  - `core/ai/tools/VideoSegmentSearch.kt`：`MediaSegmentHit(tMs,desc,tags,score)` 与 `VideoSegmentSearch.match(tokens, segments, maxHits)`（desc 命中 +2、tag 命中/包含 +1，按分数降序、同分按时间升序）。
  - `core/storage/RepositoryVideoIndexStore.kt`：`VideoIndexStore` → `VaultRepository` 的加密封装适配。
- **取帧链路**：`VaultService.getVideoFrame(videoId, tMs, maxEdge=768)`（默认返回 null）→ `RepositoryVaultService` → `VaultRepository.readVideoFrame`（校验非回收站/是视频/时长范围 → `MediaAlbumService.extractEncryptedVideoFrameAt(mediaStore.fileFor(id), vmk, id, tMs, maxEdge)`）→ `EncryptedVideoDataSource`（复用 `VideoCrypto.openReader` 分块解密）+ `MediaMetadataRetriever.setDataSource(MediaDataSource)`；取帧 `OPTION_CLOSEST_SYNC → OPTION_CLOSEST → OPTION_PREVIOUS_SYNC → (t=0) 首帧回退`，`scaleFrame` 长边 ≤ maxEdge，`encodeJpeg(bitmap, 82)` 得内存 JPEG，Bitmap 在 finally `recycle()`，无任何明文临时文件；`VaultRepository` 持有 `videoIndexCache` 内存缓存，`lock()`/`importFromUri()` 清空。
- **索引文件与生命周期**：`VaultRepository` 文件路径 `File(store.rootDir, "index/video_segments/<safeId>.enc.json")`，写入同目录 `.tmp` + `fd.sync()` + rename；`read/save/delete/listVideoIndexes` 都需已解锁会话；`deleteMedia`/`emptyTrash`/`importFromUri` 清理对应索引（`trashMedia` 保留，恢复后仍能检索或重建）；`listVideoIndexes` 用文件名还原 videoId 并用 AAD 解密校验内容 `videoId` 一致。
- **检索**：`RepositoryVaultService.searchMedia` 对候选项读取索引（`readVideoSegmentIndex`，内存缓存）；文本命中 `mediaSearchText` 或视频片段命中 `VideoSegmentSearch.match` 任一成立即入结果，按“有片段命中优先 → 命中分降序 → addedAt 降序”排序后 `take(limit)`；`MediaSummary` 扩展字段带默认值（`matchedSegments/videoIndexStatus/videoIndexProcessed/videoIndexTotal`）；`VaultService.videoIndexHint()` 由 `RepositoryVaultService` 统计 QUEUED/RUNNING/PAUSED 返回「索引中，可先播放或稍后搜索」、无索引时返回手动建索引提示；`ToolRegistry.executeSearchMedia` 将 `matchedSegments[{tMs,timeSec,desc,tags}]` 与 `indexStatus/indexProcessed/indexTotal` 写入 `modelView`，文本追加 `（提示）`。
- **UI**：`VaultApp` 的 `Route.VideoPlayer(id, startMs=0L)`；`VideoPlayerScreen(startPositionMs=0L)` 在创建 ExoPlayer 时/`LaunchedEffect` 中 `seekTo`；`ChatScreen` 的 `MediaCard/MediaCell` 展示 `命中时间点` 与 `索引中，可先播放或稍后搜索（N/M 帧）`，`onOpenMedia(item, tMs)` 上抛；`VideoGalleryScreen/VideoCard` 接收 `videoIndexes` 与五个索引回调，卡片渲染 `VideoIndexStatusRow` + `LinearProgressIndicator` + 操作文案；`SettingsStore.videoAutoIndex`（SharedPreferences `video_auto_index`，默认 true）与 `SettingsScreen`「视频 AI 索引」`Switch`；`VaultViewModel` 收集 `videoIndexManager.indexes` 到 `VaultUiState.videoIndexes`，`refresh()` 首次观察到解锁时调用 `onUnlocked()`，`lock()` 先 `onLocked()` 再 `repository.lock()`，`pickAndEncryptVideos`/`importUcVideos` 导入后 `enqueueAfterImport`。
- **测试**：新增 `VideoIndexModelsTest`(10)、`VideoIndexerTest`(7)、`VideoIndexManagerTest`(8)、`VideoSearchToolTest`(3) 共 28 项；`FakeVaultService` 增加 `getVideoFrame/videoIndexHint` 注入点并改为 `open`。全部 178 项 JVM 单测通过（原 150 项无回归）；`assembleRelease` 成功，APK 为 versionCode 23 / versionName 1.9.7，权限清单未新增网络权限。

### 14.9 单张照片 AI 分析、相册设置与播放器 AI 分析弹窗（v1.9.8）

- **相册设置与滑动方向**：`SettingsStore.photoVerticalSwipe`（SharedPreferences `photo_vertical_swipe`，默认 true）→ `VaultUiState.photoVerticalSwipe` → `VaultApp` 传入 `MediaGalleryScreen(photoVerticalSwipe, onPhotoVerticalSwipeChange)` 与 `MediaViewerScreen(vertical)`；`VaultViewModel.setPhotoVerticalSwipe` 写入偏好并 toast；`MediaViewerScreen` 在 `vertical=true` 时用 `VerticalPager`、否则 `HorizontalPager`，原查看器底部方向按钮已移除；`MediaGalleryScreen` 标题行右侧齿轮 `IconButton` 打开 `AlertDialog`「相册设置」，内含「上下滑动切换照片」`Switch` 与说明。`NoteViewerScreen` 不变。
- **单张照片分析**：`VaultViewModel.analyzeGalleryEntry(entry)` 抽取单张识别流程（`readMediaBytes → localLlm.describeImage(GALLERY_INSTRUCTION) → AiResultParser.parse → saveMediaAiResult`，`finally { bytes.wipe() }`），`analyzeGalleryImages(forceReanalyze)` 复用该函数；新增 `analyzeGalleryImage(entry)` 设置 busy/progressText 并在成功后 `refresh()`；`MediaViewerScreen` 新增 `onAnalyze` 与 `aiAvailable`，底部三按钮为「AI 分析 / 下载 / 删除」，未分析时显示引导文案。
- **播放器自定义设置**：新增 `ui/media/VideoAiAnalysis.kt`：`PLAYBACK_SPEEDS`/`formatPlaybackSpeed` 从 `VideoPlayerScreen` 移至此处（internal）；`VideoPlayerSettingsDialog`（`Dialog + Surface`：倍速 `FilterChip` 行、`查看 AI 分析` 入口及摘要）；`VideoAiAnalysisDialog`（`Dialog + Surface(heightIn(max=600.dp))`：`EmptyVideoAnalysis` 或 `ColumnScope.VideoAnalysisContent`；`VideoSegmentRow` 时间点/描述/标签/播放中高亮；片段按 `tMs` 排序，`active = currentMs in [tMs, tMs + frameIntervalMs)`；`aiAvailable=false` 时禁用开始按钮并提示先做自检/导入模型）。
- **播放器接线**：`VideoPlayerScreen` 新增参数 `videoIndex/aiAvailable/onStartIndex/onPauseIndex/onReindex/onApplySuggestions`；`AndroidView` 的 `factory`/`update` 中 `bindSettingsButton(view)` 通过 `view.findViewById<View?>(androidx.media3.ui.R.id.exo_settings)?.setOnClickListener { settingsDialogOpen = true }` 替换 `PlayerControlView` 默认设置弹窗监听（`PlayerControlView` 仅在构造时绑定该监听，不会被可见性刷新覆盖）；`LaunchedEffect(aiAnalysisDialogOpen)` 每 500ms 更新 `currentPositionMs`；`onSeek` 调 `exoPlayer.seekTo(tMs)`、`playWhenReady = true`、关闭弹窗并 `onMessage("已跳转到 mm:ss 的画面")`；`VaultApp` 的 `Route.VideoPlayer` 分支传入 `state.videoIndexes[entry.id]`、`aiAvailable` 与四个索引操作（`startVideoIndex/pauseVideoIndex/reindexVideo/applyVideoTagSuggestions`）。
- **测试与构建**：未新增 JVM 用例（本轮改动集中在 Compose UI 与设置存储）；原有 178 项单测全部通过；`assembleRelease` 成功，APK 为 versionCode 24 / versionName 1.9.8，权限清单未新增网络权限。

### 14.10 视频标签自动应用与播放器「查看标签」（v1.9.9）

- **自动写入正式标签**：`VideoIndexManager.process` 在 `indexer.run` 返回 `COMPLETED` 且 `videoTagSuggestions` 非空时自动调用 `applyVideoTags`（`AppContainer` 注入 `repository.updateMediaTags(listOf(videoId), tags, emptyList())`），失败静默不影响索引；`applySuggestions` 保留为手动重写接口。视频卡片 `VideoIndexStatusRow` 去掉「应用建议标签」按钮，改为接收 `tags` 并展示「标签：…」；`VideoAiAnalysisDialog` 新增 `videoTags` 参数展示当前视频标签，移除 `onApplySuggestions`。
- **播放器设置与标签编辑**：`VideoPlayerSettingsDialog` 移除 `playbackSpeed/onSpeedChange` 与倍速 `FilterChip` 行（顶栏下拉为唯一入口），新增 `tags` 与 `onOpenTags`，以 `SettingsEntry` 渲染「查看 AI 分析 / 查看标签」两项；新增 `VideoTagsDialog`（`InputChip` 删除已有标签、`OutlinedTextField` 新增、保存时并入未提交输入，上限 20 个 / 每个 20 字），`VideoPlayerScreen` 新增 `onUpdateTags` 与 `tagsDialogOpen`，`VaultApp` 绑定 `VaultViewModel.updateVideoTags`；`VaultViewModel.applyVideoTagSuggestions` 移除，由 `updateVideoTags(entry, tags)`（按差异计算 add/remove 调 `repository.updateMediaTags`）替代。
- **测试**：`VideoIndexManagerTest` 新增 `completedIndexAutoAppliesAggregatedTagsWithoutManualConfirm`，验证索引完成即自动写入聚合标签且仅写一次。

### 14.13 笔记域与聊天记笔记（v1.11.0）

- **模型与加密**：新增 `core/model/Note.kt`（`Note/NoteMeta/NoteIndex/NoteFulltextIndex`），`core/note/NoteCipher.kt`（`NoteCipher.sealNote/openNote` 用 `CryptoConstants.noteDocAad(noteId)`，`sealIndex/openIndex`、`sealFulltext/openFulltext` 用固定 AAD；`openNote` 校验密文内 `id` 与文件名一致；全部 open 失败返回 null）；`CryptoConstants` 新增 `AAD_NOTE_DOC="vaultguard:note-doc:v1"`、`AAD_NOTE_INDEX="vaultguard:note-index:v1"`、`AAD_NOTE_FULLTEXT="vaultguard:note-fulltext:v1"` 与 `noteDocAad(noteId)`。
- **全文检索**：`core/note/NoteFulltext.kt` 纯 Kotlin 实现：CJK 单字权重 1 + 相邻双字权重 2、英文/数字小写单词（长度≥2 权重 2，否则 1）；只索引前 `MAX_INDEX_CHARS=4000` 字（标题/标签/正文拼接）；`postings: token → noteIds`、`tokensByNote: noteId → tokens` 支持增量 upsert/remove；`search` 为 OR 加权打分（降序、同分 noteId 升序），查询含权重 2 词元时只按权重 2 词元匹配（单字查询才退回单字），避免「周」命中「周末」类误召回；`snippet` 围绕命中截取约 90 字；`normalizeTitle/deriveTitle/sanitizeTags/normalizeContent` 统一约束（标题 80/正文 10000/标签 20×20/查询 60）。
- **仓储**：`VaultRepository` 新增「加密笔记」整段（字段 `noteIndexCache/noteCache/noteFulltextCache`、`notesDir=vault/notes`、`notesIndexFile`、`noteFulltextFile=vault/index/notes-fulltext.enc.json`、`writeAtomicText` 原子写辅助、`readNoteFile/readNoteIndexFile/writeNoteIndexFile/rebuildNoteIndex/loadNoteIndex/loadNoteFulltext/readNoteInternal`）；公开 `createNote/updateNote/trashNotes/restoreNotes/noteMetas/noteTrashMetas/noteByIds/readNoteById/searchNotes`，私有 `purgeTrashedNotes`；`emptyTrash()` 先按原逻辑删媒体再永久删回收站笔记并返回总数；`buildBackupPayload` 收集有效笔记密文，无视频且媒体 ≤8 MiB 且无笔记时保留旧单 JSON，否则 ZIP 增加 `notes/`；`importFromUri` 先清空 `vault/notes` 与索引，再从 `readBackup` 解出的 `media/`、`notes/` 子目录恢复（`restoreNoteFile` 校验文件名 `[A-Za-z0-9._-]{1,96}.enc.json`）；`DomainMemory` 在 `init` 块注册 `"notes"` 清空三类缓存。
- **工具与 Service**：`VaultService` 新增默认实现方法 `searchNotes/noteCards/createNote/updateNote/trashNotes` 与数据类 `NoteQuery/NoteSummary/NoteCard/NewNoteRequest/NotePatch/NoteUpdate`；`RepositoryVaultService` 对应实现（`trashNotes` 先过滤出活跃 ID 再统计 `missingIds`）；`ToolRegistry` 新增 `TOOL_SEARCH_NOTES/TOOL_CREATE_NOTE/TOOL_UPDATE_NOTE/TOOL_DELETE_NOTE` 常量、`normalizeGenericArgs`（未内置专用规范化器的工具按 `requiredArgs/argMaxLengths/argChoices/argIntRanges/argListMaxSize/argListItemMax` 统一校验，默认值 60/1..50/50/64）与 4 个 `NOTE` 域 `ToolSpec`、`resolveNoteTargets/summarizeCreateNote/summarizeUpdateNote`、`executeSearchNotes/executeCreateNote/executeUpdateNote/executeDeleteNote`；`ResultCardData` 新增 `Notes(notes, query)`；`ActionPlanParser.parseCompactCandidate` 的 JSON 行跳过规则改为只看首字符 `{`/`}`（一行式笔记正文可含花括号），`content` 在两个写工具中登记 `allowPathLikeArgs`。
- **提示词与规划**：`ActionPrompts.buildToolGuide` 补笔记使用规则、`FEW_SHOT_EXAMPLES` 增至 5 条（新增“帮我记一条笔记”示例，按预算取前 N 条）；`ActionPlanner` 未知工具追问与 `clarifyQuestion` 增加笔记类文案；`ActionModels.Intent` 增加 `SEARCH_NOTES/CREATE_NOTE/UPDATE_NOTE/DELETE_NOTE`。
- **UI**：新增 `ui/notes/NotesScreens.kt`（`NotesListScreen`、`NoteEditorScreen`、`formatNoteTime`、`parseNoteTags`）；`ChatScreen` 新增 `onOpenNotes/onOpenNote` 参数、底部与 FALLBACK 入口“笔记”芯片、`ResultCardData.Notes → NotesCard`（点击跳转 `Route.NoteEditor(id)`）；`VaultApp` 新增 `Route.Notes/Route.NoteEditor(id?)`、父级/标题、FAB、`NotesListScreen`/`NoteEditorScreen` 渲染与 `TrashScreen` 笔记回收站参数；`VaultViewModel` 新增 `notes/noteTrash` 状态与 `loadNoteForEdit/searchNotesForUi/saveNote/deleteNote/restoreNote`；`TrashScreen` 合并展示媒体与笔记（`NoteTrashRow`），计数、清空确认与内存提示同步包含笔记。
- **测试与构建**：新增 `NoteFulltextTest`(10)、`NoteCipherTest`(6)、`NoteToolsTest`(12)；`ToolRegistryTest` 首个用例改为断言 10 个工具全集与 7 个 plannerVisible 工具及 4 个笔记工具 spec 属性；`FakeVaultService` 增加内存笔记域；`ActionPlannerTest/ActionPlanParserTest` 假工具名改为 `create_memo` 避免与真实工具有重名；`testDebugUnitTest` **217/217** 通过；`assembleRelease` 成功，APK 为 versionCode 28 / versionName 1.11.0，权限清单无新增权限。

### 14.12 工具链 spec 驱动与统一缓存清理（v1.10.0）

- **ToolSpec 扩展**：`core/ai/tools/ToolModels.kt` 的 `ToolSpec` 新增 `guide/argMaxLengths/argChoices/argIntRanges/argListItemMax/argListMaxSize/allowPathLikeArgs/requiredArgs/validateArgs/auditExcludedArgs/resolveTargets/confirmSummary` 与 `ToolTarget(id,label)`；`ToolRegistry.createDefault()` 为 6 个现有工具补齐这些声明（`search_accounts/search_media/update_tags` 的 `guide` 保持原提示词文案不变，其余新工具未提供 `guide` 时由 `ActionPrompts.defaultGuideLine` 自动生成）。
- **解析与规划泛化**：`ActionPlanParser.parse(raw, registry)` 的工具集、参数 schema、类型/长度/枚举/范围/列表约束全部来自 `ToolRegistry.plannerVisible()`；`Intent` 改为 `@JvmInline value class Intent(val name: String)`（`ofTool/parse`，`UNKNOWN` 为无工具），`parseJson` 中 `intent` 与 `tool` 必须一致。`ActionPlanner` 新增构造参数 `registry`，提示词与解析共享同一注册表；`decide` 改为 `registry.spec(tool)?.takeIf { it.plannerVisible }` 才可执行，`needConfirm = !spec.readOnly && spec.needConfirm`，彻底移除 `tool != "update_tags"` 的只读猜测；`clarifyQuestion` 按 `intent.name` 匹配并带默认文案。
- **ActionArgs 通用参数**：`ActionModels.kt` 新增 `ArgValue`（`Text/Number/Items`）与 `ActionArgs.extra`，提供 `value/text/number/items/withValue/fieldNames/summary(excluded)`；`summary()` 默认排除 `SENSITIVE_SUMMARY_ARGS`（username/password/url/bankName/branchName/cardNumber/cardHolder/realName/idNumber/note/content/text/body），工具可通过 `auditExcludedArgs` 追加；`extra` 中未在具名字段登记的键按名称排序输出摘要。`ToolRegistry.validate` 用 `args.fieldNames() - spec.argSchema.keys` 判越界，新增工具走 `normalizeGenericArgs`（requiredArgs 必填）+ `spec.validateArgs` 业务校验，现有 6 个工具的专用规范化器改为 `args.copy(...)` 保留 `extra`。
- **确认卡与审计**：`ToolExecutor.prepareWrite` 使用 `spec.resolveTargets`（媒体类工具统一走 `ToolRegistry.resolveMediaTargets`，`create_account` 返回空目标）与 `spec.confirmSummary`（原 `summarize` 的 switch 与 `summarizeCreateAccount` 逻辑移入 `ToolRegistry`）；`ToolExecutor` 不再引用任何 `ToolRegistry.TOOL_*` 常量。
- **DomainMemory**：新增 `core/storage/DomainMemory.kt`（`register/clearAll/domains`，单域异常被收集返回、不阻断其他域）；`VaultRepository` 新增 `val domainMemory = DomainMemory()`，`init` 块登记 `vault`（`cachedFile/indexCache/thumbBackfillFailed`）与 `video-index`（`videoIndexCache`），`lock()` 与 `importFromUri()` 统一调用 `domainMemory.clearAll()`（导入流程在清理后再写回新 `cachedFile`）。后续笔记全文索引、RAG 索引内存缓存必须在该 `init` 块登记清理动作。
- **测试与构建**：新增 `core/storage/DomainMemoryTest.kt`（3 项）；`ToolExecutorTest` 新增 `genericWriteToolUsesSpecTargetsSummaryAndAuditExclusions`、`genericWriteToolRejectsUnregisteredArgsAndMissingRequired`；`ActionPlanParserTest` 新增 `parsesNewDomainToolFromRegistryWithoutParserChanges`、`longTextArgUsesSpecLimitAndStaysOutOfAuditSummary`、`nonPlannerVisibleRegisteredToolCannotBePlannedByModel`；`ActionPlannerTest` 新增 `newPlannerVisibleWriteToolIsSpecDrivenNeedsConfirmAndAppearsInPrompt`、`registeredButNonPlannerVisibleToolIsNotExecutedAndHiddenFromPrompt`；`testDebugUnitTest` 189/189 通过；`assembleRelease` 成功，APK 为 versionCode 27 / versionName 1.10.0，权限清单无新增网络权限。

### 14.11 视频 AI 分析结果完整展示（v1.9.10）

- **UI 行数限制移除**：`ui/media/VideoAiAnalysis.kt` 的 `VideoSegmentRow` 中 `segment.desc` 去掉 `maxLines = 2` 与 `TextOverflow.Ellipsis`，标签行去掉 `maxLines = 1`；`VideoAnalysisContent` 顶部视频标签行去掉 `maxLines = 2`。`ui/media/VideoScreens.kt` 的 `VideoCard` 标签行（原 `maxLines = 2`）与 `ui/chat/ChatScreen.kt` 的 `matchedSegments` 描述/标签（原 `maxLines = 2 / 1`）同步去掉截断，均改为自然换行完整显示。`LazyColumn` 项高度自适应，无需改动索引结构、解析器（desc 30 字 / tags≤4 的限制保留）或加密存储。
- **测试与构建**：未新增 JVM 用例（纯 Compose 展示参数调整）；全部 JVM 单测通过；`assembleRelease` 成功，APK 为 versionCode 26 / versionName 1.9.10，权限清单未新增权限。

### 14.14 加密文件域（v1.12.0）

- **AAD 与信封**：`CryptoConstants` 新增 `AAD_FILE_INDEX = "vaultguard:file-index:v1"`、`AAD_FILE_FULLTEXT = "vaultguard:file-fulltext:v1"`；`core/model/FileDoc.kt` 定义 `FileEntry / FileMeta / FileIndex / FileFulltextIndex`（`FILE_FULLTEXT_VERSION=1`）；`core/file/FileCipher.kt` 用 `AesGcmCipher` + `SealedBlob` + `VaultFile.JsonCodec` 封装 `sealIndex/openIndex` 与 `sealFulltext/openFulltext`，open 统一 `runCatching{...}.getOrNull()` 失败即拒。
- **文件内容加密**：`core/file/FileCrypto.kt` 不复制、不修改 SYV1 实现，仅调用 `VideoCrypto.encryptToFile/openReader/decryptToStream`，`aadId(fileId) = "file:<fileId>"`，`CHUNK_SIZE = VideoCrypto.DEFAULT_CHUNK_SIZE`（1 MiB，SYV1 允许 16 KiB~8 MiB）；密文与视频密文即使 ID 相同也因 AAD 不同而无法互解；大文件全程流式，不落明文临时文件。
- **检索与命名**：`core/file/FileSearch.kt` 纯 Kotlin（无 Android 依赖）——`weightedTokens` 复用 `NoteFulltext`；索引文本 = 文件名 + 文件夹（`/` 换空格）+ `typeLabel(name, mime)`（PDF/文档/表格/演示文稿/文本/图片/视频/音频/压缩包/安装包/代码/文件，扩展名优先、MIME `image/`/`video/`/`audio/` 兜底）；`build/upsert/remove/search` 与笔记域同构，`removeTokens` 用 `tokensByFile` 精准清除旧词元（缺记录时全量扫描 postings 兜底）；`Hit(fileId, score, matchedTokens)` 按 score 降序、fileId 升序；`isValidName / sanitizeName / cleanSegment / normalizeFolder / folderLabel / parentFolder / childName / inFolder` 统一命名与虚拟文件夹规则；`childName(folder, current)` 在 `folder == current` 或不在 `current` 内时返回空串（列表页据此过滤）。
- **仓储**：`VaultRepository` 新增「加密文件」整段（`fileIndexCache/fileFulltextCache`、`filesDir=vault/files`、`filesIndexFile/files-index.enc.json`、`fileFulltextFile=vault/index/files-fulltext.enc.json`、`fileCipherFile(id)`（ID 清洗 + `.enc`）、`readFileIndexFile/writeFileIndexFile/loadFileIndex/withFileMeta/loadFileFulltext/persistFileMeta/queryDisplayName/querySize`）；`importFilesFromUris`、`fileMetas/fileTrashMetas/fileMetaByIds/searchFiles/renameFile/moveFile/trashFiles/restoreFiles/purgeTrashedFiles/collectBackupFileData/restoreFileFile`；`emptyTrash()` 追加永久删除回收站文件密文；`buildBackupPayload` 增加 `fileFiles/fileManifest`（旧单 JSON 条件追加 `fileFiles.isEmpty()`），ZIP 写入 `files/files-index.enc.json` 与 `files/<id>.enc`；`importFromUri` 清理 `vault/files` 并从临时 `files/` 目录 `restoreFileFile`；`DomainMemory` 在 `init` 块注册 `"files"`；常量 `FILES_INDEX_FILE_NAME / FILE_CIPHER_NAME / MAX_FILE_BYTES(2 GiB) / FILE_SPACE_MARGIN(32 MiB)`。
- **备份格式**：`ExportImportService.BackupPayload` 增加 `fileFiles: List<File> = emptyList()`、`fileManifest: String? = null`；`writeBackup` ZIP 分支在 `notes/` 之后写 `files/files-index.enc.json`（`fileManifest` 非空时）再 `writeFiles(zip, FILES_DIR_PREFIX, payload.fileFiles, buffer)`；`readBackup` 增加 `name.startsWith("files/") -> extractEntry(zip, tempDir, FILES_SUBDIR, name)`；`FILES_DIR_PREFIX="files/"`、`FILES_MANIFEST_NAME="files-index.enc.json"`、`FILES_SUBDIR="files"`。
- **工具与 Service**：`VaultService` 新增默认实现 `searchFiles(FileQuery)/fileCards(ids)/renameFile/moveFile/trashFiles` 与 `FileQuery/FileSummary/FileCard/FileUpdate`；`RepositoryVaultService` 覆盖（`trashFiles` 先取活跃 ID 再调仓储，返回 `FileUpdate(changed, missingIds)`）；`RepositoryVaultService` 另有 `VaultService.fileCards` 的 `FileCard` 映射；`ToolRegistry` 新增常量 `TOOL_SEARCH_FILES/TOOL_RENAME_FILE/TOOL_MOVE_FILE/TOOL_DELETE_FILE`、专用规范化器 `normalizeFileId/normalizeSearchFilesArgs/normalizeRenameFileArgs/normalizeMoveFileArgs/normalizeDeleteFileArgs`（`normalizeMoveFileArgs` 把归一后的根目录写回「根目录」以保证确认时再次校验通过）、4 个 `FILE` 域 `ToolSpec`（`search_files` 只读；`rename_file/move_file/delete_file` 写、`needConfirm`、`reversible`）、`resolveFileTargets`、`executeSearchFiles/executeRenameFile/executeMoveFile/executeDeleteFile`；`ResultCardData` 新增 `Files(files, query)`；`ActionModels.Intent` 新增 `SEARCH_FILES/RENAME_FILE/MOVE_FILE/DELETE_FILE`。
- **提示词与规划**：`ActionPrompts` 工具规则新增文件域一行；`FEW_SHOT_EXAMPLES` 增至 6 条（示例 4 为 `search_files|query=预算`，HIGH 4 / MEDIUM 2 / LOW 1 的预算断言不变）；`ActionPlanner` 未知工具追问补充“找文件”，`clarifyQuestion` 新增四个文件意图分支；`RulePlanner` 不接管文件请求。
- **UI**：新增 `ui/files/FilesScreens.kt`（`FilesListScreen`、`FolderRow`、`FileRow`、`EmptyFilesHint`、`fileIcon`、`fileMetaLine`、操作框/改名/移动/移入回收站对话框）；`VaultViewModel` 新增 `files/fileTrash/fileFolder` 与 `setFileFolder/importFiles/renameFileEntry/moveFileEntry/deleteFileEntry/restoreFile/searchFilesForUi`；`VaultApp` 新增 `Route.Files`、`filePickerLauncher = rememberLauncherForActivityResult(OpenMultipleDocuments())`（`launch(arrayOf("*/*"))`，调用前 `externalNotifier.onLaunch()`）、FAB 导入、`FilesListScreen` 渲染、`TrashScreen` 文件参数；`ChatScreen` 新增 `onOpenFiles/onOpenFile`、两处入口「文件」chip、`ResultCardData.Files → FilesCard`；`TrashScreen` 新增 `fileEntries/onRestoreFile` 与 `FileTrashRow`（计数、清空确认、内存提示包含文件）。
- **测试与构建**：新增 `FileCipherTest`(6)、`FileCryptoTest`(3)、`FileSearchTest`(10)、`FileToolsTest`(16)；`ToolRegistryTest` 首个用例改为 14 个工具全集 / 11 个 `plannerVisible` / 文件域 spec 属性；`ActionPlanParserTest` 的占位工具改名 `rename_doc` 避免与真实 `rename_file` 冲突；`FakeVaultService` 新增内存文件域（`files/fileQueries/renameFileCalls/moveFileCalls/trashFileCalls`）；`testDebugUnitTest` **252/252** 通过；`assembleRelease` 成功，APK 为 versionCode 29 / versionName 1.12.0（13,718,707 字节，SHA-256 `e6cfb8d9b4f3905ba5ff16fc7c99257e6751e44d27e0f55fa2ac1b356cb54ee3`），权限清单无新增。

### 14.15 本地 RAG（v1.13.0）

- **语料模型**：`core/rag/KnowledgeDoc.kt`——`KnowledgeKind { NOTE, FILE, ACCOUNT, MEDIA }`、`KnowledgeDoc(id, kind, refId, title, text, tags, updatedAt, folder, chunkIndex)`；`KnowledgeCorpus` 常量 `CHUNK_CHARS=240 / CHUNK_OVERLAP=40 / MAX_CHUNKS_PER_NOTE=8 / MAX_NOTE_CHARS=2000 / MAX_ACCOUNT_NOTE=400 / MAX_MEDIA_TEXT=1200 / MAX_SEGMENTS=20`；`build / noteDocs / chunkText / fileDoc / accountDoc / accountTitle / accountText / mediaDoc / mediaText`。语料不入库、不写盘、无 AAD（临时数据，仅存在于一次 `ask_vault` 执行期间）。
- **敏感字段规则**：账号语料只取 `accountText` 列出的非敏感字段（用户名 / 网址 / 备注 / 银行 / 支行 / 持卡人 / 归属 / 姓名 / OTP 发行方与账户 / 非 SECRET 自定义字段 / 卡号后四位）；`password`、完整 `cardNumber`、`idNumber`、`otpSecret`、`FieldKind.SECRET` 一律不进入 `KnowledgeDoc.text` 与回答提示词；`ItemType.SECURE_NOTE` 直接跳过；回收站（`isTrashed`）与 `isNoteImage` 在所有类型中均跳过。
- **混合检索**：`core/rag/LocalRag.kt`——`RagIndex(docs, docTokens, docLengths, avgLength, titleTokens, tagTokens, allPostings, charBigrams)`；`tokenizeWithFreq`（中文单字 + 相邻双字、英文/数字连续串；`MAX_INDEX_CHARS=2000` 截断）、`charBigrams`（去空白/标点后的相邻字符对）；`search(index, query, limit)` 常量 `K1=1.2 / B=0.75 / TITLE_BOOST=2.0 / TAG_BOOST=0.6 / W_BM25=0.65 / W_NGRAM=0.25 / W_COVERAGE=0.10 / NGRAM_MIN=0.30 / MAX_QUERY=80 / DEFAULT_LIMIT=5 / MAX_LIMIT=10 / MAX_CHUNKS_PER_REF=2 / SNIPPET_CHARS=100`（片段用 `NoteFulltext.snippet`）；查询含权重 2 词元时只用它们匹配；同一查询词元重复出现最多计 2 次。排序 score 降序 → updatedAt 降序 → doc.id 升序；同 refId 最多 2 条。
- **提示词与回答**：`core/rag/RagPrompts.kt`——`fun interface RagAnswerer { suspend fun answer(prompt: String): String? }`；`MAX_QUESTION=120 / MAX_ANSWER=200 / MAX_SOURCES=5 / MAX_SOURCE_CHARS=110 / MAX_PROMPT_CHARS=1400`；`buildAnswerPrompt(question, hits)`、`materialLine(number, hit)`（`资料N（类型·标题）：片段`）、`fallbackAnswer(hits)`、`cleanAnswer(raw)`（去围栏 / 前缀 / 控制符 / 压空白 / 截断）、`sanitizeQuestion(raw)`。
- **服务与仓储**：`VaultService` 新增 `knowledgeDocs(): List<KnowledgeDoc> = emptyList()` 与 `RagSource(kind, refId, title, snippet, folder, updatedAt)`；`RepositoryVaultService.knowledgeDocs()` 取 `noteByIds(noteMetas().map{id})`、`fileMetas()`、`items()`、`searchableMedia().filterNot{isTrashed}`、视频 `readVideoSegmentIndex(id)`（`runCatching` 忽略失败）后调用 `KnowledgeCorpus.build`；**不新增仓储方法、不新增文件、不新增 DomainMemory 登记**（语料为单次调用内的临时对象，锁定/丢弃后自动回收）。
- **工具链**：`ToolRegistry` 新增 `TOOL_ASK_VAULT = "ask_vault"`、`normalizeAskVaultArgs`（空白 → “question 不能为空”；>120 → “question 不能超过 120 字”；limit 1..10 默认 5）、`ask_vault` `ToolSpec`（domain=RAG、readOnly=true、needConfirm=false、plannerVisible、argSchema `question`/`limit`、requiredArgs `question`、guide 行）、`executeAskVault(args, service, answerer)`：空语料 → `{"tool":"ask_vault","found":0,"reason":"empty_corpus"}` 与中文提示；无命中 → `found:0` 与中文提示（不调用 answerer）；命中 → `buildAnswerPrompt` → `answerer.answer(prompt)`（捕获异常，仅重抛非 Timeout 的 CancellationException）→ `cleanAnswer` 非空则用，否则 `fallbackAnswer`；`RagSource` 按 `(kind, refId)` 去重；`modelView` 只含 `tool/found/answered/sources[{kind,title}]`；`ToolRegistry.createDefault(ragAnswerer: RagAnswerer? = null)`；`ResultCardData.Rag(answer, sources)`。
- **AppContainer**：`aiRuntime` 前移到 `toolRegistry` 之前；新增 `ragAnswerer: RagAnswerer = RagAnswerer { prompt -> … }`（budget 不可用返回 null；否则 `maxTokens = (budget.maxTokens + 32).coerceIn(64, 160)` 调 `localLlm.generateText(prompt, maxTokens)`，异常返回 null）；`toolRegistry = ToolRegistry.createDefault(ragAnswerer)`。
- **提示词与规划**：`ActionPrompts.buildToolGuide` 新增问资料规则；`FEW_SHOT_EXAMPLES` 7 条（1 账号、2 照片、3 记笔记、4 `ask_vault|question=报销流程`、5 找文件、6 加标签、7 unknown）；`ActionModels.Intent.ASK_VAULT`；`ActionPlanner` 未知工具与 `clarifyQuestion` 新增 ask_vault 文案；`RulePlanner` 不接管问资料请求（无账号/媒体关键词，含写词亦不接管）。
- **UI**：`ChatScreen.MessageItem` 的 `when (card)` 新增 `ResultCardData.Rag → RagCard(answer, sources, onOpenNote, onOpenItem, onOpenFile)`；`RagCard` + `RagSourceRow`（按 `KnowledgeKind` 决定可点击与跳转：NOTE → `onOpenNote(refId)`、FILE → `onOpenFile(FileSummary(id=refId, name=title, folder=folder))`、ACCOUNT → `onOpenItem(refId)`、MEDIA 不可点）；欢迎语更新；未新增路由与 ViewModel 状态（`ResultCardData.Rag` 随 `ChatTurn.cards` 进入聊天消息，不写入聊天历史正文）。
- **测试与构建**：`LocalRagTest`(13)、`KnowledgeCorpusTest`(8)、`RagPromptsTest`(5)、`RagToolsTest`(8)；`FakeVaultService.knowledgeDocs/knowledgeDocsCalls`；`ToolRegistryTest` 15 工具 / 12 `plannerVisible`；`testDebugUnitTest` **286/286** 通过；`assembleRelease` 成功，APK versionCode 30 / 1.13.0（13,735,095 字节，SHA-256 `ab26fb9c3f2b6c3f9f892a7ab7dfa1b14d1c0177f1f488b342dc07f12b44c1b0`），权限无新增。

### 14.16 两阶段域路由与低风险免确认（v1.14.0）

- **规则选域**：`core/ai/action/DomainRouter.kt`——`object DomainRouter`；`LEXICON: Map<ToolDomain, List<String>>`：ACCOUNT（账号/帐号/密码/用户名/登录名/登陆名/账户/帐户/网站/网址/平台/登录/登陆/银行卡/条目/password/account）、MEDIA（照片/图片/视频/相册/媒体/标签/打标签/标记/缩略图/拍/photo/video/album/tag）、NOTE（笔记/记一下/帮我记/记一条/记下来/记个/写笔记/新建笔记/记录一下/备忘/note）、FILE（文件/文件夹/文档/目录/改名/重命名/移动到/移到/挪到/file/folder/rename）、RAG（资料/记过/记的/写过/之前说/之前写/之前提/笔记里/记录里/资料里/问答/rag）；`routeByRules(userText): ToolDomain?` 转小写后对每个域按命中词条的**字数**求和（“笔记里”3 > “笔记”2；英文按 `contains`），仅有唯一最高分且 >0 时返回该域，无信号或并列返回 null（走单阶段），零模型开销、不做模型域分类。
- **提示词**：`ActionPrompts`——`DOMAIN_RULES`（5 条域规则，全量时全部携带，域内只带本域一条）；`buildToolGuide(registry, domain: ToolDomain? = null)`（null 为全量；域内抬头“用户的话属于「${domain.label}」类，只从下面工具里选一个…”，末尾未知工具文案用 `UNKNOWN_DOMAIN_LINE`）；`FEW_SHOT_EXAMPLES` 7 条与编号 1~7 不变，`EXAMPLE_DOMAINS = [ACCOUNT, MEDIA, NOTE, RAG, FILE, MEDIA, null]`，`examplesFor(domain, count)` 取域内示例在前再补 unknown 示例后按 `fewShotCount` 截取（MEDIA→[2,6,7]、RAG→[4,7]、ACCOUNT→[1,7]、NOTE→[3,7]、FILE→[5,7]）；`buildDomainUserPrompt(userText, domain, fewShotCount, registry)`；`buildUserPrompt/buildRetryPrompt/RETRY_HINT/sanitizeUserText` 行为不变。
- **规划流程**：`ActionPlanner.plan`——不可用→空输入→`RulePlanner.fallback` 快路径→`domain = if (budget.tier == AiTier.LOW) null else DomainRouter.routeByRules(input)`→`planWithinDomain`（域内提示词，失败用全量 `buildRetryPrompt` 重试一次，`retries<=0` 时只试一次）或 `planSingleStage`（全量提示词；LOW 档不路由）；域内 `unknown`/低置信度直接 `Clarify` 不二次调用；`unavailableFallback` 等兜底逻辑不变。
- **风险分级**：`ToolModels.kt`——`ToolDomain(val label)`、`enum class ToolRisk(val label) { LOW("低风险"), MEDIUM("中风险"), HIGH("高风险") }`、`ToolSpec.risk: ToolRisk = if (readOnly) LOW else HIGH`；`ToolRegistry` 标注：LOW=`update_tags/add_to_album/rename_file`，MEDIUM=`create_note/update_note/move_file`，HIGH=`delete_note/delete_file/trash_media/create_account`，只读工具全部天然 LOW。
- **低风险免确认**：`ToolExecutor(..., autoApproveLowRisk: () -> Boolean = { false })`——`canAutoApprove(spec) = !spec.readOnly && spec.needConfirm && spec.risk == ToolRisk.LOW && autoApproveLowRisk()`；`executeAutoApproved` 走 `resolveTargets/confirmSummary` → `spec.execute`（异常审计 `auto_approve/error:…` 并返回 `ToolOutput(ok=false, text="执行失败：…")`）→ 审计 `action=auto_approve`、`actor=AI`、`result="ok"`、`confirmationId=null`、`objectIds=affectedIds+createdId` → `ToolOutput(ok=true, modelView, uiView=card, text="已免确认直接执行（低风险）：…")`；开关默认关闭，关闭时行为与 v1.13.0 完全一致。
- **设置与状态**：`SettingsStore.aiLowRiskAutoConfirm`（key `ai_low_risk_auto_confirm`，默认 `false`）；`AppContainer.toolExecutor` 注入 `{ settings.aiLowRiskAutoConfirm }`；`VaultUiState.aiLowRiskAutoConfirm` + `VaultViewModel.setAiLowRiskAutoConfirm(enabled)`；`SettingsScreen(onAiLowRiskAutoConfirmChange)` 新增「AI 写操作确认」`SectionCard`：标题「低风险写操作不再确认」，说明打标签/加相册/改名直接执行并标记 `auto_approve`，删除、新建/修改笔记、移动文件、新增个人信息仍需确认。
- **测试与基准**：`DomainRouterTest`(4)、`ActionPlannerRoutingTest`(12)、`RouteBenchmarkTest`(1)、`ToolExecutorTest` +5、`ChatEngineTest` +2、`ToolRegistryTest` +1，`ActionPlannerBudgetTest` HIGH 用例改为域内提示词并新增歧义回退用例；`testDebugUnitTest` **312/312** 通过（0 failures / 0 errors / 0 skipped）。`RouteBenchmarkTest` 为理想模型 + 固定误选假设 `CONFUSION=0.12` 的 JVM 量化（非真机准确率）：14 条用例平均候选工具 3.3 vs 12、平均提示词 646 字符 vs 1732、预期识别率 0.82 vs 0.43，两阶段每句仍只 1 次调用；`println` 输出 `ROUTE_BENCH n=14 singleAvgChars=1732 twoStageAvgChars=646 singleCandidates=12 twoStageAvgCandidates=3.3 singleExpectedAcc=0.43 twoStageExpectedAcc=0.82 calls=14`。
- **未做/待验证**：0.8B 模型在域内短提示词下的真实选对率与首 token 耗时未在真机量化；聊天历史卡片引用恢复（原 v1.14.0 备选）顺延后续。
- **构建**：`assembleRelease` 成功，APK versionCode 31 / 1.14.0（13,751,475 字节，SHA-256 `17501bf18bc8a3ccb25c4a8ff04c291b5a1741706ce694d7edecfae9e3eb85b9`），权限仍为 `READ_MEDIA_IMAGES/READ_MEDIA_VIDEO/READ_EXTERNAL_STORAGE(≤32)/WRITE_EXTERNAL_STORAGE(≤28)/DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`，无网络权限；签名证书 SHA-256 `fe400d117636797e8d53b342a7970241a78989d2a0304f4f3b6300e2d69cc21e` 不变。

### 14.17 视频描述完整性与文件导入空间误判修复（v1.14.1）

- **视频单帧描述**：`VideoSegmentPrompts.INSTRUCTION` 改为“客观、完整地描述画面……写通顺完整的句子，说清场景、主体和数量；列举物品写全不省略，不超过 60 字”，`PROMPT_VERSION` 1 → 2；`VideoSegmentParser.MAX_DESC` 30 → 80，`cleanDesc` 对超长文本调用 `cutDesc`：在 `MAX_DESC` 内取最后一个句末标点（`。！？!?`）与分句标点（`，,；;、`）的较后者截断，句末直接保留、分句截断去尾并加 `…`，最后统一 `trimEnd` 清理 `、，,；;：:·—-` 悬空分隔符；`VideoIndexer.DEFAULT_MAX_TOKENS` 96 → 160、`DEFAULT_TIMEOUT_MS` 60_000 → 90_000。
- **过期索引重建**：`VideoIndexManager.onUnlocked` 在原有续跑之后，若 `autoIndexEnabled()` 且档位为 HIGH/MEDIUM，对 `status == COMPLETED && !pausedByUser && isStale(modelVersion(), PROMPT_VERSION)` 的索引按 `updatedAt` 顺序 `enqueueInternal(..., restart = true)`；关闭自动或档位不足时保留旧索引，`VideoAiAnalysis.kt` 的 `VideoAnalysisContent` 在 `index.promptVersion < VideoSegmentPrompts.PROMPT_VERSION && segments.isNotEmpty()` 时显示“画面描述规则已更新，点「重新分析」…”提示。
- **文件导入空间检测**：新增 `core/file/FileSpace.kt`——`ensureDir(dir)`、`usableSpace(dir)`（先建目录；`usableSpace <= 0` 时逐级向上找已存在父目录；都测不到返回 0）、`hasEnoughSpace(dir, needBytes, marginBytes)`（`needBytes <= 0` 或空间未知返回 true，跳过预检交给写入兜底）、`isNoSpaceError(t)`（沿 cause 链最多 6 层匹配 `ENOSPC` / `No space left`，忽略大小写）。`VaultRepository.importFilesFromUris` 改用 `FileSpace.hasEnoughSpace(filesDir, declaredSize, FILE_SPACE_MARGIN)` 与 `FileSpace.ensureDir(filesDir)`，catch 中 `FileSpace.isNoSpaceError(t)` 计入 `insufficientSpace` 否则 `failed`。根因：`vault/files` 首次导入前不存在，`File.usableSpace` 返回 0，旧预检把可用空间误判为 0。
- **测试与构建**：`FileSpaceTest`(3)、`VideoIndexModelsTest` +2、`VideoIndexManagerTest` +2；`testDebugUnitTest` **319/319** 通过；`assembleRelease` 成功，APK versionCode 32 / 1.14.1（13,751,475 字节，SHA-256 `127474941a387cea839a476c425404d687794461d255ef94676e0854dc15cf3d`），权限与签名证书不变。
- **未做/待验证**：0.8B 模型在 60 字完整描述提示词下的真实输出与单帧耗时需真机确认。

### 14.18 文件全类型查看与下载、视频下载、文件正文 RAG（v1.15.0）

- **查看类型判定与文本提取**：新增 `core/file/FilePreview.kt`（`object FilePreview`，纯 Kotlin，无 Android 依赖）：`viewKind(name, mime)` 按扩展名（`txt/text/log/json/xml/csv/tsv/ini/cfg/conf/properties/yaml/yml/toml/srt/ass/java/kt/kts/py/js/ts/css/sh/bat/sql/c/cpp/h/hpp/go/rs/php/rb/gradle/pro` → `TEXT`；`md/markdown/mdown/mkd` → `MARKDOWN`；`html/htm/xhtml/shtml` → `HTML`；`docx/docm/dotx` → `DOCX`；`xlsx/xlsm/xltx` → `XLSX`；`pptx/pptm/potx/ppsx` → `PPTX`；其余 `NONE`），无扩展名时按 MIME 兜底（`text/html`、`text/markdown`、`text/*`/`application/json`/`application/xml`、OOXML 三种 MIME）；`extract(kind, bytes, maxChars)` 依次：文本/Markdown 用 `decodeText`（UTF-8，识别 UTF-8/UTF-16 LE/BE BOM，明显非 UTF-8 且替换符占比高时回退 GB18030）；HTML 用 `htmlToText`（去 `script/style/noscript/template` 块与注释，`<br>` 与块级闭合标签转换行、`</td>/</th>` 转 `\t`，去其余标签，解码 `&nbsp;/&amp;/&lt;/&gt;/&quot;/&apos;/&mdash;/&ndash;/&hellip;/&ldquo;/&rdquo;/&lsquo;/&rsquo;/&middot;/&times;/&yen;` 与十进制/十六进制数字实体，压空白与最多两个连续空行）；docx 取 `word/document.xml` 的 `w:p` 下 `w:t` 文本逐段换行；xlsx 解析 `xl/sharedStrings.xml`（`si` 下全部 `t`）、`xl/workbook.xml`（`sheet@name`），按 `sheetN.xml` 序号输出「— 表名 —」+ 每行制表符分隔单元格（`t="s"` 查共享字符串、`inlineStr` 取 `is/t`、`b` 转 TRUE/FALSE、其余取 `v`）；pptx 按 `ppt/slides/slideN.xml` 序号输出「— 第 N 页 —」+ `a:p` 段落内全部 `a:t` 拼接；XML 用 `DocumentBuilderFactory`（关命名空间、disable DOCTYPE 与外部实体，feature 不支持时逐个 `runCatching`），ZIP 用 `ZipInputStream` 只读需要的条目且单条目上限 `MAX_ZIP_ENTRY_BYTES=8MiB`（防 zip 炸弹）；输出超过 `maxChars` 时在最后换行处截断并标 `truncated`，损坏 / 缺条目 / NONE 返回 null。
- **仓储层预览、下载与视频下载**：`VaultRepository` 新增 `filePreviewCache: ConcurrentHashMap<String, FileView>`（登记 `DomainMemory` 的 `files` 域，锁定 / 导入备份时清空）；`previewFile(id)` 取有效文件元数据后调用 `previewFileLocked`：NONE 类型返回提示不缓存，文本类 > `MAX_TEXT_BYTES`(512KiB) / Office > `MAX_OFFICE_BYTES`(8MiB) 提示文件较大请下载，否则 `FileCrypto.decryptToStream` 解密到内存字节数组 → `FilePreview.extract(kind, bytes)` → 可查看结果缓存（`FileView(kind, text, truncated, message=null)`）；不可查看 / 解析失败 / 空文本以 `message` 返回。`exportFileToUri(context, id, uri)` 用 `ContentResolver.openOutputStream` 打开用户所选位置后 `FileCrypto.decryptToStream` 流式写出。`downloadVideoToGallery(context, entry)` 委托 `MediaAlbumService.saveVideoToGallery(context, name, mime) { out -> VideoCrypto.decryptToStream(mediaStore.fileFor(entry.id), vmk, entry.id, out) }`。`fileTextsForRag()` 遍历有效文件，跳过 NONE 类型与 > 8MiB 文件，取 `previewFileLocked` 的明文 `take(FilePreview.MAX_RAG_CHARS)` 返回 `Map<fileId, text>`。
- **视频保存到媒体库**：`MediaAlbumService.saveVideoToGallery(context, displayName, mimeType, write: suspend (OutputStream) -> Unit)`：无写权限返回 `PermissionRequired`；MIME 非 `video/*` 回退 `video/mp4`；`buildVideoGalleryFileName`（非法字符替换、无扩展名时按 MIME 补 mp4/webm/mkv/3gp/mov/ts）。Android 10+：`MediaStore.Video.Media` 插入 `DISPLAY_NAME/MIME_TYPE/RELATIVE_PATH=Movies/私语/IS_PENDING=1` → 打开输出流执行 `write`（边解密边写）→ 置 `IS_PENDING=0`，失败删除该记录；Android 9：写 `Environment.getExternalStoragePublicDirectory(DIRECTORY_MOVIES)/私语` + `uniqueFile` 重名去重 + `MediaScannerConnection.scanFile`，失败删除残文件。
- **文件正文进入 RAG 语料**：`KnowledgeCorpus` 新增常量 `MAX_FILE_CHARS=4000`、`MAX_CHUNKS_PER_FILE=16`，`chunkText(text, maxChunks = MAX_CHUNKS_PER_NOTE)` 可传块数上限；`build(..., fileTexts: Map<String, String> = emptyMap())` 对每个有效文件调用 `fileDocs(file, fileTexts[file.id].orEmpty())`；`fileDocs(meta, content)` 无正文时返回 `[fileDoc(meta)]`（保持原 `file:<id>` 元数据文档与既有测试兼容），有正文时按 240 字 / 重叠 40 字 / 最多 16 块切分，片段 `id = "file:<id>:<index>"`、`refId = meta.id`、`title = 文件名`、`folder = meta.folder`、`updatedAt = meta.updatedAt`。`RepositoryVaultService.knowledgeDocs()` 在组装前 `runCatching { repository.fileTextsForRag() }.getOrDefault(emptyMap())` 并传入 `fileTexts`。`ToolRegistry` 中 `ask_vault` 的 description/guide 与「空语料 / 无命中」提示文案改为「笔记、文件内容、账号备注或照片/视频描述」。
- **UI 与路由**：新增 `ui/files/FilePreviewScreen.kt`（`FilePreviewScreen(preview, name, loading, onDownload)`：顶部文件名 + 类型徽标 + 截断徽标 + 「下载」；加载中进度提示；`preview == null` 提示找不到；不可查看显示 `message` 并提示下载；可查看用 `SelectionContainer` + `verticalScroll` 展示文本，文本/Markdown 用等宽字体，截断时底部提示）。`FilesScreens.kt` 的 `FilesListScreen` 新增 `onView/onDownload`：操作框在可查看时显示「直接查看」、始终显示「下载到手机」；列表提示文案更新。`VaultApp.kt` 新增 `Route.FilePreview(id, fromChat)`（标题「查看文件」，`parent()`：fromChat → Home，否则 Files）、`fileSaveLauncher = rememberLauncherForActivityResult(CreateDocument("application/octet-stream"))` 与 `pendingFileDownload`；`Route.FilePreview` 分支 `LaunchedEffect(current.id) { viewModel.loadFilePreview(current.id) }`；聊天 `onOpenFile` 改为 `Route.FilePreview(file.id, fromChat = true)`；`VideoPlayerScreen` 新增 `onDownload` 并在顶栏加下载图标；下载权限回调按 `target.isVideo` 分流到 `downloadVideo`。`VaultViewModel` 新增 `loadFilePreview(id)`（`filePreviewToken` 丢弃过期结果）、`downloadFile(context, meta, uri)`、`downloadVideo(context, entry)`，锁定时清空 `filePreview/filePreviewLoading/filePreviewName`。
- **测试与构建**：`FilePreviewTest`(9)、`KnowledgeCorpusTest` +2、`RagToolsTest` +1（无命中提示文案同步更新）；`testDebugUnitTest` **331/331** 通过；`assembleRelease` 成功，APK versionCode 33 / 1.15.0（13,817,011 字节，SHA-256 `98ac9cab90f65d3bd585ce4333eaaade6123d43187495670565afdb62104a855`），权限仍为 `READ_MEDIA_IMAGES/READ_MEDIA_VIDEO/READ_EXTERNAL_STORAGE(≤32)/WRITE_EXTERNAL_STORAGE(≤28)/DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`，无网络权限；签名证书 SHA-256 `fe400d117636797e8d53b342a7970241a78989d2a0304f4f3b6300e2d69cc21e` 不变。
- **未做/待验证**：PDF / 旧版二进制 Office（doc/xls/ppt）不提取文字仅可下载；真机验证 Office 大文件解密提取耗时、长文档预览滚动性能、视频下载到系统相册显示、0.8B 模型对文件正文 RAG 的回答质量。

### 14.19 笔记与可读文件的 AI 摘要和自动标签（v1.16.0）

- **摘要生成与解析**：新增 `core/ai/AiDocDigest.kt`（`object AiDocDigest`，纯 Kotlin，无 Android 依赖）——`DocKind { NOTE("笔记"), FILE("文件") }`；`Digest(summary, tags)`；`buildPrompt(kind, title, content)` 拼出「你是本地保险箱「私语」的文档助手。请为下面的{kind}生成中文摘要和自动标签，严格按以下两行输出，不要输出其他内容：
摘要：一两句话概括主要内容，不超过60字
标签：3到5个关键词，用中文逗号分隔」+ 可选 `[标题：…
]` + 截断到 `MAX_INPUT_CHARS=600` 的正文 + `输出：`；`parse(raw)` 逐行宽松解析（去 Markdown 加粗/编号/`#` 标题、识别中英文冒号、`摘要/总结/概括/简介/概述/要点/summary` 与 `标签/关键词/关键字/tags/tag/keywords`、忽略回显的「输出/答案/结果/回答/output/answer」行），无结构化行时首句作摘要并从全文 `#tag` 提取标签；`cleanSummary` 去包裹引号/星号、折行空白，超 `MAX_SUMMARY=120` 时截到 119 字加 `…`；`cleanTags` 去 `#*。.·-:：“”"'` 等前后缀、过滤无字母数字项、忽略大小写去重、每个截到 `MAX_TAG=12`、最多 `MAX_TAGS=5` 个。
- **模型字段与仓储**：`Note` 增 `aiSummary/aiTags/aiSummaryAt/aiModel` 与 `allTags`（`tags + aiTags` 去重），`toMeta()` 把 `aiSummary/aiTags` 带入 `NoteMeta`（`NoteMeta` 同样增字段与 `allTags`）；`FileMeta` 增同名四字段（默认空）；旧 JSON 缺字段按默认值解码。`VaultRepository` 新增 `saveNoteAiDigest(id, summary, tags, model): Note?`（清洗后为空返回 null；找不到或已进回收站返回 null；写 `noteFile`、`withMeta`、`NoteFulltext.upsert` 并落盘索引/全文/缓存）与 `saveFileAiDigest(id, summary, tags, model): FileMeta?`（在 `FileIndex` 中找有效文件，`copy(aiSummary, aiTags, aiSummaryAt = now, aiModel = model.take(40))`，`withFileMeta` + `FileSearch.upsert` + `persistFileMeta`）；两者都不改 `updatedAt`。`updateNote` 比较正文是否变化：变化则清空 `aiSummary/aiTags/aiSummaryAt/aiModel`，只改标题或标签则保留。
- **检索与 RAG 联动**：`NoteFulltext.indexText` 在用户标签后追加 `aiTags` 与 `aiSummary` 再拼正文；`FileSearch.indexText` 在类型标签后仅在非空时追加 `
`+`aiTags`、`
`+`aiSummary`（无 AI 字段时与旧版逐字节一致）；`searchNotes` 的 tag 过滤改用 `meta.allTags`，`NoteSummary` / `FileSummary` 映射带 `aiSummary/aiTags`（`FileSummary.tags` 为 AI 自动标签）。`KnowledgeCorpus`：`noteDocs` 用 `note.allTags`，有摘要时正文前加「摘要：…
」；`fileDocs` 有摘要时正文前加「摘要：…
」、`tags = meta.aiTags`；`fileDoc` 文本仅在非空时追加「；摘要：…；标签：…」；常量 `MAX_AI_SUMMARY=120`。`ToolRegistry` 的 `search_notes` / `search_files` 说明与 guide 更新，`modelView` 输出合并后的 `tags` 与 `summary`（≤120 字）。
- **ViewModel 与 UI**：`VaultViewModel.generateNoteDigest(noteId)`（取已保存笔记，正文为空提示；`LocalLlm.generateText(prompt, digestMaxTokens())` → `AiDocDigest.parse` → `saveNoteAiDigest` → toast「已生成 AI 摘要和 N 个标签」/「已生成 AI 摘要」并 `refresh()`；失败「生成失败：…」）与 `generateFileDigest(id)`（复用 `repository.previewFile(id)` 的内存明文，不落临时文件；不可查看或文本为空时提示「这类文件无法提取文字，暂不支持生成 AI 摘要（可下载后用其他应用打开）」）；`digestMaxTokens()` = `(budget.maxTokens + 64).coerceIn(112, 160)`；均先检查 `busy` 与 `aiUnavailableMessage()`。新增 `ui/common/AiDigest.kt`：`AiDigestCard`（标题「AI 摘要与标签」、副标题「本地模型生成 · 加密保存 · 不上传」、按钮「生成 / 重新生成」、`blockedReason` / `emptyHint`、标签区「自动标签」+ `AiTagChips(aiPrefix=false)`）与 `AiTagChips(tags, modifier, aiPrefix=true)`（`AI·tag` 胶囊）。`NoteEditorScreen` 新增 `aiSummary/aiTags/onGenerateDigest`，仅已有笔记显示卡片，按载入时原值判断 dirty：有未保存修改时禁用并提示「笔记有未保存的修改，请先保存后再生成，避免摘要与正文不一致。」；`FilePreviewScreen` 新增 `busy/aiSummary/aiTags/onGenerateDigest`，可查看时正文上方显示卡片；`NotesListScreen` 的 `NoteRowCard` 有摘要时预览行改为「AI 摘要：…」并追加「AI·」标签；`FilesListScreen` 的 `FileRow` 下方显示 2 行「AI 摘要：…」与「AI·」标签，搜索框 label 改为「搜索文件（文件名、文件夹、类型、AI 摘要与标签）」；`ChatScreen` 的 `NotesCard` / `FilesCard` 显示「AI 摘要：…」与「AI·」标签；`VaultApp` 在 `Route.NoteEditor` 取 `state.notes.firstOrNull { it.id == current.id }` 传摘要标签，在 `Route.FilePreview` 从 `previewMeta` 传入。
- **测试与构建**：`AiDocDigestTest`(6)、`NoteCipherTest` +1、`FileCipherTest` +1、`NoteFulltextTest` +1、`FileSearchTest` +1、`KnowledgeCorpusTest` +1、`FileToolsTest` +1、`NoteToolsTest` +1；`testDebugUnitTest` **344/344** 通过；`assembleRelease` 成功，APK versionCode 34 / 1.16.0（13,849,783 字节，SHA-256 `1d674110ff4dcacfb62d9fb0d17e707adc04cdf4d877a4bd744906d8fdc6297b`），权限仍为 `READ_MEDIA_IMAGES/READ_MEDIA_VIDEO/READ_EXTERNAL_STORAGE(≤32)/WRITE_EXTERNAL_STORAGE(≤28)/DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`，无网络权限；签名证书 SHA-256 `fe400d117636797e8d53b342a7970241a78989d2a0304f4f3b6300e2d69cc21e` 不变。
- **未做/待验证**：PDF / 旧版二进制 Office / 压缩包 / apk 等不可提取文字的文件不支持生成摘要；真机验证 0.8B 模型摘要是否 ≤60 字且通顺、标签是否 3~5 个且相关、单次生成耗时，以及编辑页/预览页/列表「AI·标签」胶囊的实际渲染与长文本换行。

### 14.20 视频索引稳定性修复与主聊天自由对话 / 附件问答（v1.17.0）

- **视频索引原子写与恢复**：`VaultRepository` 新增 `videoIndexIoLock`（同一 JVM 串行读写）；`videoIndexTempFile(target)` / `videoIndexBackupFile(target)` 生成同目录 `<id>.enc.json.tmp` 与 `.bak`；`readIndexFile(vmk, videoId, file)` 校验 `isFile`、`VideoIndexCipher.open` 解密与 `index.videoId == videoId`；`readVideoIndexFile` 按主文件 → `.tmp` → `.bak` 依次尝试，命中备份后回写主文件；`moveReplace(source, target)` 首选 `Files.move(ATOMIC_MOVE + REPLACE_EXISTING)`，回退普通 move 与 `renameTo`（首次新文件可能只有非原子 rename）；`writeVideoIndexFile` 先写 `.tmp` 并 `FileOutputStream.fd.sync()`，原子替换主文件（失败经 `.new` 中转），成功后经 `.bak.tmp` 更新 `.bak`，写失败抛 IO 异常由上层处理；`deleteVideoIndexFile` 删除主文件及 `.tmp/.bak/.new/.recover`；`listVideoIndexes` 合并扫描 `.enc.json/.enc.json.tmp/.enc.json.bak`，经缓存或 `readVideoIndexFile` 读出。
- **锁定/解锁竞态防护**：`VideoIndexManager` 增加 `@Volatile private var epoch = 0L`；`onLocked` 在调用线程同步 `locked = true; epoch++; token = epoch; job?.cancel(); _indexes.value = emptyMap()`，协程内待 `job.join()` 后仅当 `token == epoch && locked` 才 `markPaused(current, byUser = false, publish = false)`；`onUnlocked` 递增 epoch 并在协程中校验 `!locked && token == epoch` 才应用过期重建/自动续跑；`refreshFromStore` 同样校验 epoch；`markPaused(videoId, byUser, publish = true)` 仅在 `publish` 时写 `_indexes`，worker `finally` 的发布依赖 `!locked`。
- **聊天路由与自由对话**：`ChatIntentRouter.isVaultOperation`：命中 `SPECIAL_TRIGGERS`（帮我记/记一下/记一条/写笔记/新建笔记/之前记/之前说/笔记里/资料里/问答等）→ true；以 `QUERY_SUFFIX`（密码/账号/账户/用户名/登录名/卡号/身份证号/证件号/验证码，长度 ≤24）结尾 → true；同时包含 `VAULT_OBJECTS` 与 `ACTIONS`（或含「笔记」与「写」）→ true；否则 false。`ChatEngine` 的 `ActionDecision.Clarify` 在 `plan == null || plan.intent == Intent.UNKNOWN` 时置 `ChatTurn.unknownIntent = true`。`FreeChatPrompts.buildChatPrompt(question, history)`：系统头 + 可选「之前的对话：」中每轮「用户：… / 助手：…」（`history` 最多 3 轮，文本经 `sanitizeQuestion` 截 120 字）+「用户：{问题}\n助手：」；`buildFilePrompt(fileName, content, question)`：文件说明 + 文件名（≤60 字）+ 正文（≤1500 字，超长加「…（已截断）」）+ 问题；`cleanReply` 去 `<|…|>` 与控制字符、水平空白压缩、3+ 换行压成 2、trim 引号、循环去「助手：/回答：/答：/assistant：/ai：」前缀，超 600 字截断加 `…`；`ChatHistoryWindow.recentExchanges` 把用户消息与其后 `isReply=true` 的助手消息配对取最近 3 轮。`FreeChatEngine` 注入 `FreeChatLlm` / `FreeChatVision`，三方法均清理输出并透传 token 上限（`ChatViewModel.freeChatMaxTokens()`：HIGH 320 / MEDIUM 256 / LOW 192）。
- **附件链路**：`VaultService` 新增 `FileText` 数据类与默认方法 `fileText(id)`（`RepositoryVaultService`：`fileMetaByIds` → `previewFile` → 不可查看返回 `readable=false` 与提示，空文本返回「文件里没有可提取的文字」）与 `mediaImageBytes(id)`（`mediaByIds` 仅非视频/非回收站/非备注图，`readMediaBytes` 解密）；`ChatViewModel` 新增 `ChatAttachmentKind { LOCAL_IMAGE, VAULT_IMAGE, VAULT_FILE }`、`ChatAttachment(kind, fileName, preview, file, mediaId, vaultFileId, detail)`（`isImage`、`displayLabel`、`storedLabel`）、`attachVaultImage(mediaId)`、`attachVaultFile(fileId)`、`loadVaultImages/loadVaultImageThumb/loadVaultFiles`；`send`：无附件 → `handleTextMessage`（`ChatIntentRouter` 是 → `engine.handle`，`CLARIFY && unknownIntent` → `freeChatReply`，非保险箱 → `freeChatReply` 带 `recentExchanges()`）；图片 → `handleImageAttachment`（`ItemChatIntent.isAddToPersonalInfo` 真则原 `ItemExtractor` 确认卡，且加密相册图片写入 `cacheDir/chat-attach/att-<uuid>.jpg` 副本供确认后保存；否则 `answerImage` 用原问题）；文件 → `handleFileAttachment`（`fileText` → `answerFile`，不可读/无文本给出提示）；`StoredChatMessage` 增 `attachmentLabel`，映射到 `ChatMessage.attachmentLabel`，历史与气泡展示。UI：`ChatScreen` `+` 菜单四项（从加密相册选择 / 从加密文件选择 / 从系统相册选择照片 / 拍照）、附件预览条来源位置与移除、占位符「发消息、直接提问，或点 + 选图片/文件问答」；`ChatVaultPickerScreens.kt` 网格/列表选择页（`Route.ChatVaultImages / ChatVaultFiles`，parent Home）。
- **测试与构建**：`VideoIndexManagerTest` +2、`ChatIntentRouterTest`(4)、`FreeChatTest`(8)、`ChatEngineTest` 2 项补断言、`ItemChatIntentTest` +1；`testDebugUnitTest` **359/359** 通过；`assembleRelease` 成功，APK versionCode 35 / 1.17.0（13,882,547 字节，SHA-256 `3740fe19fed99a3bf922002acf153dab9909765684162ef6a8d31ca3a8529323`），权限仍为 `READ_MEDIA_IMAGES/READ_MEDIA_VIDEO/READ_EXTERNAL_STORAGE(≤32)/WRITE_EXTERNAL_STORAGE(≤28)/DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`，无网络权限；签名证书 SHA-256 `fe400d117636797e8d53b342a7970241a78989d2a0304f4f3b6300e2d69cc21e` 不变。
- **未做/待验证**：真机验证视频索引锁定/解锁快速切换、后台被杀与低存储场景是否仍不丢失；0.8B 模型自由对话、多模态图片问答、文件（1500 字截断）问答的真实质量与耗时；带前 3 轮历史时 2048 上下文是否够用需观察；PDF / 旧版 Office / 压缩包暂不支持文件正文问答。

### 14.21 返回键逐级返回、版本展示、密码错误策略与存储路径（v1.18.0）

- **返回键逐级返回**：`VaultApp` 引入 `androidx.activity.compose.BackHandler`：`backBlocked = ucImporting || state.progressText != null`；`BackHandler(enabled = backBlocked) {}` 在 UC 批量导入/流式加密进度中吞掉返回；`BackHandler(enabled = route != Route.Unlock && route != Route.Home && !backBlocked)` 时取 `route.parent()` 返回上一级，若当前是 `Route.VideoPlayer` 先复位 `playerFullscreen = false`；`Route.Home` 与 `Route.Unlock` 不注册拦截（系统默认返回退出应用）；弹窗（`AlertDialog`/`ConfirmDialog`）走各自 Dialog 窗口的返回关闭；原 `Route.parent()` 映射覆盖全部子页面（`FilePreview` 按 `fromChat` 回聊天或文件、`NoteViewer→Detail`、`NoteEditor→Notes`、`Detail/Editor→List`、`PickAlbum/OrganizeAlbum/Duplicates→Media`、`AuditLog→Settings` 等）。
- **版本展示**：`UnlockScreen` 在品牌/副标题下方显示 `版本 v${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）`；`ChatScreen` 顶栏副标题为 `本地私有加密资产 · AI 助手 · v${BuildConfig.VERSION_NAME}`；`SettingsScreen` 安全状态卡片新增 `StatusRow("当前版本", "v…（…）")`。`app/build.gradle.kts` 已启用 `buildConfig = true`，版本号随 `versionCode/versionName` 自动同步。
- **连续输错策略**：`VaultRepository.unlockWithPassword` 在 `lockedUntil > now` 时返回 `LockedOut(file.lockedUntil - now, file.failedAttempts)`；验证失败进入 `recordFailedAttempt(file, now)`：`attempts = file.failedAttempts + 1`；若 `UnlockPolicy.shouldWipe(attempts)`（≥5）则 `suspend wipeAllData()` → `session.lock(); session = null; cachedFile = null; domainMemory.clearAll(); mediaStore.purgeAll(); store.rootDir.listFiles()?.forEach { it.deleteRecursively() }; File(store.rootDir, "media").mkdirs(); settings.clear()`，返回 `UnlockResult.Wiped`；否则 `lockout = UnlockPolicy.lockoutMillisAfter(attempts)`（1→0，2→30s，3→60s，4→120s），写入 `failedAttempts/lockedUntil` 后返回 `LockedOut(lockout, attempts)` 或 `WrongPassword(attempts)`。`VaultViewModel.handleUnlockResult`（`suspend`）：`WrongPassword` 更新 `failedAttempts` 并提示「主密码错误，还可再试 N 次；连续输错 5 次将清空全部数据」；`LockedOut` 设置 `lockedOutUntil = now + remainingMillis` 与 `failedAttempts`，提示「连续输错 N 次，已锁定 M 秒（还可再试 K 次）」；`Wiped` 取消自检、`localLlm.deleteModels()`、`aiRuntime.reset()`、清理缩略图缓存与 `cacheDir`、重置 UI 状态并 `refresh()`（`initialized=false` 进入首次设置页），提示「连续输错 5 次，已清空全部数据并重置应用，请重新设置主密码」；`Success` 清空 `failedAttempts/lockedOutUntil`。`UnlockScreen` 新增 `failedAttempts` 参数，`unlockPolicyHint(failedAttempts)` 生成规则与剩余机会提示，锁定期间按钮显示「已锁定，请 N 秒后重试」。`SettingsStore.clear()` 清空 `vaultguard_prefs`；`VaultStore.writeRaw` 与 `EncryptedMediaStore.write` 在写入前 `if (!root.exists()) root.mkdirs()`，确保清空重置后首次写入/导入不会因目录缺失失败。
- **存储路径**：`VaultRepository.storageRootPath` 返回 `store.rootDir.absolutePath`（应用私有目录 `files/vault`）；`VaultViewModel.refresh()` 写入 `VaultUiState.storagePath`；`SettingsScreen` 安全状态卡片在「解锁方式/当前版本」后新增「文件存储路径（绝对路径）」标题、`SelectionContainer { Text(path, FontFamily.Monospace, bodySmall) }`（长按可复制，空时显示「（尚未获取）」）与说明「应用私有目录，仅本应用可访问，磁盘上均为密文」。
- **测试与构建**：新增 `UnlockPolicyTest` 6；`testDebugUnitTest` **365/365** 通过；`assembleRelease` 成功，APK versionCode 36 / 1.18.0（13,882,547 字节，SHA-256 `291c8c12687e84fb6f9d69012aea4f838f5cf415eda678f8a89e038431ff9e57`），权限仍为 `READ_MEDIA_IMAGES/READ_MEDIA_VIDEO/READ_EXTERNAL_STORAGE(≤32)/WRITE_EXTERNAL_STORAGE(≤28)/DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`，无网络权限；签名证书 SHA-256 `fe400d117636797e8d53b342a7970241a78989d2a0304f4f3b6300e2d69cc21e` 不变。
- **未做/待验证**：真机验证系统返回键在各页面逐级返回且回主页后退出、锁定页与主页版本号显示、设置页存储路径可复制、连续输错 2/3/4 次锁定秒数与第 5 次清空重置（会同时删除本地模型文件，需重新导入）以及重置后首次导入图片/文件正常；应用重启后登录页仅在后端保留失败计数，界面提示按实际尝试结果更新。

### 14.22 聊天路由误报收紧、统一词表与思考期提示（v1.19.0）

- **统一词表**：新增 `core/ai/routing/VaultLexicon.kt`（`object`，纯 Kotlin）。资产名词按域拆分：`ACCOUNT_DOMAIN_NOUNS`（参与选域的 10 词）与 `ACCOUNT_CHAT_ONLY_NOUNS`（个人信息/卡号/身份证/证件/手机号/邮箱，仅聊天层识别），合并为 `ACCOUNT_NOUNS`；`MEDIA_NOUNS`（照片/图片/视频/相册/媒体/标签/缩略图）、`NOTE_NOUNS`（笔记/备忘）、`FILE_NOUNS`（文件/文件夹/文档）、`RAG_NOUNS`（资料）、`SHARED_NOUNS`（回收站/保险箱/备份）；域线索 `ACCOUNT_CLUES`、`MEDIA_CLUES`、`NOTE_CREATE_PHRASES`（8 个）、`FILE_CLUES`、`RAG_RECALL_PHRASES`（10 个）；`domainSignals` = 名词 + 线索（口径与 v1.14 一致），`vaultObjects` = 全部资产名词去重。聊天词：`lookupActions`（9 个）、`writeActions`（35 个）、`strongActions`（并集）、`questionWords`（哪些/有多少/是什么/是多少/在哪）、`specialTriggers`（笔记创建短语 + 做个笔记/备忘 + 带语境的回忆短语 + 笔记里/记录里/资料里/问答）、`querySuffixes`（11 个）、`objectCompoundExclusions`（密码学/密码法/密码技术/密码箱/文件系统）、`actionCompoundExclusions`（加密/参加/加班/加油/加工/加热/加速/加以）。规则快路径词：`ruleAccountWords`、`ruleMediaWords`、`ruleBlockWords`。
- **三路由重构**：`ChatIntentRouter.isVaultOperation` 改为「`specialTriggers` 命中 → 直接是；≤24 字且以 `querySuffixes` 结尾 → 直接是；遮蔽 `objectCompoundExclusions` 后须含 `vaultObjects`（含「笔记」+「写」也直接是）；遮蔽 `actionCompoundExclusions` 后命中 `strongActions` → 是；仅命中 `questionWords` 时，需任一「查询后缀 + 疑问词」在遮蔽后的名词文本中紧邻出现，或含「我的/我们的」→ 是」。`DomainRouter.routeByRules` 改为读取 `VaultLexicon.domainSignals`（逻辑不变）。`RulePlanner` 的 `ACCOUNT_WORDS`/`MEDIA_WORDS`/`BLOCK_WORDS` 改为引用 `VaultLexicon.rule*`（逻辑不变）。
- **思考期发送反馈**：`ChatScreen` 新增 `sendWithBusyHint`（`state.thinking` 时 `Toast.makeText(context, "回答中，请稍候…", Toast.LENGTH_SHORT).show()`，否则 `onSend()`），发送键 `onClick` 与输入框 `keyboardActions.onSend` 共用；在输入区上方当 `state.thinking` 时显示 `Text("回答中，请稍候…发送键暂时不可用")`；发送键与「+」保持思考期间禁用/置灰。
- **测试与构建**：`VaultLexiconTest` 6、`ChatIntentRouterTest` +2；`testDebugUnitTest` **373/373** 通过；`assembleRelease` 成功，APK versionCode 37 / 1.19.0（13,898,935 字节，SHA-256 `291c8c12687e84fb6f9d69012aea4f838f5cf415eda678f8a89e038431ff9e57`），权限仍为 `READ_MEDIA_IMAGES/READ_MEDIA_VIDEO/READ_EXTERNAL_STORAGE(≤32)/WRITE_EXTERNAL_STORAGE(≤28)/DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`，无网络权限；签名证书 SHA-256 `fe400d117636797e8d53b342a7970241a78989d2a0304f4f3b6300e2d69cc21e` 不变。
- **未做/待验证**：`withTimeout` 超时后原生推理不中止（B3）属 `llmcore` + `llm_bridge.cpp` + 重编 `libvaultllm.so` 的原生优化，本轮未做，仍会让下一条请求排队；真机验证误报话术与真实话术回归、思考期提示。
