<div align="center">

<img src="docs/posters/miruex-logo.png" alt="MiruEX" width="108" />

<h1>MiruEX</h1>

<p><strong>Meta Quest 原生空间观影客户端 — 直接从 Emby 与 WebDAV 观看 VR 及 2D / 3D 影视</strong></p>

<p>
  <a href="https://github.com/Duke486/MiruEX/releases/latest"><img src="https://img.shields.io/github/v/release/Duke486/MiruEX?style=flat-square&color=2563EB&label=Release" alt="Latest Release" /></a>
  <img src="https://img.shields.io/badge/Meta%20Quest-3%20%7C%203S%20%7C%20Pro%20%7C%202-18181B?style=flat-square" alt="Meta Quest" />
  <img src="https://img.shields.io/badge/Horizon%20OS-v69%2B-334155?style=flat-square" alt="Horizon OS v69+" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL%20v3-10B981?style=flat-square" alt="GPL v3" /></a>
</p>

</div>

<p align="center">
  <img src="docs/posters/01-hero-poster-wall.jpg" alt="MiruEX 海报墙与导航界面" width="100%" />
</p>

## 核心特性

- **直接从 Emby 观看 VR 与 2D / 3D**
  完整接入 Emby 媒体库、继续观看、分季分集、合集、相似推荐与进度同步，支持在 Emby 片库内直接识别并播放 **VR180（SBS / TB）、VR360（单目 / 立体）、3D（SBS / TB）** 以及 2D 平面/微曲面影片，支持 10-bit PQ / HLG HDR 色调映射与 **VR180 近距自动对焦减压**。
- **支持 302 STRM、多服务器切换与首页秒开**
  兼容 Emby 302 反代与 WebDAV / OpenList / AList / CloudDrive2 `.strm` 直链，支持单服务器自定义 `User-Agent`、跨域自动剥离鉴权头与 403/410 直链过期自动续播；内置轻量级首页快照缓存，冷启动秒开海报墙并可在多个 Emby / WebDAV 服务器间快速切换。
- **WebDAV 海报墙与混合刮削**
  支持将指定目录或整个 WebDAV 挂载为媒体库，同时提供不扫描、不刮削的「固定捷径」便于快速浏览播放。优先使用本地 `.nfo` 与封面，缺失项通过 TMDB 补齐并持久化缓存，疑难命名支持配置自定义 AI 接口辅助匹配或手动指定 TMDB ID。
- **沉浸观影与裸手/手柄双模式操控**
  支持自动适配竖屏与超宽屏原比例、一键切换 **MR 透视 / 影院氛围光 / 纯黑暗场**；支持自由调节主界面空间距离与尺寸、手柄侧扳机拖动屏幕（支持躺姿观影）、播放时自动隐藏手柄及手柄抗漂移过滤；全面适配 **Quest 3 裸手追踪**，支持拇指搓食指微手势快进退/调音量/暂停以及空白处捏合拖拽虚拟摇杆。
- **原生 libass 特效字幕、位图字幕与多格式音频**
  集成原生 `libass` 渲染管线，支持内封与外挂 `.ass` / `.ssa` / `.srt` / `.vtt` 文本字幕（含定位、特效样式与双语显示），以及内封 **PGS / VobSub / DVB** 与外挂蓝光 **`.sup`** 位图字幕，可自定义字幕缩放、距眼深度与高度；集成 Jellyfin FFmpeg 音频解码，支持 AC3 / EAC3 / DTS / TrueHD / FLAC。
- **便捷配置与本地隐私保护**
  内置局域网网页导入，可通过手机或电脑浏览器输入服务器地址与密钥；支持配置火山引擎豆包流式语音进行中文搜索。所有服务器凭据与密钥仅加密保存于头显本地，支持为指定媒体源独立设置 4 位 PIN 隐私锁，绝不上传任何数据。

---

## 界面预览

<p align="center">
  <img src="docs/posters/02-curved-cinema-ass-subtitles.jpg" alt="微曲面影院与 ASS 字幕" width="100%" />
  <sub>微曲面影院模式、氛围光背景、ASS 定位双语字幕与悬浮播控栏</sub>
</p>

<br />

<p align="center">
  <img src="docs/posters/06-spatial-hand-controls.jpg" alt="主界面空间布局、裸手微手势与手柄抗漂移设置" width="100%" />
  <sub>主界面空间布局、播放时自动隐藏手柄、Quest 3 手追微手势与左右手柄独立抗漂移设置</sub>
</p>

<br />

<table>
  <tr>
    <td align="center" width="50%">
      <img src="docs/posters/04-movie-detail.jpg" alt="电影详情与媒体规格" width="100%" />
      <sub>电影详情页、续播进度条与影片规格信息</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/posters/05-series-episodes.jpg" alt="剧集分季选集三视图" width="100%" />
      <sub>剧集分季选集（剧照网格 / 详情列表 / 选集矩阵三视图）</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="docs/posters/07-privacy-pin-lock.jpg" alt="独立媒体源 4 位 PIN 隐私锁" width="100%" />
      <sub>独立媒体源 4 位 PIN 隐私锁与毛玻璃模糊遮罩</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/posters/03-scraper-and-multi-source-settings.jpg" alt="多源切换与刮削设置" width="100%" />
      <sub>多服务器管理、WebDAV 扫库控制与 TMDB / AI 混合刮削</sub>
    </td>
  </tr>
</table>

---

## 安装与使用

系统要求：**Meta Quest 3 / 3S / Pro / 2**，**Horizon OS v69** 及以上。

1. 前往 [Releases](https://github.com/Duke486/MiruEX/releases/latest) 下载正式签名的 `MiruEX-v*.apk`（可配合同名 `.sha256` 校验完整性）。
2. 通过 SideQuest、Meta Quest Developer Hub 或 ADB 安装到头显：
   ```powershell
   adb install -r MiruEX-v1.1.0-quest-release.apk
   ```
3. 在 Quest 应用库右上角切换至 **未知来源** 打开 **MiruEX**，进入左侧 **设置 → 局域网网页导入**，在同一 Wi-Fi 下通过手机或电脑浏览器填写 Emby / WebDAV 及可选密钥即可开始使用。

---

<details>
<summary><b>从源码构建</b></summary>

<br />

环境要求：JDK 17、Android SDK（`compileSdk = 35`）。

**公开构建（零个人密钥注入）：**

```powershell
# 运行单元测试并编译 Debug APK
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug

# 首次本地生成 Release 签名证书（输出至 git 忽略的 signing/ 与 keystore.properties）
.\scripts\generate-keystore.ps1

# 执行安全审计、全量测试并产出签名 Release APK 与 SHA-256（位于 dist/）
.\scripts\build-release.ps1 -Version "1.1.0" -VersionCode 2
```

Linux / macOS：

```bash
./scripts/build-release.sh 1.1.0 2
```

**自用设备注入本地密钥（不追踪 Git）：**

复制 `local.secrets.properties.example` 为 `local.secrets.properties`（已被 `.gitignore` 忽略），填入个人密钥后执行：

```powershell
.\scripts\build-personal.ps1 -BuildType debug -Install -Launch
```

</details>

---

## 声明与开源协议

- MiruEX 仅作为本地与自建媒体服务器的播放器客户端，不包含任何影视内容或数据源。宣传截图中的影视画面、海报与字幕仅用于界面演示，版权归各自权利方所有；如有侵权请通过 [Issues](https://github.com/Duke486/MiruEX/issues) 联系移除。
- 基于 Meta Spatial SDK、AndroidX Media3、Jellyfin Media3 FFmpeg Decoder、Jetpack Compose、OkHttp 与 Coil 构建，采用 [GNU GPL v3](LICENSE) 协议开源。
