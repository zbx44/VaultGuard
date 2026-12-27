# ARCHITECTURE.md — 私语（Siyu / VaultGuard）

> 项目：`D:\workbuddy工作区\个人密码保险箱\VaultGuard`
> 版本基线：v1.5.0（versionCode 10）
> 本文描述**代码实际如何组织与运行**；产品范围与阶段目标见 [PRODUCT.md](./PRODUCT.md)。
> 最近一次对照源码核对：2026-12-27。

---

## 1. 概览

「私语」是一款**纯本地离线的 Android 个人密码 / 隐私保险箱**：账号密码、银行卡、身份信息、动态口令等条目，以及加密后的图片、视频，全部以密文保存在应用私有目录；解锁唯一凭据是主密码（不落盘、不联网、无指纹）；手机丢失时磁盘上只有密文。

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
| 测试 | JUnit4 + `kotlinx-coroutines-test`（JVM 单元测试 20 个） |
| 包名 / 应用名 | `com.vaultguard.app` / 私语 |

---

## 2. 目录结构

```
VaultGuard/
├── build.gradle.kts / settings.gradle.kts / gradle.properties
├── gradlew / gradlew.bat / gradle/wrapper/          # Gradle 8.9 Wrapper；仓库走国内镜像
├── keystore.properties                              # 正式签名配置（.gitignore，绝不入库）
├── keystore/siyu-release.jks                        # 正式签名密钥库（.gitignore）
├── release-mapping/mapping-1.5.0.txt                # R8 混淆映射（.gitignore，本地留存）
├── .build-tools/                                    # 本机 JDK17 / SDK35 / Gradle 工具链（.gitignore）
├── README.md
└── app/
    ├── build.gradle.kts                             # 依赖、签名、R8、资源收缩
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
        │       │   ├── crypto/
        │       │   │   ├── CryptoConstants.kt       # 迭代次数、AAD 命名空间、退避阶梯
        │       │   │   ├── KeyDerivation.kt         # PBKDF2-HMAC-SHA256 → KEK
        │       │   │   ├── AesGcmCipher.kt          # AES-256-GCM + Base64 + wipe()
        │       │   │   ├── VaultEnvelope.kt         # VaultFile / SealedBlob / SealedItem / KdfParams
        │       │   │   ├── VaultCryptoService.kt    # 信封加密：建库/解锁/改主密码/条目封解
        │       │   │   ├── VaultSession.kt          # 仅内存会话：VMK + 明文条目
        │       │   │   ├── MediaCrypto.kt           # 图片/视频缩略图/媒体索引加解密
        │       │   │   ├── VideoCrypto.kt           # SYV1 分块视频加密格式 + 随机读 Reader
        │       │   │   └── LegacyKeyCleanup.kt      # 清理旧指纹 Keystore 包装密钥
        │       │   ├── media/
        │       │   │   └── VideoDataSource.kt       # 给 ExoPlayer 的按需分块解密数据源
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
| `cacheDir/exports/vaultguard-<时间>.vault` | 分享导出用的临时备份文件 | 是（整包密文） |
| `cacheDir/import-<uuid>/` | ZIP 备份解包临时目录，导入结束 `deleteRecursively` | 解包出的仍是密文 |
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
- 备份：无视频时导出旧版单 JSON（图片密文 base64 放 `mediaArchives`）；含视频时导出 ZIP：`vault.json` + `media/<文件名>`（图片/视频/缩略图原始密文，流式写入）。
- 导入：读前 4 字节判断 `PK\x03\x04` 走 ZIP 否则按 JSON；ZIP 内文件名白名单 `[A-Za-z0-9._-]{1,96}` 防路径穿越，`vault.json` 限 64 MiB；校验格式 + 用输入密码解封 VMK 成功后才**整体覆盖**当前保险箱与媒体目录，再以该密码解锁。

---

## 6. 核心模块职责

### 6.1 入口与装配

| 文件 | 职责 |
|---|---|
| `VaultApplication` | 创建 `AppContainer(this)`，暴露给 ViewModel |
| `AppContainer` | 启动即清理旧指纹 Key；持有 `VaultCryptoService`、`VaultStore`、`EncryptedMediaStore`、`SettingsStore`、`ExportImportService`、`VaultRepository` |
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
- 备份：`buildBackupPayload`（无视频→JSON+图片 base64；有视频→ZIP 文件列表）、`exportToUri`、`createShareFile`、`importFromUri`（校验→验证密码→写主文件→清空并恢复媒体→解锁）。
- 新鲜度/竞态：视频导入每个文件开始前重新 `requireSession()`，中途锁库会立即中止；写盘统一在 `Dispatchers.IO`。

### 6.5 Util

- `PasswordTools`：`MIN_MASTER_PASSWORD_LENGTH=6`、`isAcceptableMasterPassword`（仅长度校验）、`assessMasterPassword`（熵+常见词+重复字符，仅提示不阻止）、`generate(GeneratorOptions)`（SecureRandom 无取模偏差、保证每个选中字符集至少一个、Fisher–Yates 洗牌，长度 8–64）。
- `TotpGenerator`：RFC 6238，Base32 宽松解码，支持 SHA1/SHA256/SHA512、6/8 位、15–120s 周期；`secondsRemaining`。

### 6.6 模型

- `ItemType`：`PASSWORD、SECURE_NOTE(selectable=false)、CARD、IDENTITY、OTP、CUSTOM`；`SELECTABLE` 过滤掉安全笔记（保留枚举值兼容旧备份）。
- `VaultItem`：通用 `title/username/password/url/note`；银行卡 `bankName/branchName/cardNumber/cardHolder`；身份 `identityOwner(默认"本人")/realName/idNumber`；OTP `otpIssuer/otpAccount/otpSecret/otpPeriod/otpDigits/otpAlgorithm`；`customFields: List<CustomField(label,value,kind)>`；`createdAt/updatedAt`；`subtitle` 生成列表副标题。
- `MediaEntry / MediaIndex / SealedMediaArchive / MediaKind`。
- UI 字段定义：`VaultItemFields.fieldsFor(item)` 按类型生成 `FieldSpec(key,label,value,secret,multiline,choices,canGenerate)`；`updateField` 写回；`searchableText` 供列表搜索（仅内存）。

### 6.7 `VaultViewModel`

- `VaultUiState`：`initialized, unlocked, items, mediaEntries, videoEntries, busy, progressText, toast, lockedOutUntil, autoLockSeconds, clipboardClearSeconds`。
- 动作：`refresh`、`createVault`、`unlockWithPassword`（统一 `handleUnlockResult`）、`changeMasterPassword`、`saveItem`、`deleteItem`、设置更新、`copyToClipboard`、`shareExport/exportToUri/importFromUri`、`pickAndEncryptImages`（→ 请求删除原图）、`pickAndEncryptVideos`（→ 进度文本 → SAF 文件尝试删除 → 请求 MediaStore 删除）、`downloadMediaImage`（保存到 `Pictures/私语`）、`deleteMediaImage/deleteVideo`、`loadImage(id,thumbnail)`（缩略图按 ID 缓存）、`loadVideoThumbnail`、`videoDataSourceFactory`、`onAppBackground/onAppForeground/lock`。
- `toast` 通过 `VaultApp` 的 `SnackbarHost` 展示 3.2 秒。

---

## 7. 页面与导航

单 Activity + 手写 `Route` 状态机（无 Navigation 库）：

| Route | 页面 | 返回父级 | 说明 |
|---|---|---|---|
| `Unlock` | `UnlockScreen` | — | `isSetup = !state.initialized`：创建主密码（输入两次+强度提示）或解锁（倒计时禁用） |
| `Home` | `HomeScreen` | — | 品牌区 + 安全状态条 + 三张入口卡片（查看个人信息/查看图片/查看视频，带数量角标） |
| `List` | `VaultListScreen` | Home | 条目列表 + 搜索 + 类型图标；右下 FAB 新增；顶栏设置与锁定 |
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

## 9. 构建、签名与发布

### 9.1 工具链与命令

- JDK 17（本机 `.build-tools` 内为 17.0.21.1+2）、Gradle 8.9、Android SDK Platform 35、Build-Tools 35.0.0。
- 常用命令（在 `VaultGuard/` 下）：

```bash
./gradlew testDebugUnitTest     # JVM 单测（20 个）
./gradlew assembleDebug         # 调试包 → app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease       # 正式包（R8+资源收缩+签名）→ app/build/outputs/apk/release/app-release.apk
```

- Windows 下若中文路径导致 AAPT/测试执行器异常，本机使用 ASCII 镜像目录 `D:\vaultguard-build\project`（`D:\vaultguard-build` 为联接）构建；工具链与 Gradle 缓存位于 `.build-tools` / `gradle-home`。
- `settings.gradle.kts` 使用阿里云 / 腾讯云 Maven 镜像；依赖解析不需要外网缓存以外的配置。

### 9.2 签名与混淆

- 正式签名读取根目录 `keystore.properties`（`storeFile/storePassword/keyAlias/keyPassword`，已 `.gitignore`）指向 `keystore/siyu-release.jks`（RSA 4096、PKCS12、别名 `siyu`、10000 天）；仅启用 v2+v3（minSdk 28 无需 v1）。
- Release 构建：`isMinifyEnabled=true`、`isShrinkResources=true`、`resourceConfigurations=["zh","zh-rCN","en"]`、打包排除常见 META-INF 冗余。
- `proguard-rules.pro` 关键保留：`kotlinx.serialization` 的 `Companion`/`serializer()`；应用内 `$$serializer`；枚举全部成员（密文 JSON 里落盘的是 `PASSWORD/CARD/...` 常量名）；`VideoDataSource` 兜底。
- 混淆映射输出到 `release-mapping/mapping-<version>.txt`（本地留存，用于还原线上崩溃堆栈；不入库）。
- 交付流程：构建 → `apksigner verify`（v2/v3）与 `zipalign -c` 校验 → 复制 `app-release.apk` 为 `安装包/私语-v<version>-release.apk`；旧版本包与映射是否保留以用户指示为准。

### 9.3 当前交付基线（v1.5.0）

- APK：`D:\workbuddy工作区\个人密码保险箱\安装包\私语-v1.5.0-release.apk`（3,772,389 字节 ≈3.60 MiB），SHA-256 `1dbd3c84c5d0e3bf36c94a49c0d51f975cb2ffde1330d1868e25443d985cd056`，v2+v3 签名，与 v1.4.0 同证书可覆盖升级。
- 测试：`assembleRelease testDebugUnitTest` 通过，17/17 单测通过，零代码警告。
- 未做：真机/模拟器点击与播放验证（本机无设备）；m3u8/HLS 未支持。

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

Android 仪器测试依赖已在 `build.gradle.kts` 声明但当前没有 `androidTest` 用例；真机交互验证由用户完成。

---

## 11. 已知限制、风险与技术债

- **测试边界**：只有加密/算法 JVM 单测；ViewModel、媒体导入、相册删除弹窗、ExoPlayer 播放、备份 ZIP 大文件路径均未经自动化或本机真机验证（v1.5.0 尚待 Mate50 实测反馈）。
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

### 评审清单
改完任何功能必须过：`testDebugUnitTest` + `assembleRelease` → 检查 APK 权限/签名（无网络、无 USE_BIOMETRIC）→ 旧版数据/备份兼容 → 更新 `ARCHITECTURE.md`、`PRODUCT.md`、`README.md` / `说明.md`（如需）→ **提交并推送到 `origin main`，确认远端与本地 HEAD 一致**。
