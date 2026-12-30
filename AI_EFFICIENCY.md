# 本地 0.8B 模型效率优化方案（基线 v1.14.0）

> 范围：本机离线推理（Qwen3.5-0.8B Q4_K_M + mmproj-F16，`:llm` 独立进程，CPU 推理）在**质量不下降**前提下的耗时优化。
> 依据：对照 v1.14.0 源码（`llm/native/llm_bridge.cpp`、`llmcore/.../{LlmConfig,LlmService,LlmClient}.kt`、`core/ai/{LocalLlm,AiSelfCheck,ItemExtractor,ItemExtraction}.kt`、`core/ai/action/{ActionPlanner,ActionPrompts,DomainRouter,RulePlanner}.kt`、`AppContainer.kt`、`ToolRegistry.executeAskVault`）。
> 说明：文中未实测的耗时为**估算**，动手前后都应以 §5 的评测口径在真机量化（当前无真机自动基准）。

---

## 1. 结论摘要

按「收益 / 风险」排序，优先做 5 件事：

1. **把确定性只读请求挡在模型之外**（规则快路径扩展）：`RulePlanner` 目前只接管账号查询；把「找上周照片」「找 XX 笔记/文件」「我之前记的 XX」等**只读**高频句式用高精度规则直接映射为工具调用，命中时 0 次模型调用（现在是 1~2 次）。需先用标注集验证精确率。
2. **继续压缩预填充**：两阶段路由已把平均提示词从 1732 降到 646 字符，但域内提示词里示例仍占较大比例（RAG/ACCOUNT 这类只有 1 个工具的域其实不需要 few-shot）。按域配置示例数，预计域内提示词再降 20%~40%（估算）。
3. **规划结果 LRU 缓存**：同一句话重复问（「找上周的照片」）直接复用上次决策，0 等待；锁库清空，只缓存决策不缓存结果。
4. **超时/取消真正打断推理 + 收集真实计时**：当前 Kotlin 侧 `withTimeout` 超时后，`:llm` 进程仍在把剩余 token 跑完，且单线程队列会让**下一次请求排队**；native 无计时回传，优化只能靠猜。
5. **原生层两项大头**：规划单行输出**遇换行即停**（加可选 stop 序列）；**提示词前缀 KV 缓存复用**（同一域/同一模板的固定前缀只算一次，命中时预填充预计降 60%~85%，需真机验证）。这两项要改 `llmcore` + `llm_bridge.cpp` 并重编 `libvaultllm.so`。

---

## 2. 现状：一次请求的时间花在哪

### 2.1 规划（纯文本）

| 阶段 | 代码现状 | 耗时判断 | 优化空间 |
|---|---|---|---|
| 模型加载 | `LocalLlm.generateText` 每次都 `client.loadModel`；`LlmService.handleLoad` 比对 `loadedKey`，已加载直接返回（幂等） | 常驻后只有一次 IPC 往返，毫秒级 | 已无明显空间 |
| 规则快路径 | `ActionPlanner.plan` → `RulePlanner.fallback(input)`，只接管账号/密码类只读查询 | 命中时 0 模型调用 | **覆盖太窄**：照片/笔记/文件/RAG 仍走模型 |
| 第一阶段选域 | `DomainRouter.routeByRules(input)`，纯词典计分，无模型 | 微秒级 | 可继续扩充词典/规则直达 |
| 提示词构造 | 域内 `buildDomainUserPrompt`：该域工具 + 该域规则 + 域内示例（HIGH 档 `fewShotCount=4`，实际取该域示例 + unknown）；全量 `buildUserPrompt`：12 个工具 + 5 条规则 + 前 4 条示例 | 14 条基准用例平均 **646 字符**（域内）/ **1732 字符**（全量）；中文按 1 字 ≈ 1 token 量级，即约 400~600 / 1100~1700 token | 域内示例按需裁剪；重试不再背全量示例 |
| 预填充 | `nativeGenerate` 每次 `llama_memory_clear` 清空 KV，把整段 prompt 按 `n_batch=512` 分块重算；`no_perf=true` 无计时 | **通常是最主要耗时**（0.8B CPU 预填充数十~上百 token/s 量级） | **前缀 KV 复用**（最大头）、压缩提示词 |
| 解码 | 采样链 `penalties(64,1.05) → top_k(40) → top_p(0.9) → temp(0.3) → dist`；只在 EOG/`<|im_end|>`/达到 `maxTokens` 时停止；单行指令约 8~15 token | 按历史实测约 6 token/s 量级，正常 1.5~3 秒；跑偏时吃满 96/80/64 token（16 秒级） | 遇换行即停；贪心解码减少格式抖动与重试 |
| 解析失败重试 | `retryWithFullPrompt` 用**全量** `buildRetryPrompt`（含全量工具表与示例 + 上次输出）再调一次 | 最坏 2 次推理，耗时翻倍 | 重试提示词精简；模型质量提升后降低触发率 |
| 超时后的行为 | `ActionPlanner.callLlm` 的 `withTimeout` 只取消协程；native 循环没有取消检查，`:llm` 单线程 `ExecutorService` 会把后续请求排在它后面 | 一次超时可能拖慢下一条消息 | 取消标志 + 独立取消通道 |

**RAG 问句是两次推理**：`ask_vault` 先由规划器生成一行指令（域内提示词），再由 `RagAnswerer` 调 `generateText` 生成回答（提示词 ≤1400 字符，`maxTokens` 为预算 +32 夹在 64~160）。若把「记过/之前写/资料里」类问句用规则直达 `ask_vault`（跳过规划），可整段省掉第一次推理。

### 2.2 图片 / 视频（多模态）

| 场景 | 现状 | 问题 |
|---|---|---|
| 图片新增条目 | `ItemExtractor` 分步：判类型（`CLASSIFY_MAX_TOKENS=12`）→ 按类型提取（320/420 token）→ 账号可疑再补读（`REPAIR_MAX_TOKENS=48`） | 最多 **3 次**多模态推理，每次都要重新解码/预填充整张图（`imageMaxTokens=256`） |
| 单张/批量相册分析 | 每张 1 次 `describeImage`（默认 200 token），逐张串行 | 无并发（有内存与模型串行约束，合理），耗时为张数线性 |
| 视频索引 | 每 60 秒 1 帧，每帧 1 次 `describeImage`；锁库暂停、可续跑 | 单帧可再缩短（见 B6），但触发生效需确认 |

### 2.3 自检与预算的现状

- `LocalLlm.measurePerformance` 的「首 token 延迟」用 7 个字的提示词 + 1 token 生成，测不到真实域内提示词的预填充成本；「生成速度」用数到 20 的提示词、`估算 token / 总耗时（含预填充）`，口径偏保守且混合了两段耗时。
- 预算固定为 HIGH `maxTokens 96 / 超时 25s / 重试 1 / fewShot 4`、MEDIUM `80 / 35s / 1 / 2`、LOW `64 / 50s / 0 / 1`；`LlmConfig(threads=4, nCtx=2048, nBatch=512, imageMaxTokens=256)` 是写死的，**没有按设备大核数量或实测结果调整**。

---

## 3. 优化措施清单

质量红线（所有措施都不得突破）：
- 不换更大的模型、不引入网络/云端、不开思考模式；
- 写操作确认与审计、低风险免确认默认关闭、RAG 敏感字段过滤、密码不进提示词/聊天记录——**一律不动**；
- 模型不可用/超时/解析失败时的规则兜底与摘录降级保留；
- 每次改动都要过 JVM 单测 + 标注集回归（准确率不降、预期耗时下降）。

### 3.1 P0：纯 Kotlin（v1.15.0 候选，低风险）

| 编号 | 措施 | 做法（涉及文件） | 预期收益（估算） | 风险 / 验收 |
|---|---|---|---|---|
| A1 | **确定性只读快路径扩展** | `RulePlanner`（或新增 `IntentFastPath`）：高精度正则直接生成 `ActionPlan`——如「(找|查|看看).*(照片|图片|相册)」→ `search_media`（解析时间词 today/last_week/上月/去年）；「找.*笔记」→ `search_notes`；「找.*文件」→ `search_files`；「我之前(记|写)的...」→ `ask_vault`（抽核心问题）。仅限只读工具，含写词（改/删/加/记一下/移动/重命名）不接管 | 高频只读句 0 次模型调用，端到端从秒级到毫秒级；同时省掉 RAG 的规划推理 | 误判会把用户带去错误的只读结果（可再问一次）；用标注集把精确率门槛定在 ≥98%，拿不准一律交还模型 |
| A2 | **域内示例按需裁剪** | `ActionPrompts.examplesFor` + 按域示例数：ACCOUNT/RAG（各只 1 个工具）0~1 条；NOTE/FILE 1~2 条；MEDIA 保留 2 条（需区分 photo/video/标签）+ unknown 1 条。`fewShotCount` 仍作上限。`ActionPlannerRoutingTest` 同步断言 | 域内提示词再短 20%~40%（RAG 域从 2 条示例降到 0~1 条最明显），预填充随之下降 | 0.8B 依赖示例学参数格式，必须逐域用标注集验证；不达标就保留该域原示例数 |
| A3 | **规划决策 LRU 缓存** | `ActionPlanner` 内 `LinkedHashMap`（容量 32，key = 域内/全量提示词摘要或 `输入+档位+工具表版本`），只缓存 `ActionDecision`（不缓存执行结果、不缓存待确认项）；锁库时清空（或随 `ActionPlanner` 重建）。新增单测：命中不调模型、不同输入不串、锁库清空 | 重复话术 0 等待；对演示/反复问同一句效果明显 | 用户新建/删除了笔记或文件后只读查询仍会重新执行（缓存的是决策，不是结果），无数据陈旧问题 |
| A4 | **自检 v2（真实口径计时）** | `AiSelfCheck`：首 token 延迟改用一段**域内规模**提示词（约 600 字）测「预填充耗时」；速度测「预填充后固定生成 16 token」；分开记录 `promptMs / promptTokens / decodeMs / decodeTokens`（`AiSelfCheckProfile` 新字段全部带默认值，旧档案仍可反序列化；`matches` 逻辑不变）。设置页展示新指标 | 让预算阈值（`maxTokens/timeout/fewShot`）按真实数据校准；优化前后可比 | 旧档案兼容单测；自检耗时略增（+1 次预填充，数秒内） |
| A5 | **重试提示词压缩** | `ActionPrompts.buildRetryPrompt`：重试时只带工具表 + 错误提示 + 上次输出，不再重复示例（或示例减半）。`ActionPlanner` 现有 `retries` 语义不变 | 最坏情况（重试）提示词明显变短，减少二次等待 | 可能降低重试成功率；用标注集对比「原重试 / 精简重试」再决定，必要时只对 LOW/MEDIUM 档精简 |
| A6 | **等待反馈细化** | `ChatViewModel` 思考气泡按阶段切文案（「正在理解…」→ 若 RAG「正在查资料并整理回答…」）；保留已用秒数与 ≥3 秒说明 | 感知耗时下降，不改变实际速度 | UI 文案单测即可 |

### 3.2 P1：改 `llmcore` / 原生桥接（v1.16.0 候选，中风险，需 NDK 重编 + 真机验证）

| 编号 | 措施 | 做法 | 预期收益（估算） | 风险 / 验收 |
|---|---|---|---|---|
| B1 | **提示词前缀 KV 缓存复用**（最大头） | `LlmState` 保存上次 `tokens` 与长度；下次请求 token 化后求最长公共前缀 `k`（设最小复用阈值如 32 token，且至少留 1 个 token 重新前向以产出 logits）；`llama_memory_seq_rm(mem, 0, k?, last)` 只清掉尾部，再从 `k` 继续预填充；不匹配/图片请求后回退为 `llama_memory_clear`。`LlmConfig` 不变，行为对调用方透明 | 同域连续提问时，固定前缀（说明 + 工具表 + 规则 + 示例）占域内提示词约 85%~95%，命中时预填充预计降 60%~85%，整次规划预计快 30%~60% | 需确认 llama.cpp HEAD `a08d6ab` 的 `llama_memory_seq_rm` 语义（保留前缀、KV 位置连续、`n_past=k`）；真机 A/B 对比输出一致性与耗时；保留环境变量/常量开关可一键退回全清 |
| B2 | **停止序列（遇换行即停）** | `MSG_GENERATE`/`LlmClient.generateText` 增加可选参数 `stopAtNewline: Boolean = false`（Bundle 少传即默认 false，旧调用不受影响）；native 在拼接输出时若遇到 `\n` 立即 break。ActionPlanner 调用时开启；RAG 回答、图片描述、条目提取保持可多行 | 规划输出正常情况下 ~10 token 本来就停；跑偏时从 96 token 截到 ~15 token，最坏耗时从 16s 级降到 3s 级 | 单测（fake LLM 无法覆盖 native，需真机验证）；对输出以一行指令为准的场景安全 |
| B3 | **取消/超时真正中断** | `LlmService` 新增 `MSG_CANCEL`（**不经过单线程执行队列**，直接在 `Handler` 里置标志）；native 增加 `std::atomic<bool> g_cancel`，在预填充分块循环与逐 token 循环检查，置位则中止并返回错误/已生成部分；`LlmClient` 在 `withTimeout` 取消时发一次取消。`ActionPlanner` 超时后不再让 `:llm` 空跑 | 消除「一次超时拖慢下一条」的排队；省电省 CPU | 并发安全：取消只对当前正在跑的任务生效（用递增 requestId 避免误杀下一个请求）；新增取消路径单测在 Kotlin 侧，native 需真机 |
| B4 | **线程数按设备自动选择** | 不需要改 native 签名：`LocalLlm` 根据 `/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq` 识别大核数量（夹在 2~6），自检时可对候选值（如 4 vs 大核数）各测一次 16 token 生成取最快，写入 `AiSelfCheckProfile.threads`（带默认值 4），之后 `LlmConfig(threads = profile.threads)` | 若当前 4 线程落在小核或未用满大核，吞吐可提升 10%~40%（估算，视 SoC） | 大核识别失败的机型直接回退 4；自检多花 1~2 秒 |
| B5 | **规划/分类贪心解码** | `LlmConfig` 或每次请求可带 `temperature`（IPC 新可选字段，默认沿用 0.3）；规划一行指令与 `ItemExtractor` 分类用 `temp=0/top_k=1`（直接 argmax，不再 dist 采样），图片描述/RAG 回答保持 0.3 | 结构化输出更稳定、减少格式重试；贪心本身几乎不加速（采样占比小），收益主要在减少重试 | 标注集对比贪心前后选对率；贪心可能对长文本重复，只用于短结构化输出 |
| B6 | **多模态调用降本** | ① `ItemExtractor` 分类阶段用更小视觉输入（如 `imageMaxTokens` 128）或省略分类直接让提取提示词先输出类型；② 账号提取提示词要求同时给出「标题 + 用户名」时不再补读（补读只在两者缺失时触发）；③ 视频索引帧描述用 `imageMaxTokens` 160 + `maxTokens` 128（需评测画面描述质量） | 每张截图最多从 3 次多模态推理降到 1~2 次；视频索引每帧预填充下降（估算 15%~35%） | 视觉 token 减少可能降低小字识别率（密码/卡号关键）；必须用真实截图评测，不达标只保留「去掉不必要补读」这一项 |
| B7 | **原生计时回传** | 打开 `no_perf=false`（或局部 `llama_perf_context`），`nativeGenerate` 后通过新 JNI 方法返回 `promptMs / decodeMs / promptTokens / decodeTokens`，写入自检档案（仅本地保存） | 把 §2 的估算变成真实数据，支撑自检 v2 与预算校准 | 仅调试/自检使用，不影响正常输出；旧方法签名保留 |

### 3.3 P2：实验项（先测后定，不预设结论）

- **KV 缓存量化（q8_0）**：省内存/带宽，但每步反量化有开销，CPU 上收益不确定；
- **`nBatch / n_ubatch` 调大（1024）**：可能加快预填充，也可能增加计算缓冲内存，需真机对比；
- **mmproj 量化（F16 → Q8_0）**：模型体积小 ~100 MB，但视觉编码是计算受限，速度收益可能有限；
- **Q4_0 替代 Q4_K_M**：解码可能更快但质量下降，**不推荐**（不符合质量不降前提）；
- **可折叠的「快捷指令」**：若 A1 的规则直达只读命中率足够高，可在聊天首屏重新提供只读快捷入口（纯 UI，不走模型）。

---

## 4. 不建议做 / 明确边界

- 不引入云端模型、不联网、不新增网络权限；
- 不为了速度降低确认与审计要求（MEDIUM/HIGH 写操作永远人工确认；低风险免确认默认关闭）；
- 不把 RAG 改为「不检索直接让模型答」或「跳过本地模型只用摘录」——摘录降级保留为模型失败时的兜底，不当作常态；
- 不在 native 里做跨请求的投机采样/草稿模型（0.8B 无合适草稿模型，收益不明、复杂度高）；
- 不关闭 `cleanOutput`、参数白名单、敏感字段过滤等安全/健壮性逻辑。

---

## 5. 评测口径（每次优化前后都跑）

1. **JVM 单测**：`testDebugUnitTest` 全绿；`RouteBenchmarkTest` 作为提示词长度的回归锚点（当前：全量 1732 字符、域内 646 字符、平均候选 3.3）。
2. **标注集（建议在 v1.15.0 一起建）**：60~100 条仿真话术（`test` 资源里的 JSON：用户话术、期望工具、期望关键参数、是否为只读），覆盖 5 个域 + 歧义 + 越权写操作。JVM 侧可用于 prompt 断言与规则快路径精确率；真机侧可做「AI 基准」页（可选，结果只存本地），逐条跑真实模型记录：
   - 规划选对率（按工具 + 关键参数）；
   - 重试率、兜底率、追问率；
   - 端到端耗时 p50 / p90；
   - 预填充 / 解码耗时与 token/s（依赖 B7 或 A4）。
3. **通过门槛**：选对率不下降（建议逐域不降 >1 个百分点），p50 耗时下降；任一项不达标就回退该项，不叠加改动。
4. 真机自检仍由用户在「设置 → 本地 AI 性能自检」触发，更新档案后生效。

---

## 6. 里程碑建议与预期

| 版本 | 内容 | 改动面 | 预期（估算，待真机量化） |
|---|---|---|---|
| v1.15.0 | A1 规则直达（只读）+ A2 域内示例裁剪 + A3 决策缓存 + A4 自检 v2 + A5 重试精简（可选）+ 标注集 | 纯 Kotlin，不动 llmcore/native；不改存储/权限 | 高频只读句 0 模型调用；域内提示词再降 20%~40%；重复话术 0 等待；自检能看到真实预填充/解码耗时 |
| v1.16.0 | B2 遇换行即停 + B3 取消中断 + B4 线程自选 + B1 前缀 KV 缓存（可拆两步：先 B2/B3/B4，再 B1）+ B5 贪心 + B7 计时 | `llmcore` + `llm_bridge.cpp` 重编 `libvaultllm.so`（NDK r27c，`bash llm/build-android.sh`）；需真机验证 | 预填充命中前缀时降 60%~85%；超时不再拖慢下一条；线程匹配好时吞吐 +10%~40% |
| v1.17.0 | B6 多模态降本（按评测结果取舍）+ 多轮对话/历史卡片恢复 | 视 B6 结论，可能回到 Kotlin/提示词层 | 截图识别最多 3 次推理 → 1~2 次；聊天体验连续性 |

每版仍按既有交付规则：递增 versionCode、`testDebugUnitTest` + `assembleRelease`、归档 APK 与 mapping、同步 README/PRODUCT/ARCHITECTURE/说明、提交并推送。
