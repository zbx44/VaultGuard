# 私语（Siyu）

**本地私有加密资产 + AI 辅助录入 / 查询 / 智能检索**的 Android 应用。所有敏感资产（账号密码、银行卡、身份信息、私密图片与视频、条目备注图）在写入磁盘前已用 **AES-256-GCM** 加密，主密码永不落盘、无法找回；本地 AI（Qwen3.5-0.8B，运行在手机 `:llm` 独立进程）负责聊天式查找账号 / 照片 / 视频、整理相册与标签、图片识别和图库分析。**数据不出手机，没网也能用**：应用不申请网络权限、不依赖任何云端服务，断网或飞行模式下全部功能可用。

- 语言：Kotlin + Jetpack Compose（Material 3）
- 最低系统：Android 9（API 28），目标 Android 15（API 35）
- 解锁方式：**仅主密码**（至少 6 位），不提供指纹或其他生物识别解锁
- 权限：相册与视频读取（Android 13+ 为 `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO`，旧系统为 `READ_EXTERNAL_STORAGE`）与 Android 9 保存图片所需的 `WRITE_EXTERNAL_STORAGE`（`maxSdkVersion=28`），**不申请网络权限**（Media3 默认合并的 `ACCESS_NETWORK_STATE` 已显式移除）

## 安全模型（信封加密）

```
主密码 ──PBKDF2-HMAC-SHA256(60 万次, 16B 随机盐)──► KEK ──AES-256-GCM──► 封装随机 32B VMK
随机 VMK ──AES-256-GCM(每条独立 12B IV + AAD 绑定条目 ID)──► 每条条目密文
```

- **主密码不存储**：只在解锁瞬间参与派生，输错 5 次起指数退避锁定（30s → 2min → 10min → 30min）。
- **磁盘只有密文**：`vault.enc.json` 中不含标题、账号、密码、类型等任何明文，条目 ID 为随机 UUID；GCM 认证标签可检测任何篡改或密文调包。
- **仅主密码解锁**：不保存指纹模板，也不保留任何生物识别包装密钥。升级前开启过指纹的旧保险箱，首次用主密码解锁后会自动清除遗留的 Keystore 包装密钥与密文中的旧指纹字段，旧主密码仍然有效。
- **附加防护**：`FLAG_SECURE` 禁止截屏与最近任务预览、`allowBackup=false` 禁止云备份与设备迁移、后台超时自动锁定并清空内存密钥、复制密码后定时清空剪贴板。
- **加密图片**：相册多选（不限张数）→ 逐张用 VMK + 独立 IV + 绑定图片 ID 的 AAD 加密后存入私有目录 `filesDir/vault/media/<UUID>.enc`，图片索引同样加密；加密成功后再请求系统删除相册原图（Android 11+ 由系统弹确认框）。App 内提供缩略图网格与全屏查看，支持双指缩放、拖动、双击缩放、左右/上下滑动切换；全屏页可点「下载」把图片无损保存回系统相册 `Pictures/私语`，用于恢复或导出。
- **加密视频（SYV1 分块格式）**：视频按 1 MiB 分块做 AES-256-GCM 加密，每块独立随机 IV，AAD 绑定视频 ID、文件随机 salt、块序号与分块大小（防调包、重排、截断与跨文件拼接）；块数、明文总长与文件长度由加密认证的元数据严格校验。加密导入全程流式处理、写临时文件后原子改名，同时保存加密缩略图与时长/尺寸；导入成功后请求系统删除原视频。播放使用 Media3 ExoPlayer + 自定义解密数据源 `VideoDataSource`，按需读取并解密播放器所需分块，**不写明文临时文件**；支持进度拖动与全屏横屏，切后台自动暂停，离开页面或锁定即释放并清空缓冲。视频选择页默认筛选夸克下载（路径或文件名含 quark / 夸克），可切换全部视频，并支持系统文件选择器兜底。
- **换机迁移**：导出的 `.vault` 文件整体仍是密文；没有视频时沿用旧版单 JSON（图片密文 base64），包含视频时自动改为 ZIP 容器（`vault.json` + 原始加密媒体文件流式写出）。导入自动识别两种格式并兼容旧备份，媒体在密码校验通过后才替换进保险箱。

## 功能

- 解锁：创建主密码（至少 6 位，强度评估仅作提示）、主密码解锁、失败退避锁定
- 条目类型：账号密码、银行卡、身份信息、自定义字段；动态口令（RFC 6238）与安全笔记仅保留旧数据兼容，新建入口已隐藏
- 图片备注：每个条目可绑定多张加密图片（相册多选/拍照），详情页可缩放查看、下载回相册；删除条目会一并删除备注图；随备份导出导入
- 工具：安全密码生成器（`SecureRandom`，无取模偏差；默认 10 位，6~20 位可调）
- 加密相册：多选导入、缩略图网格、全屏缩放滑动、下载回相册
- 加密视频：夸克下载筛选 / 全部视频多选导入、分块加密、应用内安全播放与全屏、删除
- 本地 AI（v1.6.0，纯离线）：用手机本地小模型 **Qwen3.5-0.8B**（Q4_K_M + mmproj-F16，约 732 MB，用户自行导入，不随 APK）做图片识别——条目备注图可「AI 识别」得到描述/标签/类别并可一键写入条目备注；加密相册可批量「AI 分析图片」；模型在独立 `:llm` 进程运行，锁库/释放/进程回收即释放内存
- 重复图片检查（v1.6.0）：加密相册内按 SHA-256 完全相同 + dHash 感知哈希近似（汉明距离 ≤8）分组，支持逐张勾选「保留/待删除」与批量删除（每组至少保留 1 张）
- 设置：修改主密码（至少 6 位，仅重封装 VMK，不重加密条目）、自动锁定与剪贴板清空策略、本地 AI 模型导入/释放/删除、加密导出/导入
- **AI 原生聊天首屏（v1.7.0，v1.7.1 微调）**：解锁后首屏为聊天（消息流 + 输入框 + 快捷指令「找账号 / 找照片 / 找视频 / 整理相册 / 最近操作」）。本地模型把自然语言解析成严格的 `ActionPlan` JSON（只允许 3 个白名单工具），ToolExecutor 执行只读查询返回结果卡（账号卡完整展示并可复制，密码只出现在卡片字段里、绝不进入聊天文本或模型视图）；写操作（打标签 / 加相册 / 移入回收站）先生成确认卡，点「确认执行」后才执行；低置信度或未知意图会追问并展示人工入口。条目 / 相册 / 视频 / 设置页保留为兜底，与 AI 共用 `VaultService` 门面。v1.7.1 去掉遮挡输入框的悬浮「一键锁定」按钮，立即锁定改为顶栏锁形图标
- **UC 视频导入（v1.7.0）**：SAF 选择 UC 导出文件夹（m3u8 + ts 分片集，支持标准 HLS AES-128 流式解密）或单个可识别视频流文件（MP4/TS/MKV 等，含明文 .dat/.uc），解密/合并后的字节流直接交给 SYV1 按 1 MiB 分块加密，**不落明文临时文件**；导入可取消、失败自动回滚；私有加密/非标准加密明确提示「请先从 UC 导出为 MP4 再导入」
- **回收站（v1.7.0）**：相册 / 视频 / 播放页 / 聊天卡片中的删除统一先移入回收站，可恢复或清空（清空才永久删除密文）；回收站条目不出现在相册、视频列表与 AI 搜索结果中
- **审计（v1.7.0）**：AI 工具调用与确认/取消操作写入 `vault/audit.enc.json`（VMK 加密），字段为时间、主体（AI/我/系统）、工具、动作、参数摘要、对象 ID、结果；绝不记录密码等敏感值

## 项目结构

```
VaultGuard/
├── app/                         # 应用模块（UI + 业务 + 加密）
│   └── src/main/java/com/vaultguard/app/
│       ├── AppContainer.kt      # 手动依赖注入容器，扩展新模块在此注册
│       ├── core/
│       │   ├── ai/              # LocalLlm（模型导入/状态/识别）、AiResultParser、提示词模板
│       │   │   ├── action/      # ActionModels、ActionPlanParser（严格 JSON）、ActionPrompts、ActionPlanner
│       │   │   ├── tools/       # VaultService 门面、ToolRegistry、ToolExecutor、审计（Audit）
│       │   │   └── chat/        # ChatEngine（自然语言 → 结果卡/确认卡）
│       │   ├── crypto/          # PBKDF2 派生、AES-GCM、信封结构、旧指纹密钥清理、媒体加密、VideoCrypto（SYV1 分块）
│       │   ├── media/           # VideoDataSource、NoteImageProcessor、LlmImagePreparer、ImageFingerprint、DuplicateFinder
│       │   ├── model/           # VaultItem、EncryptedMedia（MediaEntry 含图片/视频/备注图/AI 结果）等数据模型
│       │   ├── storage/         # 原子密文存储、设置、加密媒体存储、相册/视频适配、导入导出（JSON/ZIP）、同步适配器扩展点
│       │   └── util/            # 密码生成器、TOTP 生成器
│       └── ui/                  # Compose 界面：解锁、主页、条目、加密相册（含查重页）、加密视频、设置
├── llmcore/                     # 可复用本地 LLM 库模块（AAR）：:llm 独立进程服务 + LlmClient + libvaultllm.so（arm64-v8a）
└── llm/
    ├── native/                  # JNI 桥接（llama.cpp + mtmd）与独立 CMake 工程
    └── build-android.sh         # 交叉编译脚本：产物 → llmcore/src/main/jniLibs/arm64-v8a/libvaultllm.so
```

本地 AI 复用：其他应用可依赖 `llmcore`（源码模块或 AAR），复用同一份推理代码与原生库；模型文件路径由调用方传入（详见 `ARCHITECTURE.md` §8.9 与 §12）。

扩展点：`ItemType` + `customFields` 新增数据类型无需改动密文格式；`VaultSyncAdapter` 预留端到端加密同步接口（只传密文）。

## 构建

需要 JDK 17 与 Android SDK（platform 35、build-tools 35.0.0）。

```bash
# 单元测试（88 个：加密核心、TOTP 向量、媒体 AAD 防调包、视频分块防篡改/重排/截断、查重算法、AI 输出解析、ActionPlan 解析/规划/工具/确认与审计闭环、UC m3u8/AES-128 解密合并与回滚、SYV1 随机 seek）
./gradlew testDebugUnitTest

# 编译调试包
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk

# 编译正式版（R8 混淆 + 资源收缩 + 正式签名，含 arm64-v8a 本地推理库，约 12.4 MB）
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

本地推理原生库已预编译在 `llmcore/src/main/jniLibs/arm64-v8a/libvaultllm.so`，常规构建无需 NDK。需要修改 JNI 桥接（`llm/native/`）或升级 llama.cpp 时，准备 NDK r27c、CMake 3.31+、Ninja 与 llama.cpp 源码（`tools/mtmd` 存在）后运行 `bash llm/build-android.sh` 重新生成。模型文件（Qwen3.5-0.8B Q4_K_M + mmproj-F16）约 732 MB，不随仓库与 APK 分发，安装后在「设置 → 本地 AI 模型（离线）」从手机文件导入。

正式版签名读取项目根目录的 `keystore.properties` 与 `keystore/siyu-release.jks`（均已 `.gitignore`，**不会入库**）。请务必备份这两个文件：丢失后将无法发布可覆盖安装的升级包。调试版与正式版签名不同，从调试版切换需先在旧版「设置 → 导出加密备份」，卸载旧版安装正式版后再导入 `.vault` 备份。

也可直接用 Android Studio 打开本目录同步运行。`settings.gradle.kts` 已配置国内 Maven 镜像（阿里云 / 腾讯云）以加速依赖解析。

## 说明

- 主密码**无法找回**，创建后请离线妥善保管。
- 本仓库不包含 APK 产物与本机工具链缓存。
