# Quest 3 空间观影客户端（Emby + 302 STRM + WebDAV 智能海报墙）开发方案

> **文档目的**：规划一套适用于 **Meta Quest 3（Horizon OS）** 的原生空间影视客户端，采用“开发者（真机体验与私域验收）+ AI（架构、编码、Mock 联调）”的协作模式，按风险从高到低、闭环最快优先的顺序分阶段推进。  
> **隐私底线**：全流程遵循 **Zero-Leak（零泄露）** 原则——开发与调试全程不接触你的真实 Emby / WebDAV 服务器地址、账号、Token 或片库内容。

---

## 1. 项目边界：做什么 & 刻意不做什么

明确范围是个人 + AI 项目不烂尾的关键。

### 1.1 核心目标（In-Scope）
1. **空间交互体验**：支持 **MR 透视（Passthrough）** 与 **VR 沉浸环境（含影片背景图暗化氛围）** 一键切换；库列表、海报墙、详情页以**三维微微环绕（曲面/弧形多面板）**方式呈现。
2. **Emby 完整元数据客户端**：读取并展示媒体库（Views）、电影/剧集列表、封面（Primary）、背景图（Backdrop）、剧情简介（Overview）、评分/年份/类型、分季/分集（Seasons/Episodes），支持观看进度双向同步。
3. **高可控 302 STRM 播放**：原生支持 Emby STRM 播放、跨协议 HTTP 302/307 重定向跟随、按服务器自定义 `User-Agent` 与请求头、HTTP Range 拖动、直链过期自动重试。
4. **平面 + 最主流 VR 视频播放**：
   - 平面 2D（可调尺寸、距离、平面/微曲面）
   - 平面 3D（左右 SBS / 上下 TB，含半宽与全宽）
   - **VR180**（Equirectangular 180° 左右/上下立体）
   - **VR360**（Equirectangular 360° 单目/上下/左右）
   - 支持文件名自动识别 + 播放内手动一键切换 + 视角居中重置。
5. **Infuse 风格 WebDAV + TMDB / AI 混合刮削**：
   - 支持标准 WebDAV 目录扫描与直接流式播放（含 302 支持）；
   - 遵守 Infuse 风格命名与目录结构（优先读取本地 `.nfo` / `poster` / `fanart`）；
   - 结合 **规则正则 + TMDB API + AI Key 兜底纠偏** 生成完整海报墙并持久化到本地数据库。

### 1.2 刻意不做（Non-Goals，避免深坑）
- ❌ 不做蓝光原盘 **MVC 3D ISO / BD-J 蓝光菜单**（底层复杂度极高，属于 4XVR 级别商业壁垒）。
- ❌ 不做多人联机观影房、社交头像系统。
- ❌ 不依赖 Google Play 服务（GMS），纯离线本地配置运行。
- ❌ **V1 阶段**先不做复杂特效 ASS 字幕的 libass 逐帧光栅渲染（先用 Media3 原生字幕支持 SRT/VTT/内封常规字幕；若 V1 用下来确实刚需复杂特效字幕，再在二期接入 `libmpv` 双内核）。

---

## 2. 隐私与账号安全机制（Zero-Leak 协作协议）

针对“真实 Emby/WebDAV 不能泄露、存在封号风险”的约束，项目从第一天起内置以下安全设计：

1. **开发全过程使用本地 Mock 沙盒**：
   - 我们先用约 150 行 Python（FastAPI/Starlette）写一个本地 **Mock Server**，同时模拟：
     - **Mock Emby 服务**：返回标准结构的 Views、电影/剧集 JSON、本地占位封面/背景图、简介、分集，以及标准 `PlaybackInfo`。
     - **Mock 302 STRM 链路**：模拟“请求 `/stream` → 返回 302 → 跳转二级地址 → 校验 `User-Agent` 是否严格匹配 → 返回支持 `206 Partial Content` 的公开测试视频（如 CC0 版权片 / 公开 VR180 样本）”，并支持开关“模拟 403 直链过期”。
     - **Mock WebDAV 服务**：按 Infuse 规范建立测试目录，混入正常命名与故意难识别的假文件名（仅空文件或几十 KB 占位片），用于验证正则 + TMDB + AI 刮削链路。
   - **结论**：我只需要看你运行本地 Mock 的结果即可完成 95% 开发与回归测试，**永远不需要你的真实服务器信息**。
2. **本地敏感凭据加密存储**：
   - Emby URL/Token、WebDAV 账密、TMDB API Key、AI API Key 全部通过 Android Keystore + `EncryptedSharedPreferences` 保存在 Quest 3 本地，**绝不写进源码、配置文件或 git 仓库**；支持本地局域网扫码/临时网页导入配置（避免在 VR 里用虚拟键盘痛苦输长 Key）。
3. **内置“一键脱敏诊断日志”**：
   - 当你用真机连接自己的真实服务器测试遇到 302 失败或解码报错时，App 内置日志导出器会自动执行正则脱敏：
     - 域名 / IP → `[HOST_A]` / `[CDN_B]`
     - Token / 密码 / Auth Header 值 → `[REDACTED]`
     - 影片名 / 文件路径 → `[ITEM_HASH]`
   - 导出结果仅保留 **HTTP 状态码、重定向跳数、请求头键名（不含敏感值）、视频编码/容器/音轨信息与 Media3 异常栈**，发给我排错时零泄露风险。

---

## 3. 技术栈与架构设计

### 3.1 推荐技术栈（纯原生 Android / Kotlin，对 AI 协作最友好）

| 层次 | 选型 | 理由与版本注意 |
| :--- | :--- | :--- |
| **空间框架** | **Meta Spatial SDK**（Kotlin + OpenXR） | Meta 官方原生 Quest 3 SDK，自带曲面面板 `CylinderShapeOptions`、VR180/360 视频面板 `Equirect180ShapeOptions` / `Equirect360ShapeOptions`、`StereoMode` 与透视切换；纯 Gradle 代码工程，无 Unity 编辑器黑盒操作 |
| **UI 框架** | **Jetpack Compose + Material 3** | 声明式 UI，AI 生成与修改效率极高，可直接渲染到 Meta Spatial SDK 的 3D 空间面板 |
| **构建工具链** | JDK 17 / Kotlin 2.1+ / Gradle 8.x–9.x / `minSdk 29`, `compileSdk 34` | 需 Quest 3 系统 v69+（建议保持最新正式版 Horizon OS） |
| **播放内核** | **AndroidX Media3 (ExoPlayer)** + `org.jellyfin.media3:media3-ffmpeg-decoder` | 直接输出到 Meta Spatial SDK 的 `VideoSurfacePanelRegistration`（硬件合成层 ATW 抗抖动）；FFmpeg 扩展补齐 AC3 / EAC3 / DTS / TrueHD / FLAC 音频解码。<br>**关键注意**：Media3 版本必须与 `jellyfin-media3-ffmpeg-decoder` 的对应大版本严格匹配（如 `1.9.x` 对齐 `1.9.0+1`，开工时锁定最新兼容对） |
| **网络层** | **OkHttp 4/5** + Retrofit / Kotlinx Serialization | 通过 `OkHttpDataSource` 注入 Media3，彻底掌控 **302 跨协议跳转、自定义 UA 透传、Range 请求、超时重试、WebDAV Basic/Digest 鉴权** |
| **本地存储与图片** | **Room (SQLite)** + **Coil 3** | Room 存多源配置、WebDAV 刮削元数据、播放记录；Coil 3 负责封面/背景图内存与磁盘缓存 |
| **外部服务** | TMDB API v3 + OpenAI 兼容格式 AI 接口 | AI 客户端统一走 OpenAI Chat Completions 兼容协议（可自由配置 Base URL、Model、Key，兼容主流大模型服务） |

### 3.2 系统分层架构图

```mermaid
flowchart TD
    subgraph UI["Spatial Presentation Layer（Meta Spatial SDK + Compose）"]
        Env["环境控制：MR 透视 / VR Backdrop 暗场"]
        ArcUI["三维环绕 UI：左侧媒体库 + 中央曲面海报墙 + 右侧详情/分集"]
        VideoPanel["VideoSurfacePanel：Quad / Cylinder / Equirect180 / Equirect360"]
        SubPanel["独立悬浮字幕 Panel（VR 舒适焦距）"]
    end

    subgraph Domain["Unified Domain Layer（统一媒体模型）"]
        Model["MediaSource / MediaItem / Series / Episode / PlaybackSpec"]
        Sync["播放进度管理 & 本地观看历史"]
    end

    subgraph Data["Data & Protocol Layer"]
        Emby["Emby Client（REST API + PlaybackInfo + 进度回传）"]
        WebDAV["WebDAV Client（PROPFIND 限速扫描 + 鉴权）"]
        Scraper["混合刮削管线：本地NFO -> Infuse正则 -> AI兜底 -> TMDB"]
        DB["Room 本地缓存库 & 图片磁盘缓存"]
    end

    subgraph Engine["Media Playback Engine"]
        Redirect["302/UA 策略解析器（支持自定义UA与403过期重取）"]
        Media3["Media3 ExoPlayer + OkHttpDataSource + Jellyfin FFmpeg Audio"]
    end

    ArcUI --> Model
    Model --> Emby
    Model --> WebDAV
    WebDAV --> Scraper
    Scraper --> DB
    Model --> Redirect
    Redirect --> Media3
    Media3 --> VideoPanel
    Media3 --> SubPanel
    Media3 --> Sync
    Sync --> Emby
    Sync --> DB
```

**核心架构亮点：统一媒体抽象层（Unified Domain Layer）**  
Emby 与 WebDAV 刮削产出的结果都映射为同一套 `MediaItem` / `SeriesDetail` / `PlaybackSpec` 数据模型。这样做的好处是：**空间海报墙 UI、详情页、分集页、播放器、字幕控制全部只写一套**，大幅降低维护成本。

---

## 4. 关键模块技术设计细节

### 4.1 空间环绕 UI 布局建议（防眩晕 & 舒适参数起点）
- **方案**：在用户正前方 `2.0m～2.4m` 处构建轻微环绕布局：
  - **主视图**：采用 `CylinderShapeOptions`（参考半径 `3.0m～3.8m`，弧宽 `2.6m～3.2m`，高 `1.4m～1.6m`），呈现自然包裹感而不至于转头累；
  - **或三联弧形 Panel**：左翼小屏（数据源/媒体库切换，偏转约 `20°`）+ 中央主曲面屏（海报墙网格 / 详情页）+ 底部轻量化悬浮控制栏（搜索、透视/VR 切换、设置）。
- **视觉氛围**：
  - **透视模式（MR）**：保留现实环境，弹窗和海报卡片用半透明深色毛玻璃底色，确保文字清晰；
  - **VR 模式**：进入影片详情页时，自动把 Emby/TMDB 的 **Backdrop 背景图**柔和暗化并铺在远景环境层，观影开播后一键压暗背景进入影院沉浸态。

### 4.2 Emby 接入与 302 STRM 播放设计
1. **必备 Emby API 清单**：
   - 登录认证：`POST /Users/AuthenticateByName`（携带标准 `X-Emby-Authorization` 头，支持自定义 Client 名与 Device 名）
   - 媒体库列表：`GET /Users/{userId}/Views`
   - 媒体列表（分页/筛选/搜索）：`GET /Users/{userId}/Items`（请求 `Fields=Overview,PrimaryImageAspectRatio,Genres,ProductionYear,MediaSources,Path`）
   - 剧集分季/分集：`GET /Shows/{seriesId}/Seasons`、`GET /Shows/{seriesId}/Episodes`
   - 图片加载：`/Items/{id}/Images/Primary`、`/Items/{id}/Images/Backdrop`（按面板像素请求 `maxWidth` 省带宽防 OOM）
   - 播放信息：`POST /Items/{id}/PlaybackInfo`（声明高兼容性 `DeviceProfile` 请求 **DirectPlay**，避免触发服务器转码）
   - 进度同步：`POST /Sessions/Playing`、`POST /Sessions/Playing/Progress`（每 10～15 秒心跳）、`POST /Sessions/Playing/Stopped`
2. **302 STRM 核心播放策略**：
   - 请求 `PlaybackInfo` 后优先读取 `MediaSources[0]`：
     - 情况 A：服务端直接透出远程直链（`Path` 为 `http(s)://...`）或提供 `DirectStreamUrl`；
     - 情况 B：服务端配合 302 反代（如 `embyExternalUrl` / `go-emby2openlist` / 公益服），客户端请求 `/Videos/{id}/stream?static=true&MediaSourceId=...&api_key=...`，由反代返回 `302 Found` 指向网盘 CDN。
   - **`CustomOkHttpDataSource` 关键配置**：
     - `followRedirects(true)` + `followSslRedirects(true)`；
     - **自定义 User-Agent 透传拦截器**：支持全局或单服务器配置 UA，确保重定向前后携带一致 UA（满足 115 等网盘校验规则）；
     - **敏感头清理**：跨域 302 跳转时自动剥离 Emby 的 `X-Emby-Token` / `Authorization` 头，避免触发云存储 CDN 拒绝；
     - **直链过期自愈**：监听 Media3 `HttpDataSource.InvalidResponseCodeException`（403 / 410），记录当前播放时间戳 → 重新请求 `PlaybackInfo` 获取新直链 → 自动 `seekTo(lastPosition)` 无感续播。

### 4.3 平面 + 最主流 VR 视频播放矩阵

| 视频类型 | 自动识别文件名正则（示例） | Meta Spatial SDK 形态 | StereoMode |
| :--- | :--- | :--- | :--- |
| 2D 平面电影/剧集 | 默认 | `QuadShapeOptions` 或微弯 `CylinderShapeOptions` | `None` |
| 3D 左右电影 | `3D.SBS` / `HSBS` / `_LR` | `QuadShapeOptions` / `CylinderShapeOptions` | `LeftRight` |
| 3D 上下电影 | `3D.TAB` / `HTAB` / `_OU` / `_TB` | `QuadShapeOptions` / `CylinderShapeOptions` | `UpDown` |
| **VR180 左右** | `180_180x180_3dh` / `_180_SBS` / `VR180` | `Equirect180ShapeOptions` | `LeftRight` |
| **VR180 上下** | `_180_TB` / `_180_OU` | `Equirect180ShapeOptions` | `UpDown` |
| **VR360 单目/立体** | `_360` / `360_TB` / `360_SBS` | `Equirect360ShapeOptions` | `None` / `UpDown` / `LeftRight` |

- **字幕策略**：播放界面的控制条与字幕各自独立渲染为前置透明空间 Panel（位于用户前方约 `1.8m～2.2m`），避免在 VR180/360 球面内贴死导致眼球对焦疲劳；支持读取 Emby 下发的外挂字幕、视频内封软字幕，以及 WebDAV 同目录同名字幕（`.srt` / `.vtt` / `.ass`）。

### 4.4 WebDAV（Infuse 风格）+ TMDB / AI 混合刮削流水线

严格遵守低成本、高准确、防网盘限流原则：

1. **目录扫描层（WebDAV `PROPFIND`）**：
   - 低并发队列（默认并发数 `2`），记录每个目录的 `etag` / `lastModified` / 文件列表哈希，实现**增量扫描**（已刮削目录秒跳过）；
   - 识别 Infuse 常见结构：
     - 电影：`Movie Name (2023).mkv` 或 `Movie Name (2023)/Movie Name (2023).mkv`
     - 剧集：`Show Name/Season 01/Show.Name.S01E01.mkv` 或 `Show Name/S01E01.mkv`
     - 本地伴随文件：同级 `.nfo`（Kodi/Emby XML 格式）、`poster.jpg` / `folder.jpg`、`fanart.jpg` / `backdrop.jpg`、同名字幕文件。
2. **三级解析引擎（按成本从零到低依次兜底）**：
   - **L1 本地优先（0 API 消耗）**：若目录已有合法 `.nfo`（含 `<title>` / `<plot>` / `<tmdbid>`）与本地封面/背景图，直接入库，不再调外部 API。
   - **L2 确定性正则解析 → TMDB API**：剥离分辨率/编码/压制组噪声标签（`2160p`, `HEVC`, `REMUX`, `WEB-DL`, `[字幕组]` 等），提取 `{cleanTitle, year, season, episode}`，直查 TMDB `search/movie` 或 `search/tv`；按年份与名称相似度打分，高置信度直接命中入库。
   - **L3 AI Key 智能兜底（按批合并，省 Token）**：仅当 L2 解析失败、TMDB 无结果、或出现多个同名候选歧义（常见于番剧、中文别名、合集命名）时，把**一批（如 10～20 条）相对路径 + 目录上下文**发给你的 AI Key，要求返回严格 JSON Schema：
     ```json
     [
       {
         "path": "动漫/xxx/[Sub] 某番 - 05 [1080p].mkv",
         "mediaType": "tv",
         "searchTitle": "标准片名",
         "englishTitle": "English Title",
         "year": 2024,
         "season": 1,
         "episode": 5,
         "confidence": 0.92
       }
     ]
     ```
     再拿标准化结果二次查询 TMDB 拉取高清封面、背景图、简介、演职员与分集信息。
3. **手动纠偏**：在影片详情页保留“重新匹配 / 手动输入 TMDB ID”入口，彻底解决极端长尾命名。

---

## 5. 推荐开发顺序（Phase 0 → Phase 6）

> **排序逻辑**：先解决最高风险点（Quest 3 空间环境能否顺利编译运行 + 302 STRM 和 VR180 能否丝滑硬解），再迅速做出 **Emby 完整可用 MVP**，最后叠加 **WebDAV + 智能刮削** 与交互精修。

### Phase 0：开发环境、脚手架与本地 Mock 沙盒（预计 1～2 天）
- **目标**：打通电脑端编译 → `adb install` 到 Quest 3 的完整链路，并搭好零泄露本地测试环境。
- **任务清单**：
  1. 准备本地开发环境（JDK 17、Android SDK 34、Android Studio 或命令行 Gradle、ADB 无线/有线连接 Quest 3）。
  2. 基于 Meta Spatial SDK 官方样板建立纯 Kotlin + Compose 工程骨架，验证空白 APK 能在 Quest 3 启动。
  3. 编写本地 **Python Mock Server**（Mock Emby API + Mock 302/UA 校验流媒体 + Mock WebDAV 目录），准备 2～3 段开源/CC0 短视频（含 1 段 2D H.265、1 段 3D SBS、1 段 VR180 SBS）。
- **验收标准（DoD）**：
  - 一条命令可构建并安装 Debug APK 到 Quest 3；
  - 电脑端 `pytest` / 单元测试能连上本地 Mock Server。

### Phase 1：空间外壳与三维微微环绕 UI 原型（预计 2～3 天）
- **目标**：先戴头显把“看得舒服、点得顺手”定型，避免后期大改布局。
- **任务清单**：
  1. 实现 **MR 透视 / VR 背景暗场**一键切换。
  2. 使用 `CylinderShapeOptions`（或三联弧形 Panel）搭建微微环绕的媒体库导航 + 海报墙网格 + 影片详情页（封面、背景图、简介、分集列表）。
  3. 用 Mock 静态数据填充 50+ 假影片，实测手柄射线点击、摇杆平滑滚动、面板曲率/距离/字号舒适度。
  4. 做一套极简的**局域网配置导入页**（在 Quest 里点“扫码/局域网输入”，直接在电脑或手机浏览器打开局域网临时地址，粘贴填写 Emby/WebDAV/TMDB/AI Key，免去 VR 里打长串密钥的痛苦）。
- **验收标准（DoD）**：
  - 戴 Quest 3 连续浏览 5 分钟不晕、字迹清晰、透视与 VR 切换自然；
  - 能通过局域网网页把 Mock 服务器配置安全写入头显本地加密存储。

### Phase 2：独立播放器内核打通（302 STRM + 2D / 3D / VR180 / VR360）（预计 3～4 天）
- **目标**：独立攻克播放层所有核心硬骨头，确保播得稳、拖得动、VR 画面不畸变。
- **任务清单**：
  1. 集成 **Media3 + `OkHttpDataSource` + `jellyfin-media3-ffmpeg-decoder`**。
  2. 实现 `VideoSurfacePanelRegistration` 动态切换四种形态：`Quad/Cylinder(2D)`、`Stereo(3D SBS/TB)`、`Equirect180(VR180)`、`Equirect360(VR360)`。
  3. 实现播放控制悬浮面板：播放/暂停、进度条拖动、快进/快退、音轨切换、字幕切换、画面尺寸/距离调节、投影模式一键切换、视角重置。
  4. 实测本地 Mock **302 重定向 + UA 严格校验 + Range 拖动 + 403 过期自动重取**。
  5. **你的私域盲测节点**：用内置配置工具填一条你真实的 302 STRM 测试直链（或单视频 URL）验证硬解与拖动，若有问题仅导出脱敏日志排查。
- **验收标准（DoD）**：
  - 2D 4K HEVC、DTS/AC3 音轨、3D SBS、VR180 SBS 均能硬解流畅播放且无音画不同步；
  - 模拟 302 跳转与 UA 校验 100% 通过，拖动进度条无假死。

### Phase 3：Emby 完整业务闭环（🎉 里程碑：MVP 可日常替代使用）（预计 3～4 天）
- **目标**：把 Phase 1 的空间 UI 与 Phase 2 的播放器正式接到 Emby 协议层，达成首个可日常使用的完整版本。
- **任务清单**：
  1. 完成 `EmbyRepository`：多服务器管理、登录、Views 库列表、分页加载、排序/搜索、电影与剧集详情（封面/背景图/简介/演职员/分季分集）。
  2. 接通 `PlaybackInfo`（支持多版本/多码率选择、STRM 直连与 302 跳转、自动读取 Emby 外挂字幕列表）。
  3. 接通观看进度双向同步（首页“继续观看”、已看标记、退出与定时心跳回传）。
  4. 加入多服务器自定义 UA / 自定义请求头配置项与**一键导出脱敏诊断日志**。
- **验收标准（DoD）**：
  - 你的真实 Emby 服务器（仅你私下真机验证）能正常登录、完整展示封面/背景图/简介/分集、流畅播放 302 STRM（含 2D 与 VR 视频）并回传进度。

### Phase 4：WebDAV 接入与 Infuse 风格基础浏览（预计 2～3 天）
- **目标**：先打通 WebDAV 协议、限速扫描、本地 NFO/图片读取与直接流式播放。
- **任务清单**：
  1. 实现 `WebDavRepository`（支持 HTTP/HTTPS、Basic/Digest 认证、`PROPFIND` 解析、中文与特殊字符 URL 编解码、并发限速队列）。
  2. 设计并落地 **Room 数据库**（数据源表、目录指纹表、媒体主表、分集表、播放进度表）。
  3. 支持同级本地 `.nfo`、`poster/folder/fanart` 图片和外挂字幕自动识别，直接对接 Phase 2 播放器（WebDAV 播放同样复用自定义 `OkHttpDataSource` 以兼容网盘 WebDAV 的 302 跳转）。
- **验收标准（DoD）**：
  - 可浏览 WebDAV 目录、直接播放目录内 2D/VR 视频和本地同名字幕；已有 NFO 的目录可直接出海报墙。

### Phase 5：TMDB + AI Key 混合智能刮削引擎（预计 3～4 天）
- **目标**：让无 NFO 的 WebDAV 目录拥有媲美 Infuse 的自动海报墙体验，且成本可控。
- **任务清单**：
  1. 编写 Infuse 风格文件名/目录解析器（先在电脑端用 50+ 复杂中英文/剧集/番剧文件名跑全量单元测试）。
  2. 接入 **TMDB API v3**（电影/剧集搜索、详情、季/集元数据、多语言优先中文 fallback 英文、海报与背景图下载缓存）。
  3. 接入 **AI Key 辅助识别模块**（仅对正则低置信度或 TMDB 未命中项按批请求、结构化 JSON 解析、失败降级回原文件名展示、记录估算 Token 消耗并可配置每日上限）。
  4. 提供后台增量刮削进度条、手动重新刮削与手动指定 TMDB ID 纠偏功能。
- **验收标准（DoD）**：
  - Mock WebDAV（含复杂命名）刮削准确率达标，二次打开冷启动秒出海报墙且不重复消耗 TMDB/AI 配额；
  - 你的真实 WebDAV 目录在 Quest 3 上私下验证通过。

### Phase 6：空间体验精修与按需二期（持续按需）
- **体验打磨**：
  - VR 悬浮字幕条的字体、大小、距眼深度、背景透明度自定义；
  - 剧集自动连播下一集、手势追踪（Hand Tracking）基础操作适配；
  - 大库（数千部）列表虚拟滚动与 Coil 图片内存峰值优化（防止 Quest 3 内存吃紧闪退）。
- **按需二期评估（仅在真实遇到痛点时开启）**：
  - 若你在实际观影中发现大量 **复杂特效 ASS 字幕** 或 Media3 播不动的冷门封装格式，再在 `PlaybackEngine` 接口下新增 **`LibMpvPlayerAdapter`**（复用同一个 `VideoSurfacePanelRegistration` 的 Android `Surface`，实现 Media3 / libmpv 双内核一键切换）。

---

## 6. 建议的工程目录结构

```text
quest-spatial-media/
├── mock-server/                    # 本地 Python Mock 沙盒（不进 APK，专供安全联调）
│   ├── main.py                     # Mock Emby + Mock 302/UA + Mock WebDAV
│   └── fixtures/                   # 脱敏假片库 JSON + 公开 CC0 测试短片
├── app/
│   ├── src/main/java/com/spatialmedia/
│   │   ├── spatial/                # Meta Spatial SDK Activity、Panel 注册、透视/VR 环境控制
│   │   ├── ui/                     # Jetpack Compose 界面（环绕库/海报墙/详情页/播控/配置页）
│   │   ├── domain/                 # 统一媒体模型（MediaItem / Series / PlaybackSpec）
│   │   ├── data/
│   │   │   ├── emby/               # Emby REST API、PlaybackInfo、进度同步
│   │   │   ├── webdav/             # WebDAV PROPFIND、限速扫描、本地 NFO/字幕匹配
│   │   │   ├── scraper/            # Infuse 正则解析 + TMDB Client + AI 兜底解析
│   │   │   ├── db/                 # Room 数据库与 DAO
│   │   │   └── security/           # 加密配置存储、局域网扫码导入、日志脱敏器
│   │   └── player/                 # Media3 封装、CustomOkHttpDataSource(302/UA)、VR 投影切换
│   └── src/test/                   # 电脑端 JVM 单元测试（Emby / 302 / WebDAV / 刮削规则）
└── docs/
    └── development-plan.md         # 本方案文档
```

---

## 7. 风险矩阵与应对预案

| 风险项 | 概率 | 影响 | 预案 |
| :--- | :---: | :---: | :--- |
| **Media3 与 Jellyfin FFmpeg 扩展版本不兼容** | 中 | 高 | Phase 0 开工时先锁死经过验证的稳定版本组合（先跑通一次带 AC3/DTS 的真机测试再固化依赖） |
| **部分网盘 302 链路带特殊风控（UA / Referer / 短效直链）** | 高 | 高 | 数据源配置页暴露单服自定义 `User-Agent` 与额外 Header；捕获 403/410 自动重取直链并续播 |
| **Quest 3 内存限制（大图海报墙 OOM）** | 中 | 中 | Emby/TMDB 图片强制按展示宽度请求缩略图（如 `w342` 封面、`w1280` 背景），Coil 严控内存缓存上限（如 15%～20%） |
| **WebDAV 网盘触发 `PROPFIND` 限流（429）** | 中 | 中 | 扫描器默认限制 2 并发 + 指数退避重试 + 目录级哈希增量缓存 |
| **VR180/360 观看时字幕导致视觉疲劳** | 中 | 中 | 字幕不绑定视频纹理，独立为前置透明 Panel，支持用户自定义距眼深度与垂直高度 |

---

## 8. 准备开工前的自检清单（你随时准备好即可启动）

当你打算正式动手时，只需确认以下 4 件小事，我们就可以直接从 **Phase 0** 起步：
- [ ] Windows 电脑已安装 **Android Studio（含 JDK 17 + Android SDK 34）**，并可正常拉取 Gradle / Maven 依赖；
- [ ] Quest 3 已开启开发者模式，在电脑终端运行 `adb devices` 能看到你的设备；
- [ ] 本地备好 2～3 段无版权敏感内容的测试小视频（或由我脚本用 FFmpeg 自动生成 2D / 3D SBS / VR180 彩色测试片，**甚至不需要找现成片源**）；
- [ ] 决定一个你喜欢的 App 内部代号 / 包名（比如 `com.local.spatialcinema`）。
