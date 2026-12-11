# 更新日志（Changelog）

本文件记录 MiruEX 的所有正式公开发布版本。

## [v1.1.2] - 2026-12-11

聚焦 **架构模块化与空间热路径稳定性加固**、**隐私安全与局域网配置防护强化** 及 **开源许可 / TMDB 归属与品牌合规完善** 的正式维护版本。

### 架构与运行稳定性加固
- **状态管理模块化与 90Hz 热路径零分配优化**
  - 将 `CinemaViewModel` 拆分为独立的状态模型（`CinemaUiState`）、状态归约（`CinemaStateReducers`）、会话缓存（`CinemaSessionCache`）与领域策略（`CinemaDomainPolicies`）模块，降低维护复杂度与重绘耦合。
  - 消除 `SpatialEnvironment3DManager`、输入防漂移与摇杆轴滤波等空间渲染/输入热路径中的逐帧内存分配，进一步稳定 Quest 3 90Hz 帧时表现。
- **媒体源、刮削与播放内核边界加固**
  - 强化 Emby、WebDAV、NFO、STRM、TMDB/AI 刮削、OkHttp 重定向/UA 拦截器、ASS 字幕引擎及容器 VR 元数据检测的异常边界处理，并大幅扩充全模块 JVM 单元测试覆盖率。
  - 收紧 `proguard-rules.pro` 精准保留规则，在 Release 构建自动裁剪调试级 `Log.v/d/i`，并在发布脚本中增加 APK 解压条目级零密钥扫描校验。

### 安全、隐私与合规完善
- **隐私锁与局域网导入安全加固**
  - `PrivacyLockHelper` 升级为 **PBKDF2WithHmacSHA256（100,000 次迭代 + 16 字节随机盐，`v2` 格式）**，同时完整向下兼容历史 `v1` 密码哈希，老用户无缝升级解锁。
  - `LanConfigServer` 对全部 `POST /api/config` 请求统一强制校验会话安全令牌，并在隐私锁未解锁时禁止通过局域网接口覆盖已上锁的媒体源配置。
  - 新增 `network_security_config.xml`，在完整保留局域网/自建 HTTP 媒体源兼容性的同时，强制对 TMDB、火山引擎与 OpenAI 域名的公网通信仅允许 HTTPS；补齐 `android.hardware.microphone` 可选硬件声明。
- **开源许可、TMDB 归属与品牌统一**
  - 新增仓库与 APK 内置第三方开源许可声明（`THIRD_PARTY_NOTICES.md` / `THIRD_PARTY_NOTICES.txt`）与 Meta Spatial SDK 链接例外声明（`LICENSE-EXCEPTION.md`），在设置页内新增隐私说明、TMDB 官方合规归属声明与开源许可摘要。
  - 统一应用内界面、局域网导入页、默认 `User-Agent`、Emby 客户端标识与脱敏诊断日志为 `MiruEX` 品牌标识，更新全套展示截图为原创无版权示例画面。

## [v1.1.1] - 2026-12-10

聚焦 **空间生命周期与播放稳定性**、**安全与隐私锁加固** 及 **Quest 3 90Hz 渲染与大库性能优化** 的全面稳定性维护版本。

### 稳定性与 Bug 修复
- **空间引擎与 OpenXR 生命周期加固**
  - 新增 `MainActivity.onSpatialShutdown()` 幂等清理，修复退出应用时底层 OpenXR / Scene 提前释放导致的原生资源竞争；优化 `onSessionStateChanged()` 会话切换与退出暂停逻辑，杜绝退出或摘下头显后后台继续放音拉流。
  - 强化 `VideoAmbientSurfaceTee` 对 `eglSwapBuffers` / `eglQuerySurface` 失败的自动直出回退，修复切集复用 Tee 时的跨线程状态重置竞态与 `releaseBlocking()` 优先入队清理。
  - 修复退出影院氛围模式回到透视模式后手柄与虚拟手模型未恢复默认环境光导致变暗的问题；修复 `ControllerDriftFilter` 模拟摇杆路径绕过入场防漂移校验的问题，防抖计时全面切换为单调时钟。
- **播放器与 `libass` 字幕引擎稳定性**
  - 修复多 ASS 轨切集时的原生 `AssTrack` 句柄泄漏与 `AssRender` 误释放导致后续字幕失活的问题，并将 `libass` 清理下沉至独立串行后台线程避免主线程抢锁卡顿；修复 `SpatialLibassSubtitleView` 快速卸载重附着时的并发竞态。
  - 收窄外挂字幕自动降级条件，不再因普通视频超时/解码异常误删有效外挂字幕；补齐外挂字幕 `dav://`/`davs://` 与特殊字符 URL 规范化。
  - 修复拖动进度/停止播放取消请求时误驱逐 302 直连缓存的问题；强化跨源重定向同源校验（补齐协议 `scheme` 校验，防止 HTTPS → HTTP 降级泄露鉴权头）。
- **WebDAV / Emby / 刮削与状态并发修复**
  - 修复 `WebDavClient` Digest `stale=true` 潜在死循环与含 Emoji/增补字符路径的百分号解码损坏；修复整盘 `"/"` 刷新跳过子目录的问题。
  - 修复文件名解析器正则回溯风险（ReDoS）与连字符片名（如 `Spider-Man`）被截断的问题；修复 `AiMetadataFallbackClient` 非法地址配置导致整批刮削中断的问题。
  - 为 `EmbyApiClient` 开启 `coerceInputValues = true` 兼容显式 `null` 字段，并在起播与字幕解析中同步适配根路径反代与 URL 参数编码。
  - 修复 `PlayerHudPanel` 拖动进度条期间切换状态导致进度永久冻结的问题；修复 `antiDriftScrollGuard` 悬停重启协程、`CinemaViewModel` 并发起播/切集/跨线程 Repo 池竞态与 `CancellationException` 误吞问题。
- **安全、隐私锁与语音搜索加固**
  - 加固 `LanConfigServer`：移除通配 CORS 并增加跨站请求与一次性会话 Token 校验、捕获浏览器空闲预连接超时防止服务异常退出、保存配置时严格保留 `isLocked` 隐私锁状态并采用原子写入。
  - 补齐 `CinemaViewModel` 各设置/扫库/删服入口的隐私锁门禁；强化 `EncryptedConfigStore` 在 Keystore 瞬时异常下防止覆写清空原有配置；补盲 `LogRedactor` JSON/Token 凭据脱敏并在 Release 禁用 Logcat 调试打印。
  - 修复豆包语音搜索 `AudioRecord` 跨线程并发释放竞态、Fallback 旧 WebSocket 误杀新会话及 GZIP 解压上限防护。

### Quest 3 90Hz 性能与内存优化
- **多面板重组降压**：裁剪空间同步层与 5 块空间面板的高频时钟、语音波形与 VR 立体遥测订阅，大幅降低隐藏面板与播控栏空转重绘；优化非 `libass` 文本字幕为单遍自定义布局并收窄离屏合成层范围。
- **VR180 对焦与 ASS 字幕算法加速**：`StereoDisparityAnalyzer` 引入零分配 2D 积分图（Summed-Area Tables）大幅压缩 GL 线程块匹配计算量，取消拖动对焦强度滑块时的同步 `glReadPixels` 停顿；`EnhancedAssSubtitleParser` 升级为 $O(N \log N)$ 扫描线切片。
- **大库 I/O 与内存治理**：将 WebDAV 播放进度拆分为独立轻量化侧车文件，消除播放心跳重写全库大 JSON 快照的开销；扫库切换为 $O(1)$ 资产索引并移出互斥锁外落盘，为会话缓存增加 LRU 上限保护。

## [v1.1.0] - 2026-12-10

面向 Meta Quest 3 / 3S / Pro / 2（Horizon OS v69+）的重大功能更新，聚焦 **原生字幕与画质引擎**、**VR180 近距自动对焦**、**Quest 3 裸手追踪交互** 与 **冷启动速度优化**。

### 核心更新
- **原生 libass 特效字幕与蓝光位图字幕**
  - 集成原生 `libass` 渲染管线与独立串行后台渲染线程，完整还原复杂 ASS/SSA 特效排版与双语样式。
  - 新增内封 **PGS / VobSub / DVB** 及外挂蓝光 **`.sup`** 位图字幕支持，优化音轨与字幕标签的简体中文本地化展示。
  - 新增字幕缩放、距眼深度与位置实时调节，微曲面/立体播放下边界内收不外溢。
- **10-bit HDR 色调映射与影院画质调控**
  - 支持 10-bit PQ / HLG HDR 自动识别与实时色调映射（亮度、对比度、饱和度等画面调节，切换影片自动重置每片色彩状态）。
  - 强化 EGL 生命周期管理，降低切源与切屏场景下的渲染异常风险。
- **VR180 / 立体近距自动对焦（Realtime Stereo Autofocus）**
  - 新增基于 GPU 宽视角多区视差分析的实时近距自动对焦减压（柔和 / 标准 / 强力三档），针对近景自动单向推远减压、中远景静默归零，有效缓解 VR 近距观看视疲劳（附实时遥测调试浮层开关）。
- **Quest 3 裸手追踪与微手势播控全面适配**
  - 修复手势追踪模式下默认微手势位移导致的瞬移与射线冻结问题，完整打通裸手食指捏合与播控/抽屉面板的交互。
  - 新增**拇指搓食指微手势播控**（左右搓 ±15 秒快退/快进、前后搓 ±5% 音量、拇指轻点播放/暂停，设置中可随时开关）。
  - 新增**手势捏合拖拽虚拟播控摇杆**（空白处短捏显隐播控栏，粘性主轴锁定水平拖进度、垂直调音量，不误触 UI 按钮）。
  - 手势追踪模式自动切换大热区返回/关闭按钮并在左翼导航栏提供快捷返回；新增播放时「自动隐藏手柄模型」开关。
  - 手柄长按摇杆水平微调快进/快退起步提升至 ±15 秒，并对长 VR 视频优化加速手感；支持浏览界面空间环绕与视距拖动。
- **Emby 详情增强、首页冷启动秒开与安全加固**
  - 新增 Emby 多分段影片（`AdditionalParts`）、合集（Collections）与相似推荐展示，采用轻量列表查询并声明 External PGS/SUP 播放配置，修复 WebDAV 缓存重建问题。
  - 新增轻量级**首页退出快照缓存**（按服务器独立原子落盘、剥离 `api_key` 与敏感凭据，隐私锁服务器绝不落盘），冷启动直读秒开首页并零延迟命中本地海报缓存。
  - 强化路径展示脱敏（剥离 URL 凭据与查询参数）、磁盘缓存零 Token 留存与 `EncryptedConfigStore` 原子写入，修复书架与播放态多处并发竞态。

## [v1.0.0] - 2026-12-08

首个公开发布正式版本，面向 Meta Quest 3 / 3S / Pro / 2（Horizon OS v69+）。

### 核心特性
- **原生空间观影界面（Meta Spatial SDK 0.15 + Jetpack Compose）**
  - 中性深烟灰毛玻璃三维微曲面大视口 + 左翼导航栏 + 90Hz 顺滑交互。
  - 一键切换 **MR 透视（Passthrough）**、**影院氛围光（纯不透明零闪烁双层架构）** 与 **纯黑暗场**。
  - 支持长按 Meta 键原生重置视角（`ReferenceSpace.LOCAL`）、手柄侧扳机 90Hz 球面环绕移动银幕（含躺姿看天花板与摇杆调距）及手柄防漂移滤波。
- **全形态播放内核与 ASS 特效字幕（Media3 1.9 + Jellyfin FFmpeg）**
  - 支持 2D 平面/微曲面、3D SBS/TB、VR180 SBS/TB、VR360 单目/立体自动识别、原比例零闪断重塑与手动覆写。
  - 内置 Jellyfin FFmpeg 音频扩展，支持 AC3 / EAC3 / DTS / TrueHD / FLAC 音频解码。
  - 完整支持内封与外挂 **ASS / SSA / SRT / VTT** 字幕（UTF-8 / UTF-16 / GB18030 自动识别、`\an` 对齐、`\pos` 定位、内联样式、距眼景深与倾角实时调节）。
  - 零射线死区紧凑悬浮播控栏 + 独立抽屉，支持摇杆 ±10 秒快进退、1% 精细音量调节、播放队列与剧集自动连播下一集。
- **Emby + WebDAV + 302 STRM 全链路直连**
  - 完整 Emby 客户端：首页「继续观看 / 我的媒体库 / 各库最新」、大库无限分页、库内多视图、随机播放、剧集三视图选集、播放进度双向同步。
  - 标准目录规范 WebDAV 媒体库：支持目录收藏与「整盘设为媒体库」、独立「固定捷径（免扫库免刮削）」、双扩展名 `.strm` 识别与跨源 302/307 安全跳转（自动剥离跨域鉴权头防 CDN 403、HTTP Basic/Digest 401 自动协商、403/410 直链过期自动重取续播）。
  - 三级智能刮削：严格优先本地 `.nfo` / 封面，缺失项按需并发查 TMDB 并永久缓存封面，疑难片名可选接自定义 AI 模型批量兜底与手动 TMDB ID 纠偏。
- **中文语音搜索与零泄露安全架构**
  - 集成火山引擎豆包大模型流式语音搜索，支持 Quest 端麦克风实时中文转写搜片。
  - 支持局域网网页导入配置、Android Keystore AES-256-GCM 全本机加密存储、独立媒体源 PIN 隐私锁与一键导出全链路脱敏诊断日志。
  - 公开发版工程全面安全脱敏：个人编译密钥彻底隔离于 git 忽略的 `local.secrets.properties`，默认构建与公开发布零密钥注入。
