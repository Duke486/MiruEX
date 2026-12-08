<div align="center">

<img src="docs/posters/miruex-logo.png" alt="MiruEX" width="108" />

<h1>MiruEX</h1>

<p>给 Meta Quest 做的私人看片客户端，接上自己的 Emby 或 WebDAV 就能开看。</p>

<p>
  <a href="https://github.com/Duke486/MiruEX/releases/latest"><img src="https://img.shields.io/github/v/release/Duke486/MiruEX?style=flat-square&color=2563EB&label=下载" alt="Release" /></a>
  <img src="https://img.shields.io/badge/Quest%203%20%7C%203S%20%7C%20Pro%20%7C%202-Horizon%20OS%20v69%2B-18181B?style=flat-square" alt="Platform" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL%20v3-10B981?style=flat-square" alt="GPL v3" /></a>
</p>

</div>

<p align="center">
  <img src="docs/posters/01-hero-poster-wall.jpg" alt="MiruEX 海报墙首页" width="100%" />
</p>

## 做了些什么

平时在 Quest 3 上看自己的电影、番剧和 VR 视频，总觉得要么海报墙不好看，要么 302 网盘直链、ASS 特效字幕、头显打中文这些细节很折腾，于是干脆自己撸了一个原生客户端：

- **Emby 和 WebDAV 一起用**
  支持多个服务器随时切换。Emby 可以直接看海报墙、分季选集并同步观看进度；WebDAV（NAS / OpenList / AList / CloudDrive2 等）既可以把指定目录或整个盘做成海报墙，也能把不想扫库的文件夹固定成捷径，点进去直接播。
- **专治网盘 302 和 `.strm`**
  支持自定义 `User-Agent`，跨域名跳转时自动去掉多余鉴权头避免网盘报错，直链过期后会自动重新拿链并在原进度续播，拖动进度条也比较跟手。
- **WebDAV 自动出海报墙**
  本地已经有 `.nfo` 和封面的直接用，不乱联网；缺的自动查 TMDB 补齐并缓存在本地。实在碰上奇葩命名的番剧或冷门片，可以填自己的 AI 接口辅助识别，或者在详情页手动指定 TMDB ID。
- **2D、3D、VR 全都能看，躺着也能看**
  支持微曲面巨幕、左右/上下 3D、VR180、VR360，竖屏和超宽屏会自动按原比例显示不拉伸。背景可在透视、柔和氛围光和纯黑暗场间切换；观影时按住手柄侧键就能把屏幕拖到任意位置，躺床上看天花板也很舒服。
- **ASS 特效字幕 & 常见音轨直出**
  支持内封和外挂 `.ass` / `.ssa` / `.srt` / `.vtt`，双语和定位特效字幕都能正常显示，字幕远近和高低可以自己调；内置 FFmpeg 音频解码，常见的 AC3 / EAC3 / DTS / TrueHD / FLAC 音轨直接出声。
- **少点在头显里输字的痛苦**
  - **局域网网页配源**：在应用里打开网页导入，用手机或电脑浏览器把服务器地址、账密、TMDB / AI Key 贴进去就同步到头显。
  - **中文语音搜片**：填上自己的火山引擎豆包语音 Key 后，点搜索栏麦克风直接说片名就行。
  - **顺手的手柄控制**：左右摇杆快进退，上下摇杆微调音量，带手柄防漂移设置。
- **隐私只留在自己头显里**
  软件不包含任何片源，也不上传任何数据。服务器地址、密码和各类 Key 都加密存在头显本地，还能给私密片源单独设 PIN 密码锁，解锁前不会连接也不会露出片单。

---

## 实机截图

<p align="center">
  <img src="docs/posters/02-curved-cinema-ass-subtitles.jpg" alt="微曲面影院与 ASS 特效字幕" width="100%" />
  <sub>微曲面影院 + 氛围光背景，内封/外挂 ASS 定位双语字幕与紧凑悬浮播控栏</sub>
</p>

<br />

<p align="center">
  <img src="docs/posters/03-scraper-and-multi-source-settings.jpg" alt="刮削、扫库与多源隐私锁" width="100%" />
  <sub>多服务器快速切换（支持单独加锁）、WebDAV 扫库策略与 TMDB / AI 刮削设置</sub>
</p>

---

## 安装与上手

适用于 **Meta Quest 3 / 3S / Pro / 2**（系统需 Horizon OS v69 及以上）。

1. 前往 [Releases](https://github.com/Duke486/MiruEX/releases/latest) 下载最新的 `MiruEX-v*.apk`（可选用同名 `.sha256` 校验文件）。
2. 用 SideQuest、Meta Quest Developer Hub 或命令行装进头显：
   ```powershell
   adb install -r MiruEX-v1.0.0-quest-release.apk
   ```
3. 在头显应用库右上角切到 **未知来源** 打开 **MiruEX**，点左侧 **设置 → 局域网网页导入**，同一 Wi-Fi 下用手机或电脑打开页面填好自己的 Emby / WebDAV 即可。

---

<details>
<summary><b>自己从源码编译</b></summary>

<br />

需要 JDK 17 与 Android SDK（`compileSdk = 35`）。

**公开构建（不含任何个人密钥）：**

```powershell
# 运行单元测试并打 Debug 包
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug

# 首次本地生成 Release 签名证书（保存在 git 忽略的 signing/ 与 keystore.properties）
.\scripts\generate-keystore.ps1

# 打包带签名的公开发行版到 dist/（自带零密钥校验与 SHA-256 生成）
.\scripts\build-release.ps1 -Version "1.0.0" -VersionCode 1
```

Linux / macOS：

```bash
./scripts/build-release.sh 1.0.0 1
```

**自用设备注入本地密钥（不入 Git）：**

如果你希望给自己头显编译时顺便把豆包语音 Key 打包进去，可以复制 `local.secrets.properties.example` 为 `local.secrets.properties`（已被 `.gitignore` 忽略），然后用专用脚本编译安装：

```powershell
.\scripts\build-personal.ps1 -BuildType debug -Install -Launch
```

</details>

---

## 说明与许可

- 本项目为纯本地播放器客户端，不内置、不提供任何影视资源。截图中出现的影视画面、海报与字幕仅用于功能演示，版权归原权利方所有；如有不妥请提 [Issue](https://github.com/Duke486/MiruEX/issues) 告知，会第一时间替换。
- 基于 Meta Spatial SDK、AndroidX Media3、Jellyfin FFmpeg Decoder、Jetpack Compose、OkHttp 与 Coil 构建，按 [GNU GPL v3](LICENSE) 开源。
