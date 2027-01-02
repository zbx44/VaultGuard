# PRODUCT.md — 私语（Siyu）

> 项目：`D:\workbuddy工作区\个人密码保险箱\VaultGuard`
> 当前版本：v1.19.0（versionCode 37）
> 本文定义**产品做什么、不做什么、现在到哪一步、下一步怎么走**；技术实现见 [ARCHITECTURE.md](./ARCHITECTURE.md)，下一步路线见 [ROADMAP.md](./ROADMAP.md)，本地 0.8B 效率优化方案见 [AI_EFFICIENCY.md](./AI_EFFICIENCY.md)。
> 最后更新：2027-01-02。

---

## 1. 产品定位

**私语**是一款**本地私有加密资产 + AI 辅助录入 / 查询 / 智能检索**的 Android 应用：加密资产只存在手机里，AI 也在手机本地运行，**数据不出手机，没网也能用**。核心承诺：

1. **手机丢了也不泄露**：所有条目、图片、视频在落盘前已用 AES-256-GCM 加密；主密码不落盘、不联网、不申请网络权限；磁盘上只有随机 ID 与密文。
2. **主密码是唯一钥匙**：不提供指纹/生物识别（v1.4.0 起明确取消）；主密码至少 6 位，强度只提示不阻止；忘记主密码无法找回，只能靠加密备份恢复。
3. **隐私资产不只密码**：除账号密码、银行卡、身份信息、动态口令外，把相册里的敏感图片、夸克/UC 下载的视频也加密收进同一保险箱，并能在 App 内安全查看/播放。
4. **AI 是本地助手，不是云服务**：聊天找账号 / 找照片 / 找视频 / 整理相册 / 打标签 / 为笔记与可读文件生成摘要与自动标签由手机本地模型解析为严格的白名单指令，只能通过 `VaultService` 访问存储；写操作默认必须确认并记审计（v1.14.0 起可在设置中显式开启「低风险写操作不再确认」，仅打标签 / 加相册 / 文件改名生效），密码只在界面卡片展示、不进聊天文本与审计；模型、识别结果与输入图片全部留在手机内，断网或飞行模式全部功能可用。
5. **可视化、稳重、单手可用**：墨蓝 + 暖金 + 宣纸白视觉；聊天首屏 + 人工兜底入口；离开自动锁定；复制自动清剪贴板。

目标用户：Android 9+ 手机上的单个个人用户，用来保存密码、证件、银行卡、动态口令以及不想留在相册/下载目录里的私密图片与视频，并用本地离线 AI 快速找回这些资产。

---

## 2. 当前功能范围（v1.19.0 已交付）

### 2.1 解锁与主密码

| 能力 | 规则 |
|---|---|
| 首次创建 | 输入两次主密码，≥6 位即可创建；显示强度评估（弱/中/强）与改进建议，但**不阻止**弱密码 |
| 解锁 | 仅主密码；连续输错策略（v1.18.0）：第 1 次不锁定，第 2 次锁 30 秒，第 3 次锁 1 分钟，第 4 次锁 2 分钟，第 5 次清空全部数据并初始化应用；失败计数写入保险箱文件，重启后仍生效，成功解锁清零；登录页显示当前版本与剩余机会 |
| 修改主密码 | 设置页输入当前密码 + 新密码两次（≥6 位）；只重封装 VMK，条目/图片/视频无需重加密 |
| 自动锁定 | 切后台/锁屏超过设定秒数自动锁定并清空内存密钥；选项 0（立即）/30/60/300/900 秒，默认 60 |
| 手动锁定 | 主页右下角悬浮按钮「一键锁定」；条目列表页顶栏锁图标 |
| 剪贴板保护 | 复制账号/密码等后按设定（15/30/60 秒或不自动清空，默认 30 秒）清空；锁定时立即清空 |
| 旧版兼容 | 旧版本开启过指纹的保险箱仍用旧主密码解锁，自动清理遗留指纹包装密钥与旧字段 |

### 2.2 个人信息条目

| 类型 | 字段 | 专属能力 |
|---|---|---|
| 账号密码（默认） | 标题、账号/用户名、密码、网址、备注 | 密码显示/隐藏、密码生成器（默认 10 位，6~20 位可调） |
| 银行卡 | 银行名称、开户行、账号/卡号、密码（取款/查询）、持卡人、备注 | 密码生成器、卡号尾号副标题 |
| 身份信息 | 归属（本人/他人）、姓名、身份证号码、备注 | 身份证号默认隐藏 |
| 动态口令（新建入口已隐藏） | 服务商、账号、Base32 密钥、周期（15/30/60s）、位数（6/8）、算法（SHA1/SHA256/SHA512）、备注 | RFC 6238 实时验证码 + 倒计时进度条 + 复制 |
| 自定义 | 标题 + 任意多条自定义字段（字段名 + 内容 + 「保密字段」开关，默认隐藏；模型保留 TEXT/SECRET/URL 三种 `FieldKind`） | 增删自定义字段 |
| 安全笔记 | 模型保留 `SECURE_NOTE`（兼容旧备份），**不开放新建入口** | — |
| 动态口令（新建入口隐藏） | 底层保留 TOTP 字段与旧条目查看/复制；**新建/编辑类型 Chip 不再出现**，用户确认暂不需要两步验证 | 仅旧数据兼容 |
| 所有条目（图片备注） | 每个条目可绑定多张加密图片备注（如银行卡卡面、证件照片），支持相册多选、拍照、全屏缩放查看、下载回相册、删除 | 加密保存、编辑增删、删除条目级联清理、备份导出导入 |

- 列表：展示类型图标、标题、副标题、所属分类；顶部内存搜索（不在磁盘留明文索引）；右上角设置/锁定，右下角新增。
- 详情/编辑：复制各字段（自动清剪贴板）；编辑页类型可切换；字段随类型动态变化；密码类字段可一键生成安全随机密码（长度 8–64，可选大小写/数字/符号、排除易混淆字符）；删除前二次确认。

### 2.3 加密图片

- **条目图片备注**：所有个人信息条目（账号密码、银行卡、身份信息、动态口令、自定义）在编辑页「图片备注」区可「从相册添加」（复用 App 自建相册多选页，Dialog 内不限张数）或「拍照」；新图为待保存状态，点「保存」时才逐张编码加密（剥离 EXIF/定位、按方向旋正、长边压缩到 2048、JPEG 88）；详情页以网格显示，点开进入全屏查看器（双指缩放/翻页/下载到 `Pictures/私语`/删除）；删除条目会级联删除其全部备注图密文；备注图不进入「加密相册」列表，但随备份一起导出导入；AAD 绑定 `note:<条目ID>:<图片ID>`，密文不能跨条目挪用。
- **导入**：主页「查看图片」→ 加密相册 → 选择图片，进入 App 自建相册多选页（不依赖华为/鸿蒙系统选择器，避免退化为单选）：支持单选、连续多选、全选、重复进入继续追加，**数量不限**；随后逐张加密保存。
- **加密**：每张独立随机 IV + 绑定图片 ID 的 AAD，密文存 `filesDir/vault/media/<UUID>.enc`，索引整体加密存入 `vault.enc.json`。
- **回删原图**：加密成功后仅对成功的图片请求系统删除原图（Android 11+ 弹系统确认框；Android 10 及以下尝试直接删除，失败提示手动删除）。
- **浏览**：缩略图网格；点击全屏查看（黑底、双指缩放、拖动、双击缩放、缩放时禁用翻页、左右滑动/上下滑动切换并可切换方向）；底部显示文件名与页码。
- **下载/恢复**：全屏页点「下载」把图片**无损原始字节**保存回系统相册 `Pictures/私语/`，用于恢复或导出；Android 9 会先申请存储权限。
- **删除**：网格或全屏页删除，删除密文并确认，不可恢复。

### 2.4 加密视频（v1.5.0 新增）

- **入口**：主页「查看视频」→ 加密视频（2 列卡片，缩略图 + 时长 + 大小）。
- **选择**：选择视频页默认「夸克下载」筛选（视频路径/文件夹/文件名包含 `quark` 或 `夸克`）；可切「全部视频」；支持全选、多选、勾选后加密；未被媒体库索引的夸克私有目录文件可用「文件选择器」（SAF `OpenMultipleDocuments`）兜底；无权限时页内授权引导。
- **加密**：流式按 1 MiB 分块 AES-256-GCM（SYV1），每块独立 IV，AAD 绑定视频 ID + 文件 salt + 块号 + 分块大小；总块数/明文长度加密认证；写临时文件后原子改名；开始前检查剩余空间（至少预留 32 MiB），空间不足跳过并计数；每成功一个立即落盘索引；进度遮罩显示「正在加密 i/n：文件名」并拦截误触。
- **缩略图**：提取视频首帧缩放为 ≤360px JPEG(72)，用独立 AAD 命名空间单独加密保存；失败不影响视频入库（显示占位）。
- **回删原视频**：MediaStore 来源的视频在加密成功后请求系统删除（Android 11+ 确认框；≤Android 10 尝试直接删）；SAF 来源尝试直接删除原文件，失败提示手动删除。
- **播放**：App 内 ExoPlayer 直接读取分块密文，按需解密当前块，**不产生明文临时文件**；支持播放/暂停、拖动进度、时间显示；全屏按钮切换横屏并隐藏系统栏；切后台自动暂停；离开页面或锁库释放播放器；损坏/不支持格式给出错误提示。
- **删除**：卡片删除密文、缩略图与索引元数据。

### 2.5 设置与备份迁移

- **解锁方式说明**：仅主密码；提示主密码不存储、不上传、无法找回。
- **自动锁定与剪贴板**：下拉选项即时生效并持久化。
- **修改主密码**：见 §2.1。
- **导出加密备份**：两种方式——「分享导出」（生成 `.vault` 并用系统分享面板发到微信/网盘/邮箱等）与「导出到文件」（SAF 选择保存位置）。
  - 不含视频且全部媒体密文 ≤ 8 MiB 时：旧版单 JSON（图片密文 base64 放 `mediaArchives`）；超过 8 MiB 或有视频时改走 ZIP 容器（`vault.json` + `media/` 密文文件，流式读写）。
  - 含视频时：ZIP 容器（`vault.json` + `media/` 下原始密文文件流式写出），避免大视频进内存。
  - 备份文件全程是密文，不含任何明文。
- **导入加密备份**：选择 `.vault` 文件 → 输入该备份对应的主密码 → 校验成功后**整体覆盖**当前保险箱与媒体文件（自动识别旧 JSON 与 ZIP 两种格式，兼容旧备份）。界面有明确“将覆盖当前保险箱”的提示与二次确认。
- **应用加固**：`FLAG_SECURE` 禁截屏/录屏/最近任务预览；`allowBackup=false` 禁止系统云备份；不申请网络权限；R8 混淆与资源收缩。
- **系统要求**：Android 9（API 28）及以上，target Android 15；包名 `com.vaultguard.app`；应用名「私语」。

### 2.7 本地 AI：图片识别、图库查重与分析（v1.6.0 新增）

**定位**：全部在手机本机离线运行，不联网、不申请网络权限；模型文件不打包进 APK，由用户在设置页从手机文件导入一次（约 732 MB，推荐模型见下）。

| 能力 | 行为 |
|---|---|
| 模型管理（设置 →「本地 AI 模型（离线）」） | 显示模型是否已安装、占用空间；「导入模型文件」一次多选两个 `.gguf`：主模型（如 `qwen3.5-0.8b-q4_k_m.gguf` / `Qwen3.5-0.8B-Q4_K_M.gguf`）与文件名含 `mmproj` 的视觉投影（`mmproj-F16.gguf`）；校验 GGUF 文件头、剩余空间（文件大小 + 128 MB 余量），复制完成后自动替换；支持只补其中一个；「释放模型内存」「删除模型」；导入后无需重启 |
| 推荐模型 | **Qwen3.5-0.8B**（Unsloth `Qwen3.5-0.8B-GGUF`）：`Qwen3.5-0.8B-Q4_K_M.gguf`（约 508 MB）+ `mmproj-F16.gguf`（约 196 MB），Apache-2.0 许可；比 2B 更小更快，适配 8 GB 内存手机；推理在独立 `:llm` 进程中运行，锁库/释放/进程回收即释放内存 |
| 条目图片备注 AI 识别 | 条目详情 → 点开备注图片 → 底部「AI 识别这张图片 / 重新 AI 识别」：本地模型给出「描述 / 标签 / 类别」，结果加密保存到图片元数据并弹窗展示；可一键「写入条目备注」把描述追加到条目文字备注（只写 note，绝不动账号、密码、卡号等字段），也可只保存不写入；再次查看图片时底部直接显示 AI 描述 |
| 加密相册 AI 分析 | 相册页「AI 分析图片」：对尚未分析的相册图片逐张生成描述/标签/类别并加密保存；进度遮罩显示 `正在分析图片 i/n`；单张失败不中断；全屏查看页底部显示 `AI：描述 · 类别 · 标签`；模型未安装时提示先导入 |
| 重复图片检查 | 相册页「重复图片检查」：对相册图片做 **SHA-256 完全相同** + **dHash 感知哈希近似**（64 位，汉明距离 ≤8）比对，列出所有 ≥2 张的分组并标注「完全相同」或「相似（差异 x/64 位）」；每组默认保留第一张、其余默认勾选「待删除」，可逐张切换；每组至少保留 1 张（全选时禁止删除并提示）；确认后批量删除所选图片密文并自动重扫；历史图片首次查重会先补算指纹（进度提示） |
| 隐私边界 | 无网络权限；图片、模型、识别结果均不出手机；送入模型的图片只在内存中缩放为长边 ≤768 的 JPEG 并在用后清零；AI 结果与指纹只写入已加密的媒体索引；模型文件不参与备份；锁库时自动请求 `:llm` 进程释放模型并清空识别结果弹窗/查重结果 |
| 已知限制 | 仅加密相册图片参与查重（不含备注图与视频）；仅 `arm64-v8a` 手机支持本地 AI；0.8B 模型能力有限，描述可能不够准确或偶尔不按格式输出（解析器会宽松兜底）；首次加载模型需数秒；AI 分析逐张串行，图片多时耗时较长；未做低内存自动卸载（依赖锁库/手动/系统回收） |

### 2.8 AI 原生交互与 UC 视频导入（v1.7.0 新增）

- **聊天首屏**：解锁后默认进入聊天页，输入行左侧「+」选择照片/拍照（选照片用应用内媒体库网格，拍照走系统相机）+ 人工兜底入口（个人信息/加密相册/加密视频/笔记/文件/回收站；笔记与文件入口分别由 v1.11.0 / v1.12.0 加入）；消息流渲染文本、账号卡、媒体卡、笔记卡、文件卡、RAG 来源卡、确认卡、执行结果卡与任务状态；对话文字加密保存可查看历史。
- **本地 AI 性能自检与预算（v1.9.0）**：设置页自动测一次本地模型（加载耗时、首 token 延迟、生成速度、内存余量），展示本地 AI 状态（高/中/低/不可用）、模型版本、上次检测时间与「重新检测」；4 档预算（maxTokens、超时、重试次数、few-shot 数量、降级策略）加密保存到 `vault/ai-profile.enc.json`，按设备/模型版本失效并自动重测；ActionPlanner 读取预算执行，不可用时走规则兜底并关闭聊天输入与图片识别入口（仅保留手动入口）。
- **ActionPlan 与工具**：v1.7.0 初版本地模型输出严格 `ActionPlan` JSON、只允许 `search_accounts`、`search_media`、`update_tags` 三个规划工具；此后随版本演进：v1.9.6 起模型主输出改为一行 `工具|参数=值`（仍兼容 JSON 解析），v1.10.0 起工具集合、参数白名单、提示词工具行与确认规则全部由 `ToolRegistry` 的 `ToolSpec` 派生（当前共 15 个工具、其中 12 个 `plannerVisible` 可规划，`add_to_album`、`trash_media` 只由结果卡/确认卡触发、`create_account` 只由聊天图片触发），v1.14.0 起两阶段域路由与低风险免确认（详见 §2.21）；路径/密钥/密码类参数始终在解析与校验两层被拒绝。
- **聊天图片“加到个人信息”分步识别（v1.9.2）**：先按规则判断意图（加标签/相册/删除等媒体操作不进入）；再让本地模型只判断图片类型（账号密码 / 银行卡 / 证件 / 其他备注）；然后按类型用专用字段提示词与示例提取；若账号为空或与密码相同，再单独补读「标题 + 账号」一次；最后由解析器规范化（字段别名、占位值过滤、标题去标签、按网址域名补网站名）。确认卡仍先展示，确认后加密保存并附带图片备注；「其他备注」保存为自定义条目。条目编辑页「AI 识别图片并填写条目」复用同一流程。
- **确认与审计**：任何写操作先生成确认卡（展示将做什么、影响对象、是否可撤销），用户点确认后再次校验并执行；取消/过期不产生修改。审计写入 VMK 加密的 `vault/audit.enc.json`，字段不含密码。
- **隐私边界**：账号卡在界面完整展示密码等字段并提供复制；聊天文本、模型视图与审计都不含密码；用户问密码时 AI 只打开账号卡，不复述密码。
- **UC 视频导入**：支持 SAF 单文件（MP4/TS/MKV 等可识别视频流）与文件夹 m3u8+ts 分片集（标准 AES-128 流式解密），含 UC 新版 `xxx.m3u8 + xxx.m3u8_contents/` 子目录分片结构；解密/合并流直接进入 SYV1 1 MiB 分块加密，不落明文临时文件；可取消、失败回滚；非标准/私有加密明确提示先导出 MP4。
- **播放页增强**：显示来源（UC/夸克/本机）、标签与相册；支持加入相册、移入回收站；继续复用 `VideoDataSource` + ExoPlayer 随机 seek、后台锁定后重新解锁播放。
- **回收站**：相册/视频/播放页/聊天删除统一进回收站，可恢复或清空；回收站内容不参与搜索、查重与备份。

### 2.9 视频播放增强、默认缩略图与 UC 批量导入（v1.9.3）

- **5 倍速播放**：播放页顶栏新增倍速按钮，可选 0.5× / 0.75× / 1× / 1.25× / 1.5× / 2× / 3× / 5×（默认 1×，切换视频后重置）；5 倍速下音频保持原音调，播放/暂停、拖动进度、全屏横屏均可用。
- **视频列表默认显示第一帧缩略图**：普通导入与 UC 单文件导入继续在导入时保存加密缩略图；UC 的 m3u8 合并视频在加密完成后直接从 SYV1 密文提取第一帧生成加密缩略图（`EncryptedVideoDataSource` + `MediaMetadataRetriever`，不落明文临时文件）；旧版本导入且缺少缩略图的视频在打开视频列表或回收站时自动回填第一帧并加密保存；确属无法解码的视频仍保留占位图标，不会阻塞列表。
- **UC 视频导入支持多选**：导入页改为「选择 → 待导入清单 → 开始导入」：文件夹内列出的 m3u8 带复选框（默认全选，可全选/取消全选），加入「待导入清单」后可继续选择其他文件夹或视频文件；「选择视频文件」使用系统多选（`OpenMultipleDocuments`），自动嗅探可识别的单文件视频并加入清单；清单可移除单项或清空，AES-128 手动密钥对整个批次生效。
- **批量导入进度固定在最上方**：进度卡片固定在页面顶部（不随下方清单滚动），显示「正在导入 i/n：文件名 · 阶段/已处理大小」；导入期间除「取消导入」外，页面按钮、勾选、清单、滚动、系统返回键与顶栏返回全部锁定。
- **批量导入结果**：按清单顺序逐个加密入库，单个失败不中断后续；有失败时成功项从清单移除、失败项保留并弹窗列出原因（可修正后重试）；全部成功时单个导入进入播放页、多个导入返回视频列表；取消只回滚当前正在导入的视频，之前已完成的保留，并提示已完成数量。

### 2.10 图片新增条目识别稳定性修复（v1.9.4）

- **问题**：聊天或拍照“把这个加到个人信息”时，同一张密码卡片截图有时被分类成「其他备注」，结果只生成自定义条目（标题、备注都只有一个密码值），识别信息远少于条目编辑页的「AI 识别」。根因是 0.8B 本地模型第一阶段分类不稳定，分类错后走了备注提示词。
- **分类规则强化**：分类提示词补充规则——图上有“用户名/账号/密码/网站/邮箱/手机号/登录”等字段、顶部有网站域名、或界面是账号详情/密码卡片，优先判为「账号密码」。
- **误分类兜底**：备注结果很短（≤24 字）、标题与备注相同或含账号/密码/网站线索时，自动再用账号提示词识别一次；仅当结果具备真实账号特征（有网站域名 + 账号或密码，或邮箱/手机号 + 密码）才改判为账号条目；普通备注（WiFi、门禁、地址等）即使带“密码”字样也不会被误改成账号。
- **标题与字段清洗**：丢弃「密码保险箱界面 / 登录界面 / 账号详情 / ××页面 / ××截图」等界面描述标题，改用网址域名主体作标题（www.example.net → example）；账号提示词新增同款账号详情页示例，并要求逐字符照抄账号、密码、网址（区分 z/c、0/o、1/l，不改写不补全）。
- **路径一致**：聊天图片新增与条目编辑页「AI 识别图片并填写条目」共用同一分步识别管线；识别结果仍先生成确认卡/表单供核对，确认后加密保存并附带原图为图片备注。

### 2.11 视频全屏跳转修复与仿真数据清理（v1.9.5）

- **问题**：视频播放页点击右上角「全屏」，Activity 因横竖屏配置变化被系统重建，`VaultApp` 的路由状态（`remember`）重置为首页，于是自动跳回首页对话界面、播放中断。
- **修复**：`AndroidManifest.xml` 的 `MainActivity` 增加 `configChanges`（orientation / screenSize / smallestScreenSize / screenLayout / keyboardHidden / keyboard / navigation / uiMode / density / fontScale），全屏切换横屏时只触发配置变更而不重建 Activity；播放页路由、全屏状态与 ExoPlayer 播放进度都保留，退出全屏同样不再跳页。
- **仿真数据清理**：代码、测试、提示词示例与文档中不再包含任何真实个人数据；统一使用仿真手机号 `13800138000`、用户名 `demo_user`、密码 `DemoPass123`、邮箱 `demo@example.com`、网站 `www.example.net`。

### 2.12 聊天 AI 响应提速与等待交互（v1.9.6）

- **问题**：自检显示首 token 921ms、生成 6.1 token/s，但发一句话仍约 10 秒才有结果，期间界面只有静态「正在理解你的话…」。原因是每次都要把约 900+ token 的长提示词（长说明 + 6 个长示例）交给 0.8B 模型，再让它生成约 50 token 的完整 JSON。
- **规则快路径**：`ActionPlanner.plan` 在预算可用且输入非空时，先执行 `RulePlanner.fallback`；明确的账号/密码类查询（如「文档中台密码」「帮我找一下 GitHub 的账号」）直接生成 `search_accounts` 计划返回，不调用模型，即时出结果；写操作/媒体类请求仍不接管、交给模型或追问。
- **提示词与输出精简**：`ActionPrompts` 改为精简说明 + 4 个短示例（HIGH/MEDIUM/LOW 分别带 4/2/1 个），模型默认只输出一行 `工具|参数=值`（约 8~15 token）；`ActionPlanParser` 新增紧凑指令解析（兼容 `输出：` 前缀、全角竖线、空白、句号、逗号分隔列表、跳过示例/解释行），仍保留原 JSON 解析并允许省略 `confidence`（默认 0.9）。
- **预算收紧**：`AiBudget` 的 `maxTokens` 降为 HIGH 96 / MEDIUM 80 / LOW 64，few-shot 数改为 4 / 2 / 1；超时与重试策略不变。
- **等待提示**：`ChatScreen` 的思考气泡每秒刷新「已用 N 秒」，3 秒后追加说明（文字请求提示首次使用先加载模型、密码/账号查询无需等待；图片请求提示识别需要几秒）。

### 2.13 相册图片重新 AI 分析 + 视频 AI 索引与片段检索（v1.9.7）

- **相册图片再次分析**：`VaultViewModel.analyzeGalleryImages(forceReanalyze)` 新增强制重跑参数；加密相册页当所有图片都已有 AI 描述时，按钮变为「重新 AI 分析全部」，点击先弹确认框（说明会逐张重新调用本地 AI 并覆盖已有描述/标签/分类），确认后覆盖写入 `aiCaption/aiTags/aiCategory/aiModel/aiAnalyzedAt`。
- **视频抽帧策略**：`VideoIndexTimeline.frameTimes(durationMs, 60000)` 生成 t=0s、60s、120s… 直到小于视频时长；首帧必须抽，恰好等于或超过时长的点不抽；时长不足 60 秒只抽 0s；72 分钟视频共 72 帧（0…4260s）。不做场景变化补帧、不做全片摘要/音频理解/多帧联合推理。
- **安全取帧**：`VaultService.getVideoFrame(videoId, tMs, maxEdge=768)` → `RepositoryVaultService` → `VaultRepository.readVideoFrame` → `MediaAlbumService.extractEncryptedVideoFrameAt`：只允许非回收站、时间点在时长内的视频；通过 `EncryptedVideoDataSource`（SYV1 `VideoCrypto.Reader` 按需分块解密）交给 `MediaMetadataRetriever` 解码，优先 `OPTION_CLOSEST_SYNC`，回退 `OPTION_CLOSEST` / `OPTION_PREVIOUS_SYNC`，缩放到长边 ≤768，内存压缩 JPEG；失败返回 null 不抛异常、不崩溃；AI/索引器只拿 `VideoFrame`，不接触文件路径、密钥或加密参数。
- **逐帧识别与容错**：`VideoIndexer` 串行处理每帧（取帧 → 单帧 JPEG + `VideoSegmentPrompts.INSTRUCTION` 调模型，`maxTokens=96` → `VideoSegmentParser.parse`）；每帧独立一次模型调用，不把多帧塞进同一 prompt；提示词要求只输出 `{"desc":"不超过30字","tags":["2-4个中文标签"]}`、不要 Markdown 和解释；解析器容忍代码块/前后文字/退化为逗号标签，截断 desc 30 字、tags 最多 4 个各 12 字；取帧失败、模型异常或解析失败均重试 1 次，仍失败记入 `skippedTimes` 并继续下一帧；每帧识别完立即将帧字节清零。全部帧失败时状态 `FAILED` 并保留元数据与索引文件，可重试或重建。
- **加密索引缓存**：`vault/index/video_segments/<videoId>.enc.json`，用 `VideoIndexCipher`（`AesGcmCipher` + VMK + `AAD_VIDEO_INDEX` 绑定 videoId）加密为 `SealedBlob` JSON，原子写入（同目录 `.tmp` + fsync + rename）；结构含 `videoId/durationMs/frameIntervalMs=60000/status/processedUntilMs/segments[{tMs,desc,tags,modelVersion,promptVersion}]/skippedTimes/videoTagSuggestions/modelVersion/promptVersion/pausedByUser/updatedAt/error`；每帧后落盘，支持断点续跑、暂停/继续、重新索引（restart 丢弃旧索引）、删除重建；模型或提示词版本变化由 `isStale` 判定并自动从 0s 重建；锁定时清空内存缓存，删除视频（永久删除/清空回收站/导入备份）时清理索引，回收站期间保留索引。
- **后台任务管理**：新增 `VideoIndexManager`（`AppContainer` 单例，独立 `SupervisorJob + Dispatchers.Default` 作用域）：串行队列、一次只跑一个视频；支持导入后自动入队、手动建索引、暂停/继续、删除、重新索引、应用建议标签；`onLocked` 取消当前任务并保存为 `PAUSED(pausedByUser=false)`，`onUnlocked` 自动续跑所有 `isResumableAfterUnlock` 索引；用户主动暂停记录 `pausedByUser=true`，解锁后不自动继续。自动入队需同时满足设置开关开启且 AI 自检档位为 HIGH/MEDIUM，低端/不可用默认不自动，手动「建索引」始终可用。
- **检索与 UI**：`RepositoryVaultService.searchMedia` 对视频除原有名称/标签/相册/描述文本匹配外，调用 `VideoSegmentSearch.match` 检索加密片段索引，命中片段按匹配度降序、同分按时间升序，受 `VideoSegmentSearch.DEFAULT_MAX_HITS=5` 与 `limit` 限制；`MediaSummary` 新增 `matchedSegments/videoIndexStatus/videoIndexProcessed/videoIndexTotal`；`ToolRegistry.executeSearchMedia` 把命中时间点写入模型视图与结果卡，未完成索引时由 `VaultService.videoIndexHint()` 给出「索引中，可先播放或稍后搜索」；聊天结果卡 `MediaCard` 展示命中时间点（▶ 时间 + 描述 + 标签），点击通过 `Route.VideoPlayer(id, startMs)` 跳转播放器并由 `VideoPlayerScreen(startPositionMs)` `seekTo` 到对应位置；视频列表卡片显示索引进度条与操作；设置页新增「导入后自动建视频索引」开关。
- **标签策略**：索引不自动修改视频正式标签；`VideoSegmentAggregator.suggestTags` 按片段标签频次（帧数 ≥4 时至少出现 2 次，最多 5 个）生成 `videoTagSuggestions`，用户在视频卡片点「应用建议标签」后才调用 `updateMediaTags` 写入视频 `tags`。

### 2.27 聊天路由误报收紧、统一词表与思考期提示（v1.19.0）

本轮针对聊天链路时延与交互反馈的三处问题做纯 Kotlin / UI 优化；不新增权限与持久化文件、不改密文格式与 `llmcore`：

- **统一路由词表**：新增 `core/ai/routing/VaultLexicon.kt`，把聊天入口 `ChatIntentRouter`、两阶段选域 `DomainRouter`、规则快路径 `RulePlanner` 原先各自维护的词表统一为单一来源（资产名词按域定义、域信号词、聊天动作/触发/查询后缀、复合词遮蔽表、规则快路径账号/媒体/写操作拦截词）。`DomainRouter` 打分口径保持 v1.14 不变（「身份证 / 手机号 / 邮箱」等仅作为聊天层资产名词，不参与选域），三处路由只消费同一份定义，后续加词只需改一处。
- **收紧聊天入口误报（减少双重模型等待）**：`ChatIntentRouter` 判定顺序改为「特殊触发短语 → 短查询后缀 → 资产名词 + 明确动作 → 资产名词 + 弱疑问词（须查询后缀紧邻或带「我的」）」。过宽的「记的 / 记过 / 之前说 / 之前写 / 之前提 / 写过」不再单独触发，改为「我之前记 / 我记过 / 我之前写 / 我之前说 / 我之前提 / 之前记过 / 之前记的 / 之前写过」等带回忆语境的写法；匹配前遮蔽「密码学 / 密码法 / 密码技术 / 密码箱 / 文件系统」与「加密 / 参加 / 加班 / 加油 / 加工 / 加热 / 加速 / 加以」。因此「密码学是什么」「文件加密是什么」「复利是怎么记的」「他之前说今天会下雨」等直接进入自由对话，不再先等一次规划、模型判 unknown 后再等一次自由生成；「文档中台密码」「我的 GitHub 账号是什么」「查一下我的银行卡」「我记过的东西里有没有报销流程」「给加密相册里的照片加旅行标签」等仍按保险箱流程处理。
- **思考期间发送反馈**：聊天页在 `thinking` 时除发送键置灰、附件按钮禁用外，输入框上方显示「回答中，请稍候…发送键暂时不可用」；键盘「发送」动作在思考期间触发时弹出 Toast「回答中，请稍候…」，不再静默丢弃输入。
- **测试与构建**：新增 `VaultLexiconTest` 6 个（每域信号词非空不重复、共享名词去重、触发短语包含记笔记短语、规则字来自统一词表、强动作与疑问词不重叠、遮蔽复合词不触发）与 `ChatIntentRouterTest` +2（知识问题/过宽触发不命中、收紧后真实查询仍命中）；全套 JVM 单测 **373/373** 通过；`assembleRelease` 成功，APK versionCode 37 / versionName 1.19.0（13,898,935 字节，SHA-256 `291c8c12687e84fb6f9d69012aea4f838f5cf415eda678f8a89e038431ff9e57`），权限与签名证书不变（无网络权限）。
- **未做 / 待验证**：超时后 `:llm` 进程仍空跑的「取消中断（B3）」需改 `llmcore` / `llm_bridge.cpp` 并重编 `libvaultllm.so`，按路线图留待原生推理优化版并需真机验证（本轮未动原生）；真机验证上述误报话术直接由大模型回答、原保险箱话术回归与思考期提示。

### 2.26 返回键逐级返回、版本展示、密码错误策略与存储路径（v1.18.0）

本轮按用户要求优化返回键操作、在登录页显示版本、调整主密码连续输错策略，并在设置安全状态显示文件绝对存储路径；不改密文格式、不新增权限与持久化文件、不改 `llmcore`：

- **返回键逐级返回**：`VaultApp` 新增全局 `BackHandler`——处于子页面时按系统返回键沿 `Route.parent()` 返回上一页（文件预览→文件或聊天、条目详情/编辑→列表、播放页→视频列表、笔记编辑→笔记列表、设置子页→设置、各类选择页→聊天主页等）；只有位于主页面（`Route.Home`）再按返回才退出应用。解锁页不拦截返回（按返回直接退出）；UC 批量导入与流式加密（`progressText != null`）进行中屏蔽返回键，避免中途离开；退出播放页时同时复位全屏状态。
- **显示当前版本**：登录解锁页标题下方显示「版本 v1.18.0（36）」；主聊天页顶部副标题追加版本号；设置 → 安全状态新增「当前版本」行（`BuildConfig.VERSION_NAME/VERSION_CODE`）。
- **主密码连续输错新策略**：新增 `core/crypto/UnlockPolicy.kt`（纯 Kotlin：`MAX_FAILED_ATTEMPTS=5`、`LOCKOUT_STEPS_MS=[0,0,30s,60s,120s]`、`lockoutMillisAfter/shouldWipe/remainingAttempts`）；`CryptoConstants` 改为引用该策略；`UnlockResult.WrongPassword(failedAttempts, remainingAttempts)`、`LockedOut(remainingMillis, failedAttempts)` 新增计数，新增 `UnlockResult.Wiped`。第 1 次错误不锁定（提示还可再试 4 次）；第 2/3/4 次错误分别锁 30 秒 / 1 分钟 / 2 分钟（提示连续输错次数与剩余机会）；第 5 次错误调用 `VaultRepository.wipeAllData()` 清空保险箱目录全部密文（主文件与备份、媒体、笔记、文件、索引、审计、聊天记录、AI 自检档案）并 `SettingsStore.clear()` 重置本地偏好，`VaultViewModel` 收到 `Wiped` 后删除本地模型文件、重置 AI 运行档案与缓存、刷新为未初始化状态并提示「连续输错 5 次，已清空全部数据并重置应用，请重新设置主密码」；解锁页按钮下方展示规则与已连续输错次数，成功后计数清零。`VaultStore`/`EncryptedMediaStore` 写入前兜底 `mkdirs()`，重置后首次导入仍可写入。
- **设置显示绝对存储路径**：`VaultRepository.storageRootPath` 暴露 `files/vault` 私有目录绝对路径，经 `VaultUiState.storagePath` 传入设置页；安全状态卡片新增「文件存储路径（绝对路径）」文本块（等宽字体、可长按复制）与说明「仅本应用可访问，磁盘上均为密文」。
- **测试与构建**：新增 `UnlockPolicyTest` 6 个（1 次不锁、2 次 30 秒、3 次 1 分钟、4 次 2 分钟、5 次清空且超限同样清空、常量透传与 0 次不锁）；全套 JVM 单测 **365/365** 通过；`assembleRelease` 成功，APK versionCode 36 / versionName 1.18.0（13,882,547 字节，SHA-256 `291c8c12687e84fb6f9d69012aea4f838f5cf415eda678f8a89e038431ff9e57`），权限与签名证书不变（无网络权限）。
- **未做 / 待验证**：真机验证系统返回键在各页面逐级返回且仅在主页退出、锁定页/主页版本显示、连续输错 2/3/4 次的锁定与提示、第 5 次清空全部数据并重置（含模型文件删除后需重新导入）以及设置页存储路径展示与复制；PDF / 旧版 Office 等原有未支持项不变。

### 2.25 视频索引稳定性修复与主聊天自由对话 / 附件问答（v1.17.0）

本轮按用户反馈与要求修复视频已完成索引偶发丢失，并把主聊天从「只做保险箱操作」扩展为「先判断是否保险箱操作，否则与本地大模型自由对话」，同时支持选用加密相册图片与加密文件提问；不改密文格式、不新增权限与持久化文件、不改 `llmcore`：

- **视频索引偶发丢失修复**：`VaultRepository` 视频索引写入改为同目录原子替换（`Files.move(ATOMIC_MOVE)` → 普通 move → `renameTo`），写 `.tmp` 并 fsync 后替换主文件，成功后保留 `.bak` 备份；`videoIndexIoLock` 串行化所有索引读写；读取时主文件缺失或损坏依次尝试 `.tmp` / `.bak` 并自动回写恢复；`listVideoIndexes` 同时扫描 `.tmp` / `.bak`；`deleteVideoIndexFile` 清理全部临时/备份文件。`VideoIndexManager` 新增 `@Volatile epoch`：`onLocked` 同步清空 `_indexes`、取消任务并递增 epoch，异步收尾发现 epoch 变化或已解锁时不再 `markPaused(publish=false)` 触碰新会话状态；`onUnlocked` / `refreshFromStore` 同样校验 epoch 与锁定状态，避免「锁定后立刻解锁」把已完成索引误判为暂停或清空。
- **自由对话与保险箱操作判定**：新增 `core/ai/chat/ChatIntentRouter.kt`（`isVaultOperation`：特殊短语、密码/账号/卡号/证件号等短后缀查询、保险箱对象 + 动作词命中才视为保险箱操作）；`ChatEngine.ChatTurn` 新增 `unknownIntent`（CLARIFY 且无有效计划或 `Intent.UNKNOWN`）。`ChatViewModel.send` 无附件时：判定为保险箱操作 → 走原 `ActionPlanner / ToolExecutor` 链路（查找 / 新增 / 删除 / 更新与确认卡不变）；模型判为未知意图或非保险箱操作 → 调用 `FreeChatEngine.reply`。
- **自由对话上下文与输出清理**：新增 `core/ai/chat/FreeChat.kt`（`ChatExchange`、`FreeChatLlm`、`FreeChatVision`、`FreeChatPrompts`、`ChatHistoryWindow.recentExchanges`、`FreeChatEngine`）：只把最近 3 轮「用户提问 + 紧随的助手回复」带入提示词（单轮截 120 字，问题截 500 字）；`cleanReply` 去除特殊 token/控制字符、压缩空白与空行、去前缀（助手：/回答：/assistant：/ai：等）、引号，最长 600 字；token 预算按自检档位 HIGH 320 / MEDIUM 256 / LOW 192。
- **加密相册图片与加密文件问答**：`VaultService` 新增 `fileText(id)` 与 `mediaImageBytes(id)`（`RepositoryVaultService` 实现：文件经 `previewFile` 提取正文、图片只允许非视频/非回收站/非备注图并经 `readMediaBytes` 解密到内存）；`ChatViewModel` 新增附件模型 `ChatAttachment`（本地图片 / 加密相册图片 / 加密文件）与 `attachVaultImage` / `attachVaultFile` / `loadVaultImages` / `loadVaultImageThumb` / `loadVaultFiles`。图片附件：非保存问题（`ItemChatIntent.isAddToPersonalInfo` 重写，排除「这张图里加了几个人」等提问）直接走 `FreeChatEngine.answerImage`，问题原样交给本地多模态模型；明确的保存指令仍走原 `ItemExtractor` + 确认卡。文件附件：`FreeChatEngine.answerFile` 用文件名 + 前 1500 字正文 + 用户问题生成提示词；不可读文件提示下载后用其他应用打开。聊天记录新增 `attachmentLabel`（只存来源标签，不落原图）。
- **界面**：`ChatScreen` 的 `+` 菜单新增「从加密相册选择」「从加密文件选择」（保留系统相册/拍照），附件预览条显示缩略图或文件图标、来源位置与移除按钮；新增 `ui/chat/ChatVaultPickerScreens.kt`（加密相册 3 列网格 `ChatVaultImagePickerScreen`、加密文件列表 `ChatVaultFilePickerScreen`）；`VaultApp` 新增 `Route.ChatVaultImages / ChatVaultFiles`；`ChatHistoryScreen` 与用户气泡显示附件来源标签。
- **测试与构建**：`VideoIndexManagerTest` +2、新增 `ChatIntentRouterTest` 4、`FreeChatTest` 8、`ChatEngineTest` 2 项补 `unknownIntent` 断言、`ItemChatIntentTest` +1；全套 JVM 单测 **359/359** 通过；`assembleRelease` 成功，APK versionCode 35 / versionName 1.17.0（13,882,547 字节，SHA-256 `3740fe19fed99a3bf922002acf153dab9909765684162ef6a8d31ca3a8529323`），权限与签名证书不变（无网络权限）。
- **未做 / 待验证**：真机上视频索引在锁定/解锁快速切换、后台被杀等场景是否不再丢失仍待实测；0.8B 模型自由对话的回答质量与耗时、图片（多模态）与文件（1500 字截断）问答效果待实测；加密文件只支持可提取文字的 txt/md/html/docx/xlsx/pptx，PDF/旧版 Office/压缩包仍提示下载后用其他应用打开。

### 2.24 笔记与可读文件的 AI 摘要和自动标签（v1.16.0）

本轮按用户要求为笔记与可读取的文件增加本地 AI 摘要与自动标签，不改密文格式、不新增权限与持久化文件、不改 `llmcore`：

- **生成什么**：`core/ai/AiDocDigest.kt` 用本地模型为笔记和可读取文件（txt / md / html / docx / xlsx / pptx）生成不超过 60 字的摘要与 3~5 个关键词标签（上限 5 个、每个 ≤12 字、去重、过滤纯符号）；提示词固定两行输出（摘要 / 标签），解析宽松兼容加粗、编号、中英文冒号、`#标签` 与回显的「输出：」，无结构化输出时退化为首句摘要 + `#tag`。
- **存在哪里**：`Note` / `NoteMeta` / `FileMeta` 新增 `aiSummary/aiTags/aiSummaryAt/aiModel`（默认值，旧数据兼容），只写入原有加密笔记密文、加密笔记索引与加密文件清单；AI 标签与用户手写标签分开保存，展示/检索时 `allTags` 合并，**不修改用户标签**。
- **怎么用**：笔记编辑页（已有笔记）与文件查看页顶部新增「AI 摘要与标签」卡片（`ui/common/AiDigest.kt`），点「生成 / 重新生成」调用 `VaultViewModel.generateNoteDigest / generateFileDigest`；笔记只对已保存正文生成（有未保存修改时按钮禁用并提示先保存），正文为空不可生成；文件不可查看/提取不到文字时提示不支持；修改笔记正文后旧的摘要与标签自动清空（只改标题或标签则保留）。
- **展示与检索**：笔记列表、文件列表与聊天卡片优先显示「AI 摘要：…」并追加「AI·标签」胶囊；`NoteFulltext` / `FileSearch` 倒排索引纳入摘要与标签（AI 字段为空时文件索引与旧版一致），列表搜索与聊天 `search_notes/search_files` 均可命中，模型视图输出 `summary` 与合并标签；RAG 语料（`KnowledgeCorpus`）在笔记/文件片段前加「摘要：…」并携带自动标签。
- **测试与构建**：新增 `AiDocDigestTest` 6，`NoteCipherTest`/`FileCipherTest`/`NoteFulltextTest`/`FileSearchTest`/`KnowledgeCorpusTest`/`FileToolsTest`/`NoteToolsTest` 各 +1；JVM 单测 **344/344** 通过；`assembleRelease` 成功，APK versionCode 34 / versionName 1.16.0（13,849,783 字节，SHA-256 `1d674110ff4dcacfb62d9fb0d17e707adc04cdf4d877a4bd744906d8fdc6297b`），权限与签名证书不变（无网络权限）。
- **未做 / 待验证**：PDF / 旧版二进制 Office / 压缩包 / apk 等无法提取文字的文件不支持生成；真机上 0.8B 模型的摘要质量、标签相关度与单次生成耗时需实测。

### 2.23 文件全类型查看与下载、视频下载与文件正文 RAG（v1.15.0）

本轮按用户要求补齐三项能力，不改密文格式、不新增权限与持久化文件、不改 `llmcore`：

- **文件类型不限、全部可下载**：导入选择器为 `*/*`（无扩展名 / MIME 白名单），Word、PDF、Excel、txt、html、md、压缩包、apk 等任意文件都能加密保存；每个文件的列表操作框新增「下载到手机」，预览页右上角也有「下载」，经系统「另存为」`CreateDocument` 流式解密写出，不改动原密文。
- **文本类文件直接查看**：新增 `core/file/FilePreview.kt`（纯 Kotlin）判定并提取可读文本——txt / md / 日志 / 代码类（UTF-8 与 UTF-16 BOM、GB18030 回退）、HTML（剥离脚本/样式/标签并解码实体转纯文本）、Word `.docx`、Excel `.xlsx`、PowerPoint `.pptx`（ZipInputStream + DOM 解析 OOXML，不引第三方库、不解压到磁盘）；文本类上限 512 KiB、Office 上限 8 MiB、单条目解压 8 MiB、展示 20,000 字（超长按行截断并提示）。PDF、旧版二进制 `.doc/.xls/.ppt`、压缩包、apk 等提示「下载后用其他应用打开」。新增 `ui/files/FilePreviewScreen.kt` 与 `Route.FilePreview`。
- **视频可下载**：视频播放页顶栏新增下载按钮，流式解密 SYV1 分块密文写入系统媒体库 `Movies/私语`（Android 10+ MediaStore、Android 9 写公共目录并扫描），不产生临时明文文件；Android 9 沿用既有存储权限申请。
- **基于文件的 AI RAG 问答**：可读取文本的文件（txt / md / html / docx / xlsx / pptx，≤ 8 MiB）的内容经 `VaultRepository.fileTextsForRag()` 解密提取并内存缓存（`DomainMemory` 的 `files` 域，锁定清空），进入 `KnowledgeCorpus.fileDocs` 按 240 字 / 重叠 40 字 / 每文件最多 4,000 字、16 块切分；`ask_vault` 可检索文件正文并回答，来源卡片列出文件，点击直接打开文件查看页。二进制、PDF、旧版 Office 等仍只按文件名/文件夹/类型参与检索。
- **测试与构建**：`FilePreviewTest` 9、`KnowledgeCorpusTest` +2、`RagToolsTest` +1（无命中提示文案改为「文件内容」）；JVM 单测 **331/331** 通过；`assembleRelease` 成功，APK versionCode 33 / versionName 1.15.0（13,817,011 字节，SHA-256 `98ac9cab90f65d3bd585ce4333eaaade6123d43187495670565afdb62104a855`），权限与签名证书不变（无网络权限）。
- **未做 / 待验证**：旧版二进制 Office（`.doc/.xls/.ppt`）与 PDF 暂不支持内置提取文字；真机上 Office 大文件解密提取耗时、0.8B 模型对文件正文作答的质量需实测。

### 2.22 视频描述完整性与文件导入空间误判修复（v1.14.1）

本轮修复两处用户反馈问题，不改动加密格式、权限与 `llmcore`：① 视频 AI 分析的画面描述被截成半句；② 首次导入加密文件提示“手机剩余空间不足”。

- **视频描述完整性**：`VideoSegmentPrompts.INSTRUCTION` 由“不超过 30 字”改为要求客观完整、通顺完整句子、说清场景主体数量、列举物品写全不省略、不超过 60 字；`VideoSegmentParser.MAX_DESC` 30 → 80，`cleanDesc` 超长时 `cutDesc` 优先在完整句末截断、其次在分句处截断加 `…`，并清理结尾悬空的 `、，,；;：:`，`MAX_DESC` 内不再硬切半句；`VideoIndexer.DEFAULT_MAX_TOKENS` 96 → 160、`DEFAULT_TIMEOUT_MS` 60s → 90s（60 字描述 + JSON 结构 + 标签约 90~110 token）；`PROMPT_VERSION` 1 → 2，旧索引视为过期：`VideoIndexManager.onUnlocked` 在自动索引开关开启且档位 HIGH/MEDIUM 时对已完成但过期的索引后台 `restart=true` 重建，否则保留旧索引并由视频 AI 分析弹窗提示「画面描述规则已更新，点重新分析」。
- **首次加密文件空间误判**：根因是 `vault/files` 目录在首次导入前未创建，`File.usableSpace` 对不存在的目录返回 0，旧预检 `filesDir.usableSpace < declaredSize + 32MiB` 把可用空间误判为 0，导致内部存储还有 46 GB 也提示空间不足（与内存无关，AI 自检看到的 2 GB 是 RAM）。新增 `core/file/FileSpace.kt`：`ensureDir` 先创建目录，`usableSpace` 逐级回退到已存在上级目录，全部测不到时返回 0；`hasEnoughSpace` 在空间未知时跳过预检、交给实际写入兜底；写入异常含 `ENOSPC` / `No space left` 时归入空间不足计数，其余才是读取/写入失败。
- **测试与构建**：`VideoIndexModelsTest` +2（44 字完整药名列举原样保留、悬空顿号清理与超长按句截断；截断断言改为 ≤ `MAX_DESC` 且以省略号结尾并清理分隔符）、`VideoIndexerTest` 续跑/过期用例改用 `PROMPT_VERSION` 常量、`VideoIndexManagerTest` +2（过期完成索引自动重建；关闭自动索引时保留旧索引、手动重新分析后按新规则重建）、新增 `FileSpaceTest`（3 个：不存在嵌套目录先建再测不再误判、空间未知不拦路、ENOSPC 异常链归类）；JVM 单测 **319/319** 通过；`assembleRelease` 成功，APK versionCode 32 / versionName 1.14.1（13,751,475 字节，SHA-256 `127474941a387cea839a476c425404d687794461d255ef94676e0854dc15cf3d`），权限清单与签名证书不变。
- **未做 / 待验证**：0.8B 模型在 60 字完整描述提示词下的真实输出质量与耗时需真机验证（解析与截断逻辑已由单测覆盖）。

### 2.21 两阶段域路由与低风险免确认（v1.14.0）

本轮完成 P2 体验与稳定两项：① 工具路由两阶段化（先选域、再在域内 1~4 个工具里生成指令），降低 0.8B 小模型面对 12 个工具选错的概率并缩短提示词；② 低风险写操作免确认（设置页开关，默认关闭）。不新增存储文件、不新增权限、不改 llmcore / SYV1 / 备份格式。

- **第一阶段：规则选域**（`core/ai/action/DomainRouter.kt`）：词典按 `ToolDomain` 分组（ACCOUNT / MEDIA / NOTE / FILE / RAG），词条按字数计分（“笔记里”3 分压过“笔记”2 分；英文词按小写包含匹配）；唯一最高分才路由，无信号或并列第一返回 null。只做零成本规则判断，不额外调用模型做域分类（避免多一次推理耗时与新的误判点）。
- **第二阶段：域内短提示词**（`ActionPrompts`）：`buildToolGuide(registry, domain)` 只列该域 `plannerVisible` 工具与该域那一条规则；`examplesFor(domain, count)` 只取该域示例并保留原编号（示例 1~7 编号不变），再补通用 unknown 示例（ACCOUNT 示例1+7、MEDIA 示例2/6+7、NOTE 示例3+7、RAG 示例4+7、FILE 示例5+7，按 `fewShotCount` 截取）；`buildDomainUserPrompt` 拼出域内提示词，抬头注明“用户的话属于「照片/视频」类，只从下面工具里选一个”。
- **Planner 流程**（`ActionPlanner`）：预算不可用 → 规则兜底 → `RulePlanner` 账号快路径 → 两阶段路由（HIGH/MEDIUM 档且规则命中唯一域）→ 域内提示词；否则走单阶段全量提示词（LOW 档“退化为单阶段短表”、规则不确定的输入）。域内解析失败时改用单阶段全量提示词重试一次（`buildRetryPrompt`，带上次输出与错误原因），最坏调用次数与旧版一致（HIGH 2 次 / LOW 1 次）；域内返回 unknown 或低置信度按原逻辑追问，不再二次调用。
- **风险分级**（`ToolModels`）：`ToolRisk { LOW, MEDIUM, HIGH }`，`ToolSpec.risk` 默认 `readOnly ? LOW : HIGH`（未标注的写工具保守为 HIGH）。标注：LOW = `update_tags` / `add_to_album` / `rename_file`；MEDIUM = `create_note` / `update_note` / `move_file`；HIGH = `delete_note` / `delete_file` / `trash_media` / `create_account`。
- **低风险免确认**（`ToolExecutor` + `SettingsStore` + 设置页）：`SettingsStore.aiLowRiskAutoConfirm`（key `ai_low_risk_auto_confirm`，默认 false）；`AppContainer` 注入 `ToolExecutor(autoApproveLowRisk = { settings.aiLowRiskAutoConfirm })`，每次调用实时读取；仅当 `!readOnly && needConfirm && risk == LOW && 开关打开` 时跳过确认卡，经与直接调用相同的参数校验后 `spec.execute`，摘要与目标同确认卡一致，审计 `action = auto_approve`、`actor = AI`、`result = ok / error:<原因>`、`confirmationId = null`；聊天回复以「已免确认直接执行（低风险）：…」开头并展示 WriteDone 结果卡。MEDIUM / HIGH 风险写操作、只读工具、开关关闭时行为与旧版一致。设置页新增「AI 写操作确认」卡片与「低风险写操作不再确认」开关（说明仅打标签 / 加相册 / 改名生效，删除、新建 / 修改笔记、移动文件、新增个人信息仍需确认，默认关闭）。
- **测试与构建**：新增 `DomainRouterTest`（4 项：各域话术、长短语优先、并列 / 无关返回 null、英文忽略大小写）、`ActionPlannerRoutingTest`（12 项：MEDIA / RAG 域内提示词只含本域工具规则示例、歧义单阶段一次调用、LOW 档跳过路由、五域提示词更短且工具更少、域内解析失败全量重试、两次失败兜底、unknown 追问不再调用、超时兜底、示例按域裁剪保留编号、输入清洗）、`RouteBenchmarkTest`（14 条标注话术：单阶段 vs 两阶段——候选工具 12 → 平均 3.3、平均提示词 1732 → 646 字符、每句 1 次模型调用、路由召回 14/14；按显式假设的误选模型估算准确率 0.43 → 0.82）；`ToolExecutorTest` +5（默认关闭仍弹确认卡、LOW 三工具直接执行与审计、MEDIUM / HIGH 仍确认、开关实时读取、执行异常审计 error）、`ChatEngineTest` +2（免确认直接执行并审计 auto_approve、create_note 仍确认）、`ToolRegistryTest` +1（LOW 白名单与默认 HIGH）、`ActionPlannerBudgetTest` 更新 HIGH 域内提示词与歧义全量断言；JVM 单测 **312/312** 通过；`assembleRelease` 成功，APK versionCode 31 / versionName 1.14.0（13,751,475 字节，SHA-256 `17501bf18bc8a3ccb25c4a8ff04c291b5a1741706ce694d7edecfae9e3eb85b9`），权限清单无新增，签名证书同前。
- **未做 / 下一版**：本版未真机验证 0.8B 模型在域内短提示词下的实际选对率与耗时（路由召回 / 提示词缩减 / 降级路径已由单测与模拟对比覆盖）；聊天历史结果卡片引用恢复（原“顺带”项）未做，留待后续打磨。

### 2.20 本地 RAG（v1.13.0）

本轮把「本地 RAG」做成一个只读工具：用户直接用自然语言问“我之前记过的内容”，由**纯 Kotlin 混合检索**召回片段，再交给本地 0.8B 模型基于片段回答并附来源卡片。不新增资产域、不新增持久化文件、不新增权限、不修改 llmcore；所有资料只在内存中临时组织，不落盘、锁定即释放。

- **语料组装**（`core/rag/KnowledgeDoc.kt`）：`KnowledgeKind { NOTE, FILE, ACCOUNT, MEDIA }` 与 `KnowledgeDoc(id, kind, refId, title, text, tags, updatedAt, folder, chunkIndex)`；`KnowledgeCorpus.build(items, notes, files, media, videoIndexes)` 逐类过滤回收站（以及备注图、SECURE_NOTE）后组装。笔记按 240 字切块、重叠 40 字，最多 8 块（窗口在换行 / 句号 / 分号 / 逗号处尽量断开，单篇最多 2000 字进入语料）；文件只索引文件名 + 虚拟文件夹 + 类型标签（不读取密文内容）；账号只索引非敏感字段（类型、用户名、网址、备注、开户行、支行、持卡人、姓名、归属、OTP 发行方与账户、非 SECRET 自定义字段、卡号后四位），**密码 / 完整卡号 / 证件号 / OTP 密钥 / SECRET 字段绝不进入语料**；媒体索引名称 / 相册 / AI 描述 / 类别 / 标签 / 视频片段文本（每帧描述最多 60 字、最多 20 段、总长 1200 字）。
- **混合检索 R1**（`core/rag/LocalRag.kt`）：不联网、不调用模型、无 Android 依赖。分词沿用笔记域口径（中文单字 + 相邻双字、英文 / 数字小写单词；查询含双字 / 单词时只用权重 2 词元匹配）；三路信号 = BM25（正文 tf 饱和 + 长度归一，k1=1.2 / b=0.75；标题命中权重 ×2、标签命中 ×0.6；同一查询词元最多按 2 次计权）+ 字符 bigram Dice（去掉空白与标点后的相邻字符对；Dice ≥ 0.30 的文档即使 BM25 未命中也会进入候选，对错别字 / 词序变化更宽容）+ 查询覆盖度；最终分 `0.65 × 归一化 BM25 + 0.25 × 字符 Dice + 0.10 × 覆盖度`；排序分数降序 → updatedAt 降序 → doc.id 升序；同一 refId 最多 2 个片段，片段摘录用 `NoteFulltext.snippet`（100 字）。
- **回答生成**（`core/rag/RagPrompts.kt`）：`RagAnswerer` 为可注入的生成入口（测试替换 fake；生产在 `AppContainer` 中调用 `localLlm.generateText`）。提示词只含规则 + 最多 5 条片段（每条标题 24 字、片段 110 字，总量 ≤1400 字）+ 问题，规则要求“只根据下面资料用中文回答，不超过 60 字；资料里没有就回答资料里没有提到；不要编造，不要输出资料编号”。生成 token 上限 = 当前预算 `maxTokens + 32` 并夹在 64~160（HIGH 128 / MEDIUM 112 / LOW 96）；模型抛错 / 不可用 / 输出为空时降级为摘录式回答 `根据资料：…`；`cleanAnswer` 去掉代码围栏与“回答：/答:/答案:/output:”前缀、控制字符并压缩空白，截断到 200 字。
- **工具链**：`VaultService` 新增 `knowledgeDocs(): List<KnowledgeDoc>`（默认空实现）与 `RagSource(kind, refId, title, snippet, folder, updatedAt)`；`RepositoryVaultService` 用现有仓储方法取有效笔记（`noteMetas` → `noteByIds`）、文件（`fileMetas`）、账号（`items`）、媒体（`searchableMedia().filterNot { isTrashed }`）及视频片段索引，再调用 `KnowledgeCorpus.build`。`ToolRegistry` 新增 `TOOL_ASK_VAULT = "ask_vault"`、`normalizeAskVaultArgs`（question 去空白 ≤120 字、limit 1~10 默认 5）、`RAG` 域只读 `ToolSpec`（`question` / `limit`，`plannerVisible`，`needConfirm=false`）、`executeAskVault`：无资料 / 无命中时直接给中文提示且不调用模型，`modelView` 只含 tool / found / answered / sources(kind,title)，不回传片段正文；`ToolRegistry.createDefault(ragAnswerer)` 支持注入回答器（默认 null → 摘录模式）。`ResultCardData` 新增 `Rag(answer, sources)`。
- **提示词与规划**：`ActionPrompts` 新增规则“问‘我之前记过/写过什么、笔记或资料里怎么说’用 ask_vault，question 写核心问题（去掉‘我之前记的’等词）”；`FEW_SHOT_EXAMPLES` 调整为 7 条：账号、照片、记笔记、**问资料（示例 4：`我之前记的报销流程是什么 → ask_vault|question=报销流程`）**、找文件（顺延到示例 5）、加标签、unknown；HIGH 仍取前 4 条（含问资料与记笔记）、MEDIUM 前 2 条、LOW 前 1 条，`ActionPlannerBudgetTest` 断言保持通过；`ActionModels.Intent` 新增 `ASK_VAULT`；`ActionPlanner` 未知工具与低置信度追问补充“问资料”话术；`RulePlanner` 不接管问资料请求。
- **UI**：`ChatScreen` 新增 `RagCard`（“根据资料回答” + 回答文本 + 来源列表）与 `RagSourceRow`：来源按类型显示标签与片段，笔记点击打开笔记编辑页、文件跳到所在文件夹、账号打开条目详情、媒体仅展示；欢迎语补充“根据你记过的资料回答问题”；`AppContainer` 把 `aiRuntime` 前移并注入 `ragAnswerer`。
- **测试与构建**：新增 `core/rag/LocalRagTest.kt`（13 项：中英数混合分词与标点忽略、字符 bigram、中文关键词排序与片段、标题命中优于正文、标签命中召回、英文大小写不敏感与半词不命中、字符通道召回换位拼写、无关查询不召回、单字退回 unigram、每对象片段上限与 limit 夹取、同分排序、空输入与超长查询、空正文仅标题召回）、`KnowledgeCorpusTest.kt`（8 项：长笔记分块与重叠、句边界断开、空正文与无标题、文件类型/文件夹与根目录、账号敏感字段绝不进入语料、各类型标题回退与安全笔记跳过、媒体描述/标签/视频片段文本、回收站/备注图跳过与超长截断）、`RagPromptsTest.kt`（5 项：提示词规则与最多 5 条资料、单条资料截断、摘录降级、`cleanAnswer` 前缀/围栏/控制符/截断、问题清洗）、`core/ai/tools/RagToolsTest.kt`（8 项：回答与卡片/提示词/modelView、来源去重与多类型、回答器异常或空白降级、无命中与空语料不调模型、全部非法参数不触碰存储、limit 与默认 5、紧凑指令解析/路径样值拒绝/规划器只读执行、spec 指南与 7 条示例裁剪）；`FakeVaultService` 新增 `knowledgeDocs` 语料与调用计数；`ToolRegistryTest` 更新为 15 个工具全集 / 12 个 `plannerVisible` 并断言 RAG 域属性；JVM 单测 **286/286** 通过；`assembleRelease` 成功，APK 为 versionCode 30 / versionName 1.13.0（13,735,095 字节，SHA-256 `ab26fb9c3f2b6c3f9f892a7ab7dfa1b14d1c0177f1f488b342dc07f12b44c1b0`），权限清单无新增（无网络依赖）。
- **未做 / 下一版**：两阶段路由与低风险免确认（v1.14.0，默认关闭）；本轮未真机验证本地 0.8B 模型对 `ask_vault` 的规划与回答质量（需实机测试实际话术与耗时）。

### 2.19 加密文件域（v1.12.0）

本轮按计划交付「文件域」：只做**导入已有文件 + 搜索 / 改名 / 移动 / 删除**（不做在线编辑与新建文档），同时继续验证 spec 驱动工具链——文件域同样只靠「存储 + Service 方法 + 4 个 `ToolSpec`」接入，解析器 / 规划器 / 执行器零改动（仅提示词补规则与 1 条示例）。

- **文件内容加密**（`core/file/FileCrypto.kt`）：复用 `VideoCrypto` 的 SYV1 分块 AES-256-GCM（1 MiB 一块、独立 IV、AAD 绑定 id+salt+块序号），不改格式与代码，仅以 `aadId(fileId) = "file:<fileId>"` 作命名空间——文件密文与视频密文即使 ID 相同也无法互解；支持大文件流式加密（`encryptToFile`）与按需随机读取（`openReader`），内存占用恒定；密文 `vault/files/<id>.enc` 只含头部与分块，看不到原文件名、类型与内容。
- **清单与全文索引**（`core/model/FileDoc.kt`、`core/file/FileCipher.kt`、`core/file/FileSearch.kt`）：`FileEntry / FileMeta(id, name, folder, mime, size, addedAt, updatedAt, deletedAt)`、`FileIndex(files)`、`FileFulltextIndex(version, updatedAt, postings, tokensByFile)`；清单 `vault/files/files-index.enc.json`（AAD `vaultguard:file-index:v1`）是文件名的唯一来源并随备份导出，全文索引 `vault/index/files-fulltext.enc.json`（AAD `vaultguard:file-fulltext:v1`）可随时由清单重建（版本不符或损坏即重建并落盘）；两者密文不可互换，也不与笔记域密文互通。分词复用笔记域 `NoteFulltext.weightedTokens`（中文单字权重 1 + 双字 bigram 权重 2、英文/数字小写单词），索引文本 = 文件名 + 文件夹路径（`/` 视作空格）+ 类型标签（PDF / 文档 / 表格 / 演示文稿 / 文本 / 图片 / 视频 / 音频 / 压缩包 / 安装包 / 代码 / 文件），检索按分数降序、同分按 updatedAt 降序（仓储层）与 fileId 升序；查询含权重 2 词元时只用权重 2 匹配。
- **虚拟文件夹与命名校验**：文件夹只是清单里的字符串路径（`""` 为根目录，多级 `/` 分隔）；`normalizeFolder` 统一斜杠、丢弃空段与 `.`/`..`、清洗非法字符、每段 ≤30 字、最多 5 级、总长 ≤100 字，`根目录/根/root//` 与空串都归一为根目录；`isValidName` 要求非空、≤120 字、不含 `/ \ : * ? " < > |` 与控制字符、非 `.`/`..`；`sanitizeName` 用于导入文件名清洗（压缩空白、非法字符换 `_`、去首尾 `.`/`_`、超长保留短扩展名），空结果用「未命名文件」；导航辅助 `folderLabel / parentFolder / childName / inFolder`。
- **仓储与备份**（`VaultRepository`、`ExportImportService`）：新增 `importFilesFromUris(context, uris, folder, onProgress)`（SAF 多选、不新增权限；逐个显示名清洗 → 大小/剩余空间预检 → 流式加密到 `.tmp` → 原子改名，只复制密文、不删改原文件；单文件上限 2 GiB、剩余空间余量 32 MiB，单个失败不中断，返回 `FileImportOutcome(added, failed, insufficientSpace)`）、`fileMetas / fileTrashMetas / fileMetaByIds / searchFiles / renameFile / moveFile / trashFiles / restoreFiles / purgeTrashedFiles / collectBackupFileData / restoreFileFile`；写顺序为密文 → 清单 → 全文索引，均 `.tmp` + fsync + rename，内存缓存 `fileIndexCache / fileFulltextCache` 在 `DomainMemory` 登记 `"files"`；`emptyTrash()` 一并永久删除回收站文件密文；备份 ZIP 新增 `files/` 目录（原样密文 + `files-index.enc.json` 清单），无文件时仍走旧版单 JSON，`readBackup` 解到临时 `files/` 子目录，导入前清空 `vault/files` 并只恢复白名单文件名（清单或 `<id>.enc`）。
- **AI 工具**（domain=FILE，全部 `plannerVisible=true`）：`search_files`（只读，`query/folder/limit`，query ≤60 字、folder ≤100 字并归一、limit 1~50 默认 20；结果含 `id/name/folder?/type/size/updatedAt`，卡片 `ResultCardData.Files` 展示文件名、类型、大小、所在文件夹）、`rename_file`（写、需确认、可恢复，`fileId/newName`）、`move_file`（写、需确认、可恢复，`fileId/folder`，`根目录` 归一后按 ROOT 语义存入参数并在 `modelView` 回显「根目录」）、`delete_file`（写、需确认、可恢复，`fileIds` ≤50 项，移入回收站）。fileId / fileIds 走 `ID_PATTERN` 白名单与 64 字上限；`rename_file` / `move_file` / `delete_file` 的 `validateArgs` 同时校验 ID 合法性（配合 `ActionPlanParser` 的紧凑指令校验，模型输出非法 ID 或路径样新文件名会在解析阶段被拒）。确认卡只显示文件名、新名字与目标文件夹（不显示内容），`resolveFileTargets` 按 fileId 查文件名、查不到回退 ID；缺失或已回收的文件在确认后回执「没有找到要改名的文件…」并计 `changed=0`；删除回执统计 `trashed / missingIds`。
- **UI**：`ui/files/FilesScreens.kt` 新增 `FilesListScreen`——搜索框（`LaunchedEffect` 调仓储检索，命中点击跳到所在文件夹）、面包屑（根目录 / 各段可点回上层）＋「＋ 导入文件」按钮、子文件夹（含递归文件数）与当前层文件列表、空状态提示；每个文件点开操作框可「改名 / 移动到文件夹 / 移入回收站（二次确认）」；`VaultApp` 新增 `Route.Files`（顶栏返回、设置、锁定，FAB 多选导入 `OpenMultipleDocuments("*/*")`），聊天首屏底部与人工兜底入口新增「文件」chip，`ResultCardData.Files` 渲染为 `FilesCard`（类型 · 大小 · 所在文件夹，点击跳到该文件夹）；`VaultViewModel` 新增 `files / fileTrash / fileFolder` 状态与 `setFileFolder / importFiles / renameFileEntry / moveFileEntry / deleteFileEntry / restoreFile / searchFilesForUi`（锁定时清空）；回收站页新增文件条目（类型、大小、所在文件夹、移入时间、恢复），清空提示与总数包含文件。
- **提示词与兜底**：`ActionPrompts.buildToolGuide` 新增“找文件用 search_files；文件改名用 rename_file，移动到别的文件夹用 move_file；文件卡片里的 ID 可以直接用”，`FEW_SHOT_EXAMPLES` 增至 6 条（新增示例 4：找一下预算表的文件 → `search_files|query=预算`；HIGH 带前 4 条、MEDIUM 2 条、LOW 1 条，预算测试断言不变）；`ActionPlanner` 未知工具追问文案补充“找文件”，`clarifyQuestion` 新增四个文件意图追问；`RulePlanner` 不接管文件请求（“文件 / 文件夹 / 改名 / 移动”不在账号词表，含“删除”等写词时本就不接管）。
- **测试与构建**：新增 `core/file/FileCipherTest.kt`（6 项：清单/全文往返且不含明文、回收站字段、错密钥与篡改失败、清单与全文及笔记索引 AAD 互不可解、空索引）、`core/file/FileCryptoTest.kt`（3 项：SYV1 文件密文往返与随机读、`file:` 命名空间与视频密文互不可解/换密钥/换 ID 均拒、空文件）、`core/file/FileSearchTest.kt`（10 项：文件名校验、导入名清洗、文件夹归一、导航辅助、类型标签、文件名/文件夹/类型检索、打分排序、改名移动清旧词元、回收站移除与恢复、超长查询截断）、`core/ai/tools/FileToolsTest.kt`（16 项：搜索卡片与模型视图、文件夹范围与默认 limit、空结果提示、改名/移动/移入回收站均先确认后执行与确认卡/审计/回执、取消不改动、目标缺失回执、根目录别名、非法参数与不支持参数全部拒绝且不触碰存储、紧凑指令解析与非法路径拒绝、规划器强制确认、spec 指南与提示词规则）；`ToolRegistryTest` 更新为 14 个工具全集与 11 个 `plannerVisible` 工具，并补充文件域 spec 属性断言；`ActionPlanParserTest` 的占位工具改名 `rename_doc` 避免与真实 `rename_file` 重名；`FakeVaultService` 增加文件域内存实现；JVM 单测 **252/252** 通过；`assembleRelease` 成功，APK 为 versionCode 29 / versionName 1.12.0（13,718,707 字节，SHA-256 `e6cfb8d9b4f3905ba5ff16fc7c99257e6751e44d27e0f55fa2ac1b356cb54ee3`），权限清单未新增任何权限（导入只用 SAF，无网络、无数据库依赖）。
- **未做 / 下一版**：本地 RAG 工具化（v1.13.0，R1 纯 Kotlin 本地混合检索）、两阶段路由与低风险免确认（v1.14.0，默认关闭）；本轮未真机验证导入大文件与聊天查文件的端到端交互（需本地模型输出符合的话术）。

### 2.18 笔记域与聊天记笔记（v1.11.0）

本轮是「横向扩展资产域」的第一步：新增第三种加密资产「笔记」，并验证 v1.10.0 spec 驱动工具链的扩展性——**新增资产域 = 新增存储 + Service 方法 + 4 个 `ToolSpec`**，`ActionPlanParser / ActionPlanner / ToolExecutor / ActionPrompts` 均零改动（仅提示词补充规则与 1 条示例）。

- **加密存储**：每条笔记独立密文 `vault/notes/<id>.enc.json`（`NoteCipher.sealNote`，VMK + 独立 IV + AAD `vaultguard:note-doc:v1:<noteId>` 绑定 ID；读取时校验密文内 `id` 与文件名一致）；元数据索引 `vault/notes/notes-index.enc.json`（AAD `vaultguard:note-index:v1`）与中文全文倒排索引 `vault/index/notes-fulltext.enc.json`（AAD `vaultguard:note-fulltext:v1`）分别加密；索引缺失或损坏时可从逐条笔记密文重建（元数据索引重建后落盘，全文索引按版本号 `NoteFulltext.INDEX_VERSION` 自动重建）；所有写入均为同目录 `.tmp` + fsync + rename 原子替换。内存缓存 `noteIndexCache / noteCache / noteFulltextCache` 已在 `DomainMemory` 注册 `"notes"` 域，锁定与导入备份时统一清空。
- **笔记模型与检索**（`core/model/Note.kt`、`core/note/NoteFulltext.kt`）：`Note(id, title, content, tags, createdAt, updatedAt, deletedAt)`；标题空时取正文首行（≤20 字），仍空用「未命名笔记」；正文上限 10000 字、标题 80 字、标签最多 20 个各 20 字；分词为中文单字（权重 1）+ 相邻双字（权重 2）、英文/数字小写单词（≥2 字符权重 2，否则 1），只索引前 4000 字，标题/标签/正文一起入索引；检索 OR 加权打分（命中权重之和降序、同分按更新时间降序），**查询含双字/单词时只用权重 2 词元匹配**，避免单字（如「周」命中「周末」）造成误召回，仅单字查询才退回单字匹配；`snippet` 围绕首个命中截取约 90 字并压缩空白，列表与模型视图只拿摘要片段。回收站里的笔记不入全文索引。
- **AI 工具**（`ToolRegistry.createDefault()`，domain=NOTE，全部 `plannerVisible=true`）：`search_notes`（只读，`query/tag/limit`，返回标题/标签/命中片段/字数/更新时间，模型视图片段 ≤80 字）、`create_note`（写、需确认、reversible，`title/content/tags`，标题与正文不能同时为空，`content` 允许路径样字符、`title` 仍受限，`auditExcludedArgs=content`，确认卡只显示「在「笔记」新建笔记「标题」（约 N 字，标签：…）」）、`update_note`（写、需确认、可恢复，`noteId` 必填，至少改 title/content/tags 之一，标题不可为空白，目标解析显示当前标题，确认卡不显示正文）、`delete_note`（写、需确认、可恢复，`noteIds` 必填 ≤50 项，按 ID 查标题显示，确认后移入回收站）。`create_note/update_note` 的 `modelView` 只回传 ID、标题、字数，不回传正文；所有写工具未确认前不写入，确认一次性消费；删除为软删除（`deletedAt`），可在回收站恢复。
- **仓储与备份**（`VaultRepository`、`ExportImportService`）：`createNote / updateNote / trashNotes / restoreNotes / purgeTrashedNotes / noteMetas / noteTrashMetas / noteByIds / readNoteById / searchNotes`；`emptyTrash()` 同时永久删除回收站笔记密文并清理索引，返回「媒体数 + 笔记数」；备份 `notes/` 目录随 ZIP 导出（无视频且媒体 ≤8 MiB 且无笔记时仍走旧单 JSON，保持兼容），`readBackup` 将 `media/` 与 `notes/` 分别解包到临时子目录，导入时先整体清空 `vault/notes` 再恢复合法密文文件（文件名仅允许 `[A-Za-z0-9._-]{1,96}.enc.json`，非法文件跳过），旧备份（仅 `media/`）仍可导入。
- **UI**：`ui/notes/NotesScreens.kt` 新增 `NotesListScreen`（搜索框走加密全文索引、笔记卡片标题/预览/标签/更新时间/字数、删除二次确认进回收站）与 `NoteEditorScreen`（新建/编辑标题、正文、标签，字数提示，移入回收站二次确认，笔记不存在时给出返回提示）；`VaultApp` 新增 `Notes` / `NoteEditor(id?)` 路由与 FAB；聊天首屏底部入口新增「笔记」，`ResultCardData.Notes` 渲染为 `NotesCard`（标题/片段/标签/更新时间，点击打开笔记编辑页）；欢迎语补充“找笔记、记笔记”；回收站页同时列出笔记（图标、字数、移入时间）并支持恢复，清空提示与数量统计包含笔记。
- **提示词与规则**：`ActionPrompts.buildToolGuide` 补充“找笔记用 search_notes；用户说“记一下/帮我记/记一条笔记”用 create_note，正文保留用户原话”；few-shot 示例增至 5 条（新增“帮我记一条笔记”示例，HIGH 档带前 4 条含该示例，MEDIUM/LOW 仍只带账号/媒体示例，不增加低档延迟）；`ActionPlanParser.parseCompactCandidate` 只跳过以 `{`/`}` 开头的 JSON 行，允许一行式正文含花括号；`ActionPlanner` 未知工具追问与 `clarifyQuestion` 补充笔记类文案；`RulePlanner` 不接管笔记请求（无账号词）。
- **测试与构建**：新增 `core/note/NoteFulltextTest.kt`（10 项）、`core/note/NoteCipherTest.kt`（6 项：密文不含明文、随机 IV、错密钥/错 noteId/篡改失败、索引/全文索引 AAD 隔离、空索引兼容）、`core/ai/tools/NoteToolsTest.kt`（12 项：新建确认后执行且确认卡/审计/模型视图均不含正文、取消不写入、搜索卡片与片段、修改确认与目标标题、找不到笔记不报错、删除进回收站与缺失 ID 提示、参数校验、一行式指令含花括号/标签、正文允许路径样字符而标题不允许、规划器对笔记写工具强制确认）；`ToolRegistryTest` 更新为 10 个工具全集与每工具属性断言；`FakeVaultService` 增加笔记域内存实现；`ActionPlannerTest / ActionPlanParserTest` 的测试假工具改名 `create_memo` 避免与真实工具重名；JVM 单测 **217/217** 通过；`assembleRelease` 成功，APK 为 versionCode 28 / versionName 1.11.0，权限清单未新增权限（无网络、无数据库依赖）。
- **未做 / 下一版**：文件域（v1.12.0：导入已有文件 + 搜索/改名/移动/删除）、本地 RAG 工具化（v1.13.0）、两阶段路由与低风险免确认（v1.14.0，默认关闭）。本轮未在真机验证聊天记笔记端到端交互（需本地模型输出符合的话术）。

### 2.17 工具链 spec 驱动与统一缓存清理（v1.10.0）

本轮是「横向扩展资产域（笔记/文件）+ 纵向深化 AI 能力（本地 RAG）」的前置重构：对外功能不变，内部把 AI 工具链从“每加一个工具改多处”改为完全由 `ToolSpec` 驱动，并修复三处安全/清理隐患。

- **spec 驱动工具链**：`ToolSpec`（`core/ai/tools/ToolModels.kt`）新增 `guide / argMaxLengths / argChoices / argIntRanges / argListItemMax / argListMaxSize / allowPathLikeArgs / requiredArgs / validateArgs / auditExcludedArgs / resolveTargets / confirmSummary`；`ActionPlanParser`、`ActionPrompts`、`ActionPlanner`、`ToolExecutor` 只读取注册表 `ToolRegistry`，不再写死 `search_accounts / search_media / update_tags`。`Intent` 从固定枚举改为「工具名即意图名」的值类（`Intent.ofTool`，保留旧常量与 unknown 兼容）；`ActionArgs` 新增通用 `extra: Map<String, ArgValue>` 与 `withValue/text/items/fieldNames/summary`，新资产域参数可按 `argSchema` 扩展而无需改解析器。
- **安全修复**：`ActionPlanner.decide` 改为必须命中已注册且 `plannerVisible` 的 `ToolSpec`，`needConfirm = !readOnly && spec.needConfirm`；此前写死 `tool != "update_tags"` 会把任何新写工具误判为只读、绕过确认卡的问题彻底消除。`ActionPlanParser` 只允许 `plannerVisible` 工具进入规划阶段（`trash_media / add_to_album / create_account` 及后续仅执行阶段工具模型无法点名）。参数名校验改为 `ToolSpec.argSchema` 白名单 + 敏感名兜底，不再因参数名含 `file` 被拒；普通文本仍拒绝 `content://`、`/storage/` 等路径取值，只有登记在 `allowPathLikeArgs` 的长文本（如笔记正文）可包含路径字符；长文本上限由 `argMaxLengths` 单独配置（普通参数默认 60 字），且正文等参数默认不进入审计摘要。
- **确认卡泛化**：`ToolExecutor.prepareWrite` 改为调用 `spec.resolveTargets(args, service)` 获取受影响对象与展示标签、`spec.confirmSummary(args, targets)` 生成确认卡文案（未配置时回退为按 `mediaIds` 查媒体名与默认文案），确认卡不再只认 `mediaIds`；审计只记 `args.summary(spec.auditExcludedArgs)`（敏感字段与正文不落审计）。
- **统一缓存清理入口**：新增 `core/storage/DomainMemory.kt`（按域登记清理动作、单域失败不影响其他域）；`VaultRepository` 在 `init` 中登记 `vault`（缓存文件、媒体索引、缩略图失败集合）与 `video-index`（视频片段索引内存缓存），`lock()` 与 `importFromUri()` 改为调用 `domainMemory.clearAll()` 一次性清理；后续笔记全文索引、RAG 向量必须在这里登记。
- **测试与构建**：新增 `DomainMemoryTest`（3）、`ToolExecutorTest` 新增 2 项（通用写工具按 spec 生成确认卡目标/摘要、审计不含正文、未登记参数拒绝）、`ActionPlanParserTest` 新增 3 项（新域工具零改动解析、长文本上限与审计排除、非 plannerVisible 工具不可规划）、`ActionPlannerTest` 新增 2 项（新写工具必须确认且自动进入提示词、未暴露工具不执行）；JVM 单测 189/189 通过；`assembleRelease` 成功，APK 为 versionCode 27 / versionName 1.10.0，权限清单未新增权限。

### 2.16 视频 AI 分析结果完整展示（v1.9.10）

- **片段描述不截断**：`VideoSegmentRow` 的每帧画面描述去掉 `maxLines = 2` 与 `TextOverflow.Ellipsis`，模型返回的描述全部展示、自然换行；同一行的标签也取消单行截断，长标签自动换行显示完整。
- **其他结果展示同步放开**：AI 分析弹窗顶部「视频标签」、视频列表卡片「标签：…」、聊天结果卡「命中时间点」的描述与标签均取消行数/省略号限制，避免任何 AI 分析结果被截断。
- **未变更**：解析层仍按提示词约定把单帧 desc 限制在 30 字内、标签最多 4 个；索引结构、加密存储、检索逻辑与权限均无变化。

### 2.15 视频标签自动应用与播放器「查看标签」（v1.9.9）

- **自动应用标签**：视频 AI 索引运行到 `COMPLETED` 后，`VideoIndexManager.process` 自动调用 `applyVideoTags(videoId, videoTagSuggestions)`（生产实现为 `VaultRepository.updateMediaTags`），把片段标签频次聚合出的视频级标签合并写入视频正式 `tags`，不再需要用户点「应用建议标签」确认；写入失败被 `runCatching` 吞掉，不影响索引状态与检索，用户仍可手动修改。`applySuggestions` 保留为手动再写入接口。
- **标签可修改**：视频卡片与 AI 分析弹窗均不再显示「应用建议标签 / 设为视频标签」按钮；视频卡片直接显示已生效标签；`VideoAiAnalysisDialog` 顶部展示当前视频标签并提示可在「播放设置 → 查看标签」修改。
- **播放器设置调整**：`VideoPlayerSettingsDialog` 移除倍速选择（播放页顶栏已有 0.5×～5× 下拉，状态唯一），保留「查看 AI 分析」，新增「查看标签」入口（副标题显示当前标签或「暂无标签」）；新增 `VideoTagsDialog`：标签以可点击删除的 `InputChip` 流式展示，底部 `OutlinedTextField` 输入新标签（点「添加」或键盘完成），保存时把输入框里未提交的标签一并并入，`VaultViewModel.updateVideoTags(entry, tags)` 按新旧差异调用 `updateMediaTags(add/remove)`，支持清空标签。
- **测试与构建**：`VideoIndexManagerTest` 新增 `completedIndexAutoAppliesAggregatedTagsWithoutManualConfirm`；全部 JVM 单测通过；`assembleRelease` 成功，APK 为 versionCode 25 / versionName 1.9.9，权限清单未新增网络权限。

### 2.14 单张照片 AI 分析、上下滑动浏览与播放器内查看视频 AI 分析（v1.9.8）

- **单张照片 AI 分析**：`VaultViewModel.analyzeGalleryImage(entry)` 只识别当前照片（`readMediaBytes → localLlm.describeImage(GALLERY_INSTRUCTION) → AiResultParser.parse → saveMediaAiResult` 覆盖写入，图片字节 `wipe()`）；`MediaViewerScreen` 底部按钮由「左右/上下切换、下载、删除」改为「AI 分析、下载、删除」三个按钮，AI 不可用时按钮显示「AI 不可用」并禁用；未分析时底部显示提示「尚未做 AI 分析，点击下方「AI 分析」可识别画面内容」，分析完成后页面底部的 AI 描述/分类/标签即时刷新。
- **照片上下滑动与相册设置**：照片查看器默认使用 `VerticalPager`（上下滑动），`SettingsStore.photoVerticalSwipe`（SharedPreferences `photo_vertical_swipe`，默认 true）持久化偏好；查看器底部不再有方向切换按钮，改为相册页标题行右侧齿轮按钮打开「相册设置」弹窗，内含「上下滑动切换照片」`Switch`（关闭后 `MediaViewerScreen` 改用 `HorizontalPager`）；条目备注图片查看器（`NoteViewerScreen`）保持原有单列按钮布局不受影响。
- **播放器设置与视频 AI 分析浏览**：`VideoPlayerScreen` 在 `PlayerView` 创建/更新时找到 `exo_settings` 按钮并替换点击监听，点击右下角齿轮打开 `VideoPlayerSettingsDialog`（倍速 chips + 「查看 AI 分析」入口，入口副标题显示索引进度/结果概况）；AI 分析弹窗 `VideoAiAnalysisDialog` 展示：状态与进度「已处理 N/M 帧」、每 60 秒 1 帧与片段/跳过统计、进行中进度条、暂停/继续/重新分析/重试操作、画面关键词（`videoTagSuggestions`）与「设为视频标签」、时间轴卡片列表（时间点、描述、标签、当前播放片段高亮「播放中」与「播放中」标记）；点击卡片调用 `exoPlayer.seekTo(tMs)` 并继续播放，通过 `onMessage` 提示「已跳转到 mm:ss 的画面」；未建立索引时展示说明与「开始 AI 分析」按钮（依据 `aiAvailable` 禁用并提示先完成自检/导入模型）；`VaultApp` 将 `state.videoIndexes[entry.id]` 与 `startVideoIndex/pauseVideoIndex/reindexVideo/applyVideoTagSuggestions` 传给播放页；播放期间每 500ms 读取一次 `exoPlayer.currentPosition` 用于高亮当前片段。
- **约束保持**：未改动 SYV1 分块格式、主密码流程与 `llmcore`，未新增数据库/网络权限/大型依赖；播放器内展示的是既有 60 秒间隔索引的每帧 AI 结果（未改变抽帧间隔）。

### 2.6 明确不做 / 已取消的范围

- **指纹/生物识别解锁**：用户已明确取消（v1.4.0 移除相关代码、依赖、权限与旧密钥）；不要重新引入，除非用户明确要求。
- **网络功能 / 云同步 / 账号体系**：当前无网络权限；`VaultSyncAdapter` 只是预留接口，未实现、未接任何服务。
- **安全笔记入口**：仅保留数据模型兼容旧备份，不在新建/编辑中提供。
- **未实现的功能**：iOS/平板适配、浏览器扩展、键盘自动填充（Autofill Service）、多用户/多保险箱、备份合并/去重、视频流媒体 m3u8/HLS、视频格式转码、相册/视频分享给其他 App、明文导出、忘记主密码找回。
- **删除相册/媒体库原文件**：Android 11+ 必须由系统弹确认框，App 不能静默删除；用户拒绝或系统不支持时仅提示手动处理。

---

## 3. 版本演进（基线记录）

| 版本 | 提交 | 主要内容 |
|---|---|---|
| v1.2.1 | `f4bf680` | 初版：本地加密保险箱、条目类型、加密图片、TOTP、备份 |
| v1.2.2 | `4ec0fee` | 视觉体系：墨蓝 + 暖金 + 宣纸白 |
| v1.3.0 / 3.0MB | `b2edc84` | R8 混淆 + 正式签名 release |
| v1.3.1 | `43fcde7` | 修复编辑页字段被 `remember(item.type)` 缓存导致无法输入 |
| v1.3.2 | `4a31a27` | 主页一键锁定改右下角悬浮按钮 |
| v1.4.0 | `34affd1` | 图片查看页下载到相册 `Pictures/私语`；取消防指纹仅主密码，最短 6 位 |
| v1.5.0 | `a1558e5` | 视频加密（SYV1 分块 AES-256-GCM）+ 应用内安全播放 + 备份兼容视频 + 夸克下载筛选 |
| v1.6.0 | 见 Git 历史 | 密码生成器默认 10 位/6~20；条目图片备注（多选相册/拍照/加密绑定/级联删除/备份/下载）；隐藏动态口令新建入口；本地多模态 AI（Qwen3.5-0.8B，:llm 独立进程）+ 备注图识别 + 相册 AI 分析 + 重复图片检查 |
| v1.7.0–v1.8.1 | 见 Git 历史 | AI 聊天首屏（确认卡/审计/账号卡隐私边界）、UC 视频导入、回收站；聊天图片新增条目与条目编辑页 AI 识别、应用内选图、加密聊天记录、外部界面返回免误锁 |
| v1.9.0–v1.9.6 | 见 Git 历史 | 本地 AI 性能自检与 4 档预算、`RulePlanner` 账号快路径、图片分步识别、倍速/默认缩略图/UC 批量导入、提示词精简与一行式指令、思考气泡计时 |
| v1.9.7–v1.9.10 | 见 Git 历史 | 视频 AI 逐帧索引与片段检索、相册重新 AI 分析、单张照片分析/上下滑动/播放器 AI 分析弹窗、视频标签自动应用与「查看标签」 |
| v1.10.0 | `086d6fc` | 工具链 spec 驱动（ToolSpec 派生白名单/提示词/确认卡/审计）+ `DomainMemory` 统一缓存清理 |
| v1.11.0 | `b6b355c` | 笔记域：逐条密文 + 中文单双字检索 + 笔记 4 工具 + 聊天记笔记 + 回收站/笔记备份 |
| v1.12.0 | `eb5efa0` | 加密文件域：SAF 多选导入、虚拟文件夹、按名/文件夹/类型检索、文件 4 工具、ZIP `files/` 备份 |
| v1.13.0 | `e64be1a` | 本地 RAG：语料内存组装 + BM25/字符 bigram/覆盖度混合检索 + `ask_vault` + 来源卡与摘录降级 |
| v1.14.0 | `f3cf746` | 两阶段域路由（规则选域 + 域内短提示词 + 歧义/LOW 退化 + 全量重试）与低风险免确认（`ToolRisk`，`auto_approve`，默认关闭） |
| v1.14.1 | `c3a315b` | 视频描述完整性（60 字完整句、MAX_DESC 80、maxTokens 160、悬空分隔符清理、PROMPT_VERSION 2 自动/手动重建）与首次加密文件空间误判修复（`FileSpace`：目录先建再测、ENOSPC 归类） |
| v1.15.0 | `e329654` | 文件全类型查看与下载（txt/md/html/docx/xlsx/pptx 内置查看、全部类型可下载）、视频下载到 `Movies/私语`、文件正文进入本地 RAG 语料 |
| v1.16.0 | `715fe30` | 笔记与可读文件（txt/md/html/docx/xlsx/pptx）本地 AI 摘要与自动标签（本地模型、加密保存、列表/聊天展示、进入搜索与 RAG 语料） |
| v1.17.0 | `acd037f` | 视频索引稳定性修复（原子写入+`.bak` 备份恢复+串行锁+锁定/解锁 epoch 防护）；主聊天大模型自由对话（规则判定保险箱操作，否则带前 3 轮对话）；加密相册图片与加密文件问答（`+` 菜单选择、来源标签只存记录） |
| v1.18.0 | `6659820` | 系统返回键逐级返回（主页再退才退出）；登录页/主页/设置显示当前版本；主密码连续输错策略改为 1 次不锁、2 次 30 秒、3 次 1 分钟、4 次 2 分钟、5 次清空数据并初始化应用；设置安全状态显示加密文件绝对存储路径 |
| v1.19.0 | `d3501ff` | 新增 `VaultLexicon` 统一三路由词表；收紧聊天入口误报（复合词遮蔽、弱疑问词规则、带语境的触发短语），知识问题不再误入规划器；思考期间发送 Toast 与输入区提示 |

当前交付物：

- `D:\workbuddy工作区\个人密码保险箱\安装包\私语-v1.19.0-release.apk`（最新正式包，旧版已清理只留最新）
  - 大小 13,898,935 字节（≈13.26 MiB，含 `arm64-v8a/libvaultllm.so` ~9.15 MB）
  - SHA-256 `291c8c12687e84fb6f9d69012aea4f838f5cf415eda678f8a89e038431ff9e57`
  - versionCode 37 / versionName 1.19.0；v2+v3 签名；证书 SHA-256 `fe400d11…d69cc21e`（RSA 4096，正式签名，与历史版本同证书可覆盖升级）
  - 权限：仅 `READ_MEDIA_IMAGES`、`READ_MEDIA_VIDEO`、`READ_EXTERNAL_STORAGE(≤32)`、`WRITE_EXTERNAL_STORAGE(≤28)`、`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`；无网络权限、无 `CAMERA`
- `D:\workbuddy工作区\个人密码保险箱\模型\Qwen3.5-0.8B\`：`Qwen3.5-0.8B-Q4_K_M.gguf`（532,517,120 B，SHA-256 `bd258782…21dc517`）、`mmproj-F16.gguf`（204,987,232 B，SHA-256 `56e4c6cf…a2453`）；需用户复制到手机后于 App 内导入（不随 APK，不参与备份）
- `D:\workbuddy工作区\个人密码保险箱\说明.md` 面向用户（已同步 v1.19.0）
- `VaultGuard\release-mapping\mapping-1.19.0.txt` 本地混淆映射（不入库、勿外传；旧 mapping 已清理）

---

## 4. 当前阶段目标（v1.19.0 已交付 → 下一版待确认）

v1.19.0 已交付「聊天路由误报收紧 + 三路由统一词表 + 思考期发送提示」（单测 373/373，APK 已归档并推送 `origin main`，见 §2.27）；上一版 v1.18.0（返回键逐级返回、版本显示、连续输错新策略、设置显示存储路径）见提交 `6659820`。当前阶段两件事：

1. **真机验证（用户侧）**：
   - 复验 v1.19.0 路由误报：分别发送「密码学是什么」「文件加密是什么」「复利是怎么记的」「他之前说今天会下雨」，应直接由大模型回答（不再先出现「正在理解你的话…」的规划等待）；再发送「文档中台密码」「我的银行卡是什么」「我记过的东西里有没有报销流程」，应仍按保险箱流程返回结果卡/确认卡；
   - 复验 v1.19.0 思考期提示：等待模型回答时，发送键置灰且输入框上方显示「回答中，请稍候…发送键暂时不可用」；此时按键盘「发送」应弹出 Toast「回答中，请稍候…」且输入文字保留；
   - 复验 v1.18.0 返回键：从聊天主页依次进入个人信息/相册/视频/笔记/文件/设置及其子页（文件预览、条目详情、编辑、播放、选择页），按系统返回键应逐级回到上一页，回到主页面后再按返回才退出应用；导入 UC/加密文件等进度中按返回不应离开页面；
   - 复验 v1.18.0 版本与路径：登录解锁页显示「版本 v1.18.0（36）」，主页副标题显示版本，设置 → 安全状态显示「当前版本」与「文件存储路径（绝对路径）」（可长按复制，例如 `/data/user/0/com.vaultguard.app/files/vault`）；
   - **谨慎复验 v1.18.0 密码错误策略（会清空数据，建议先导出备份）**：第 1 次输错不锁定并提示还可尝试 4 次；第 2 次锁 30 秒、第 3 次锁 1 分钟、第 4 次锁 2 分钟；第 5 次清空全部数据并回到首次设置主密码界面（本地模型文件也会被删除，需要重新导入）；成功解锁一次后错误计数应清零；
   - 复验 v1.17.0：视频索引锁定/解锁快速切换与后台切换后不丢失；自由对话带前 3 轮上下文；加密相册图片与加密文件问答；
   - 复验 v1.16.0 摘要标签、v1.15.0 文件查看/下载/RAG、v1.14.1 视频描述与空间检测、v1.14.0 两阶段路由与低风险免确认；旧数据/旧备份覆盖升级后可解锁且数据不缺。
2. **下一版规划**：AI 效率优化与产品扩展路线见 [ROADMAP.md](./ROADMAP.md) 与 [AI_EFFICIENCY.md](./AI_EFFICIENCY.md)，**动手前先与用户确认选哪一项**；质量门禁不变（`testDebugUnitTest` + `assembleRelease`、签名/权限/体积核对、文档同步、提交并推送）。

阶段目标完成标准：真机主流程无阻塞性问题，用户确认可用，文档与代码一致。

---

## 5. 后续阶段候选（详见 ROADMAP.md，尚未排期，动手前先确认）

按价值/成本排序的候选方向（完整说明、验收口径与依赖见 [ROADMAP.md](./ROADMAP.md)）；**每次只选一项**，确认范围与验收口径后再开发：

| 优先级 | 方向 | 目标 | 说明 / 关键工作 |
|---|---|---|---|
| P0 | 真机反馈修复与验证 | v1.19.0 收口 | 优先于任何新功能；先复验 v1.19.0 路由误报与思考期提示，再复验 v1.18.0 返回键/版本/存储路径/密码错误新策略（含第 5 次清空重置）、视频索引、自由对话与图片/文件问答 |
| P0 | 本地 AI 提速（纯 Kotlin） | 高频只读句 0 模型等待、规划更快 | 只读规则直达、域内示例按需裁剪、规划决策 LRU 缓存、自检 v2（预填充/解码分开计时）、重试提示词精简（详见 AI_EFFICIENCY.md A1~A6） |
| P1 | 原生推理优化 | 预填充/超时/线程全面优化 | 遇换行即停、超时真正取消、线程按设备自选、提示词前缀 KV 复用、计时回传；需改 `llmcore`/`llm_bridge.cpp` 并重编 `libvaultllm.so`（B1~B7） |
| P1 | 质量可度量 | 每次改动可回归 | 60~100 条仿真标注集（JVM 语料 + 可选真机「AI 基准」）；追问选项化 |
| P1 | 多轮对话与历史卡片恢复 | 支持「刚才那个 / 第二个」指代；历史消息卡片按引用恢复 | 会话内轻量上下文 + 引用解析；历史只存引用不存敏感内容 |
| P1 | 本地密码健康度 | 提示弱密码/重复密码/长期未改 | 纯本地规则计算，只在本机展示，不改密文格式 |
| P1 | 系统分享入口 | 其他 App 分享文字/图片直接存入保险箱 | `ACTION_SEND` 接收 → 确认卡 → 保存；不新增权限 |
| P2 | 单条安全导出 / 备份增强 / 批量整理 | 分享单条、备份可控可恢复、批量打标签 | 独立口令加密单条；导出导入进度与取消、导入前自动留底；批量操作 UI |
| P2 | 视频语义检索 UI 增强 | RAG 来源可跳到视频时间点 | 复用视频片段索引与 `Route.VideoPlayer(id, startMs)` |
| P3 | 加密文件预览 / 自动填充 / 多设备同步 | 价值高但需单独立项 | 涉及明文缓存风险、系统敏感权限或网络权限变更；旧决策暂不做，用户明确重提再评估 |
| 不做 | 生物识别回归、云同步/云模型、导出明文 | 与红线冲突或用户已取消 | — |

推进原则：

- **安全模型不动摇**：主密码不落盘、不联网、不申请网络权限、密文向下兼容、无明文临时文件；任何新增能力若触碰这些红线，先停下来与用户确认。
- **数据兼容**：`vault.enc.json`、密文媒体、旧备份必须保持可读；新增字段一律带默认值；改动序列化模型必须补旧 JSON 兼容测试。
- **范围克制**：一次只做一件事，不顺手加功能；需求先写进本文件候选表并确认优先级。
- **真实交付**：交付前实际构建并用真机验证；不把“应该能用”当结论；未验证项在交付说明里写明。

---

## 6. 工作方式约定（后续协作按此执行）

1. **先规划、后开发、一次一件事**：任何改动前先对齐目标与范围；按步骤依次推进，不并行夹带无关改动。
2. **改动前先看文档**：产品范围以本文件为准，技术实现以 `ARCHITECTURE.md` 为准；两者与代码冲突时先指出并同步修正。
3. **版本与交付**：正式包统一用 `assembleRelease`（继承 `keystore.properties` 签名）；versionCode 递增、versionName 更新；产物统一放 `D:\workbuddy工作区\个人密码保险箱\安装包\私语-v<版本>-release.apk`，并按用户要求清理旧包与旧映射；交付说明包含版本、体积、SHA-256、修改点、验证结果与未验证项。
4. **密钥纪律**：`keystore.properties`、`keystore/`、`release-mapping/` 绝不入库、不发给他人；README/说明/文档中不写密码明文。提醒用户离线备份签名密钥。
5. **权限纪律**：不新增 `INTERNET`/`ACCESS_NETWORK_STATE` 等网络权限；媒体权限按实际功能最小化；发现合并进来的权限用 `tools:node="remove"` 移除并验证 APK。
6. **测试纪律**：加密/格式/密码工具新增或修改必须有 JVM 单测；修 UI bug 至少跑类型编译与 release 构建；涉及旧数据的改动必须手工核对旧备份/旧库兼容。
7. **Git（每次更新必做）**：**每次更新（代码、资源、文档、配置）完成并验证后，必须立即 `git commit` 并 `git push origin main`，不得把改动只留在本地。** 提交前先 `git status --short` 核对范围，确认 `ARCHITECTURE.md`、`PRODUCT.md`、`README.md` / `说明.md` 已按需同步；提交信息写清类型、变更点与版本（如 `feat: …（v1.5.0）`、`docs: …`）。推送后确认远端 `main` 与本地 HEAD 一致。小步提交，不 force push、不改写历史；绝不把 `keystore.properties`、`keystore/`、`release-mapping/`、APK、`.build-tools/` 推上去；远端 `origin` 为 `https://github.com/zbx44/VaultGuard.git`，凭据沿用本机凭据管理器，缺失时向用户索要 PAT。

---

## 7. 完成定义（Definition of Done）

一项功能/修复算“做完”至少满足：

1. 行为与本文件及 `ARCHITECTURE.md` 描述一致；范围有变化先更新两份文档。
2. `./gradlew testDebugUnitTest` 通过（新增加密/格式逻辑有测试）；`./gradlew assembleRelease` 构建成功、无新增编译警告。
3. 实际检查 APK：签名有效（v2+v3）、权限无网络、体积无明显异常膨胀；确认可覆盖安装上一正式版（同证书、versionCode 递增）。
4. 受影响主流程已在真机（或明确说明未做真机验证并列为待验证项）走通：创建/解锁、条目增删改、图片/视频导入与查看、备份导出/导入、锁库与自动锁定。
5. 旧数据兼容：旧版 `vault.enc.json`、旧 `.vault` 备份可正常解锁/导入。
6. 同步更新 `README.md`、`说明.md`（面向用户）与本文件/`ARCHITECTURE.md`（面向开发），清理临时产物，**提交 Git 并推送到 `origin main`，确认远端与本地 HEAD 一致**。
