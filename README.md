<div align="center">

<br />

<img src="docs/posters/miruex-logo.png" alt="MiruEX Logo" width="112" />

<h1>MiruEX</h1>

<p><strong>专为 Meta Quest 3 / 3S 打造的原生空间观影客户端</strong></p>

<p>
  Emby &amp; WebDAV 多源合一 &nbsp;·&nbsp; 302 STRM 直连 &nbsp;·&nbsp; 2D / 3D / VR180 / VR360 全形态硬解 &nbsp;·&nbsp; ASS 特效字幕 &nbsp;·&nbsp; 智能刮削与语音搜索
</p>

<p>
  <a href="https://github.com/Duke486/MiruEX/releases/latest"><img src="https://img.shields.io/github/v/release/Duke486/MiruEX?style=flat-square&color=007AFF&label=Release" alt="Latest Release" /></a>
  <img src="https://img.shields.io/badge/Platform-Meta%20Quest%203%20%7C%203S%20%7C%20Pro%20%7C%202-1D1D1F?style=flat-square&logo=meta&logoColor=white" alt="Meta Quest" />
  <img src="https://img.shields.io/badge/Horizon%20OS-v69%2B-2563EB?style=flat-square" alt="Horizon OS v69+" />
  <img src="https://img.shields.io/badge/Kotlin-Meta%20Spatial%20SDK-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin + Meta Spatial SDK" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL%20v3-10B981?style=flat-square&logoColor=white" alt="GNU GPL v3" /></a>
</p>

<p>
  <a href="https://github.com/Duke486/MiruEX/releases/latest"><b>下载最新版本</b></a>
  &nbsp;&nbsp;•&nbsp;&nbsp;
  <a href="#为什么选-miruex">为什么选 MiruEX</a>
  &nbsp;&nbsp;•&nbsp;&nbsp;
  <a href="#界面一览">界面一览</a>
  &nbsp;&nbsp;•&nbsp;&nbsp;
  <a href="#安装方式">安装方式</a>
  &nbsp;&nbsp;•&nbsp;&nbsp;
  <a href="#致谢与许可">致谢与许可</a>
  &nbsp;&nbsp;•&nbsp;&nbsp;
  <a href="https://github.com/Duke486/MiruEX/issues">问题反馈</a>
</p>

</div>

<p align="center">
  <img src="docs/posters/01-hero-poster-wall.jpg" alt="MiruEX 三维微曲面海报墙首页" width="100%" />
</p>

> [!TIP]
> **原生轻量、零云端上传、局域网秒配**：基于 **Meta Spatial SDK 0.15 + Jetpack Compose + Media3 (ExoPlayer) + Jellyfin FFmpeg** 纯原生编写，无 Unity 黑盒体积开销。支持在头显中一键开启**局域网网页导入**，用手机或电脑浏览器直接粘贴 Emby / WebDAV 地址与 TMDB / AI / 豆包语音密钥，全部凭据仅以 Android Keystore AES-256-GCM 加密保存在头显本地。

---

## 为什么选 MiruEX

MiruEX 专为 **Meta Quest 空间观影**深度打磨，覆盖从私域 Emby / 网盘 302 STRM 到 NAS WebDAV 海报墙的完整看片体验：

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>🌌 沉浸式三维微曲面空间界面</h3>
      采用 visionOS 级中性深烟灰毛玻璃视觉与环绕微曲面大视口，支持一键切换 <b>MR 透视</b>、<b>影院氛围光</b>与<b>纯黑暗场</b>；观影时按住手柄侧扳机即可 90Hz 球面环绕移动银幕（支持躺姿看天花板与摇杆调距）。
    </td>
    <td width="50%" valign="top">
      <h3>🎬 全形态硬解与 ASS 特效字幕</h3>
      Media3 硬件解码优先 + Jellyfin FFmpeg 音频扩展（AC3 / EAC3 / DTS / TrueHD / FLAC）；自动识别并零闪断原比例适配 <b>2D 平面/微曲面、3D SBS/TB、VR180、VR360</b>，完整支持内封与外挂 <b>ASS / SSA 定位特效字幕</b>独立悬浮渲染。
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>⚡ 高可控 302 STRM 与网盘直连</h3>
      专为 Emby 302 反代与 WebDAV / OpenList / AList / CD2 <code>.strm</code> 场景打造：跨协议 302/307 跟随、单服自定义 <code>User-Agent</code>、跨域自动剥离鉴权头防 CDN 403、直链 403/410 过期自动重取续播，并具备终链缓存与关键帧秒拖。
    </td>
    <td width="50%" valign="top">
      <h3>🧠 Infuse 级 WebDAV 海报墙与智能刮削</h3>
      支持单目录收藏或一键将整个 WebDAV 设为媒体库，并独立提供不扫库、不刮削的<b>固定捷径</b>；严格优先本地 <code>.nfo</code> 与封面，缺失项并发拉取 TMDB 元数据并永久缓存封面，疑难片名可选接自定义 AI 模型批量兜底与手动指定 TMDB ID 纠偏。
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>🎙️ 中文语音搜索与零死区手柄播控</h3>
      内置火山引擎豆包流式语音搜索，无需在头显虚拟键盘中费力打中文；播控栏与抽屉分离零射线死区，播放态 A 播停、X 显隐 HUD、B 分层返回、左右摇杆 ±10 秒快进退、上下摇杆 1% 精细调音量，支持手柄摇杆漂移滤波。
    </td>
    <td width="50%" valign="top">
      <h3>🔒 本机加密存储与隐私加锁</h3>
      所有服务器地址、账密、Token 与 API Key 仅存本机 Android Keystore 加密存储，绝不上传云端、绝不内置假片库；支持为指定媒体源独立设置 <b>PIN 隐私锁</b>，并提供一键导出全链路脱敏诊断日志。
    </td>
  </tr>
</table>

---

## 界面一览

### 三维微曲面海报墙与多源管理

<p align="center">
  <img src="docs/posters/01-hero-poster-wall.jpg" alt="三维微曲面海报墙与左翼导航栏" width="100%" />
</p>

- **一眼尽览全库**：左翼导航栏 + 中央微曲面 8 列海报墙（支持 `继续观看`、`随机推荐`、`各库最新` 与全库无限滚动分页），Emby 与多个 WebDAV 媒体源毫秒级无缝秒切。
- **高效检索与浏览**：顶部集成关键词搜索与麦克风语音搜索，WebDAV 支持「海报墙 / 文件目录」双模式与「列表 / 网格」视图切换，剧集详情提供剧照网格、详情列表、10 列选集矩阵三视图。

---

### 微曲面影院播放、氛围光与 ASS 特效字幕

<p align="center">
  <img src="docs/posters/02-curved-cinema-ass-subtitles.jpg" alt="微曲面影院播放与 ASS 特效字幕" width="100%" />
</p>

- **真 ASS / SSA 特效字幕**：支持内封 MKV 与外挂 `.ass` / `.ssa` / `.srt` / `.vtt`，自动检测 UTF-8 / UTF-16 / GB18030 中文编码，精准还原 `\an1..9` 九宫格对齐、`\pos(x,y)` 屏幕定位与内联样式，且支持调节字幕距眼景深与垂直倾角。
- **无打扰沉浸播控**：紧凑悬浮底部播控栏 + 独立抽屉面板（音轨/字幕、画面比例与 VR 模式、选集/自动连播队列），收起时完全零射线遮挡；支持氛围模式低负载柔和背景辉光与 MR 透视一键切换。

---

### TMDB + AI 混合刮削、WebDAV 扫库与多源隐私锁

<p align="center">
  <img src="docs/posters/03-scraper-and-multi-source-settings.jpg" alt="TMDB 与 AI 混合刮削及多源设置面板" width="100%" />
</p>

- **本地优先、省流控本**：本地 NFO 与封面齐全时零网络请求直通；支持「智能增量（24h TTL）」与「仅手动扫描」双策略、分服独立清缓存与实时刮削进度明细监控，AI 兜底自带每日 Token 预算上限。
- **多源切换与隐私保护**：左上角胶囊一键切换多个 Emby / WebDAV 服务器，支持单独锁定私密媒体源（未解锁前不连接、不拉取、不曝光片单），长串密钥推荐通过设置页开启**局域网网页导入**从电脑/手机浏览器一键粘贴。

---

## 安装方式

| 设备 | 系统要求 | 获取与安装 |
| :--- | :--- | :--- |
| **Meta Quest 3 / 3S / Pro / 2** | **Meta Horizon OS v69** 及以上 | 前往 [GitHub Releases](https://github.com/Duke486/MiruEX/releases/latest) 下载已签名的 `MiruEX-v1.0.0-quest-release.apk`（附带 `.sha256` 校验文件），通过 **ADB / SideQuest / Meta Quest Developer Hub** 侧载安装 |

### 快速侧载命令（ADB）

```powershell
# 1. 确认头显已开启开发者模式并通过 USB 连接
adb devices

# 2. 安装正式版 APK（保留已有配置覆盖升级）
adb install -r MiruEX-v1.0.0-quest-release.apk
```

安装完成后，在 Quest 应用库右上角切换到 **未知来源（Unknown Sources）**，点击 **MiruEX** 即可启动；在应用内点击左侧 **设置 → 局域网网页导入**，用同一 Wi-Fi 下的手机或电脑浏览器打开提示地址即可快速导入 Emby / WebDAV / TMDB / AI / 语音密钥。

<details>
<summary><b>🛠️ 开发者：从源码编译、生产发版与本机密钥隔离</b></summary>

<br />

环境要求：**JDK 17**、**Android SDK（Compile SDK 35 / Build Tools）**。

#### 1. 公开纯净编译（零个人密钥注入）

默认所有 Gradle 构建任务与生产发版脚本均强制关闭个人密钥注入（`IS_PERSONAL_BUILD = false`），适合 CI 与公开发版：

```powershell
# 运行全量 JVM 单元测试 + 编译 Debug 包
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug

# 首次本机生成 Release 签名 Keystore（存于 git 忽略的 signing/ 与 keystore.properties）
.\scripts\generate-keystore.ps1

# 一键执行安全审计 + 单元测试 + 签名生产 Release 构建 + SHA-256 校验输出到 dist/
.\scripts\build-release.ps1 -Version "1.0.0" -VersionCode 1
```

Linux / macOS 生产发版命令：

```bash
chmod +x ./scripts/build-release.sh
./scripts/build-release.sh 1.0.0 1
```

#### 2. 仅限个人自用设备的本地密钥注入编译（不追踪 Git）

如需在自己设备编译时预置默认语音搜索密钥，请复制模板并仅在本机填写（文件已加入 `.gitignore`，严禁提交）：

```powershell
Copy-Item local.secrets.properties.example local.secrets.properties
# 编辑 local.secrets.properties 填入个人密钥后，使用专用脚本编译并直装 Quest：
.\scripts\build-personal.ps1 -BuildType debug -Install -Launch
```

> `scripts/build-release.ps1` 与 `scripts/audit-secrets.ps1` 会在公开发版前后双重校验生成的 `BuildConfig.java` 与 APK 字节流，确保任何本地密钥都不会泄露到公开发行包中。

#### 3. 本地零泄露 Mock Server 联调

`mock-server/` 提供完整的 Mock Emby / 302 STRM + UA 校验 / WebDAV 沙盒与测试片生成脚本：

```powershell
cd mock-server
python -m venv .venv
.\.venv\Scripts\pip.exe install -r requirements.txt
.\.venv\Scripts\python.exe -m pytest -v
.\.venv\Scripts\python.exe -m uvicorn main:app --host 0.0.0.0 --port 8096
```

</details>

---

## 致谢与许可

> [!NOTE]
> **截图与影视素材版权声明**：宣传截图中出现的影视作品海报、剧照、字幕与标题仅用于展示客户端界面与播放效果，版权归各自创作者与权利方所有。本软件不包含任何内置影视资源、盗版源或媒体内容，仅作为本地与自建媒体服务器的播放器客户端。如有侵权，请通过 [GitHub Issues](https://github.com/Duke486/MiruEX/issues) 联系，我们将第一时间移除。

MiruEX 由 [Duke486](https://github.com/Duke486) 独立开发与维护，与 Meta、Emby、TMDB 及火山引擎无官方关联，项目以 [GNU GPL v3](LICENSE) 协议开源。

### 开源技术致谢

- **[Meta Spatial SDK](https://developers.meta.com/horizon/develop/spatial-sdk/)**：提供原生 Quest 空间面板、立体渲染层与 MR 透视能力。
- **[AndroidX Media3 (ExoPlayer)](https://github.com/androidx/media)** & **[Jellyfin Media3 FFmpeg Decoder](https://github.com/jellyfin/jellyfin-androidtv)**：提供高性能视频播放内核与全格式音频软解扩展。
- **[Jetpack Compose](https://developer.android.com/compose)**、**[OkHttp](https://square.github.io/okhttp/)**、**[Coil 3](https://coil-kt.github.io/coil/)**：构成现代声明式 UI、网络重定向控制与高效磁盘缓存底座。
