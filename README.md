<div align="center">

<img src="docs/posters/miruex-logo.png" alt="MiruEX" width="108" />

<h1>MiruEX</h1>

<p><strong>Meta Quest 空间观影播放器 — 直接播放 Emby 和 WebDAV 里的 VR 与 2D / 3D 影视</strong></p>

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
  接入 Emby 媒体库，支持继续观看、分季选集、合集、相似推荐和观看进度同步。库里的 VR180、VR360、3D 左右或上下格式，以及普通 2D 平面和微曲面影片都能自动识别并直接播放，无需下载或切换软件。同时支持 HDR 画面自动映射，以及 VR180 近距自动对焦，缓解近景观看时的眼部疲劳。
- **兼容网盘直链，打开秒进海报墙**
  支持 Emby 302 跳转，也兼容 OpenList、AList、CloudDrive2 等 WebDAV 与 `.strm` 直链，可按服务器单独设置 User-Agent。播放中如果直链过期，会自动重新获取并接着播；首页有本地快照，再次打开应用无需等待即可秒进海报墙，也支持多服务器随时切换。
- **WebDAV 自动整理海报墙**
  可以把指定目录或整个 WebDAV 整理成带封面的媒体库，不想扫描的目录也能加为固定捷径直接浏览。整理时优先使用本地 NFO 和海报，缺失信息通过 TMDB 自动补齐；遇到冷门或命名杂乱的影片，还能选配自定义 AI 接口辅助匹配，或手动填入 TMDB ID 修正。
- **手柄与裸手都能顺手操控**
  自动适配竖屏和超宽屏比例，观影时可一键切换 MR 透视、影院氛围光和纯黑暗场。主界面距离和尺寸可自由调整，按住手柄侧扳机即可拖动屏幕位置，躺着看也没问题；还支持播放时隐藏手柄和独立设置手柄防漂移。Quest 3 裸手追踪同样可用：拇指在食指侧面滑动就能快进退、调音量或暂停，在空白处捏住拖拽也能直接控制进度和音量。
- **特效字幕、蓝光位图字幕与全格式音频**
  支持内封和外挂 ASS、SSA、SRT、VTT 字幕，完整还原定位、特效样式和双语排版；同时支持内封 PGS、VobSub、DVB 和外挂 `.sup` 蓝光位图字幕，字幕大小、远近和高度都能实时微调。内置多格式音频解码，直接支持 AC3、EAC3、DTS、TrueHD 和 FLAC。
- **用手机网页就能配好，凭据仅留本机**
  不想在头显里打字，可以在可信局域网内用手机或电脑浏览器把服务器地址和密钥直接传到头显，也支持配置火山引擎豆包语音进行中文搜片。所有账号与密钥均通过本机 Keystore 加密存储，开发者不收集或上传任何用户数据与遥测信息（仅在您主动配置并触发 TMDB 刮削、自定义 AI 匹配或语音搜索时，应用会直连您指定的第三方服务完成请求），还可以给指定媒体源单独加上 4 位隐私密码锁。

---

## 界面预览

<p align="center">
  <img src="docs/posters/02-curved-cinema-ass-subtitles.jpg" alt="微曲面影院与 ASS 字幕" width="100%" />
  <sub>微曲面影院、氛围光背景、ASS 双语定位字幕与悬浮播控栏</sub>
</p>

<br />

<p align="center">
  <img src="docs/posters/06-spatial-hand-controls.jpg" alt="主界面空间布局、裸手微手势与手柄防漂移设置" width="100%" />
  <sub>主界面空间布局、播放时隐藏手柄、Quest 3 裸手微手势与手柄防漂移设置</sub>
</p>

<br />

<table>
  <tr>
    <td align="center" width="50%">
      <img src="docs/posters/04-movie-detail.jpg" alt="电影详情与影片规格" width="100%" />
      <sub>电影详情、续播进度与影片规格</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/posters/05-series-episodes.jpg" alt="剧集分季选集三视图" width="100%" />
      <sub>剧集分季选集，支持剧照网格、详情列表与选集矩阵三种视图</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="docs/posters/07-privacy-pin-lock.jpg" alt="独立媒体源 4 位隐私密码锁" width="100%" />
      <sub>独立媒体源 4 位隐私密码锁</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/posters/03-scraper-and-multi-source-settings.jpg" alt="多源切换与刮削设置" width="100%" />
      <sub>多服务器切换、WebDAV 扫库控制与 TMDB / AI 刮削设置</sub>
    </td>
  </tr>
</table>

---

## 安装与使用

适用于 **Meta Quest 3 / 3S / Pro / 2**，需要 **Horizon OS v69** 及以上版本。

1. 前往 [Releases](https://github.com/Duke486/MiruEX/releases/latest) 下载正式签名的 `MiruEX-v*.apk`，可搭配同名 `.sha256` 文件校验完整性。
2. 通过 SideQuest、Meta Quest Developer Hub 或 ADB 安装到头显：
   ```powershell
   adb install -r MiruEX-v1.1.2-quest-release.apk
   ```
3. 在 Quest 应用库右上角切换到 **未知来源** 打开 **MiruEX**，进入左侧 **设置 → 局域网网页导入**，在同一 Wi-Fi 下用手机或电脑浏览器填好 Emby 或 WebDAV 信息就能开始看片。

---

<details>
<summary><b>从源码构建</b></summary>

<br />

需要 JDK 17 与 Android SDK，其中 `compileSdk = 35`。

**公开构建，不注入任何个人密钥：**

```powershell
# 运行单元测试并编译 Debug APK
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug

# 首次在本地生成签名证书，输出目录已被 git 忽略
.\scripts\generate-keystore.ps1

# 执行安全检查、全量测试并生成签名 Release APK 与校验文件，输出位于 dist/
.\scripts\build-release.ps1 -Version "1.1.2" -VersionCode 4
```

Linux / macOS：

```bash
./scripts/build-release.sh 1.1.2 4
```

**自用设备注入本地密钥：**

将 `local.secrets.properties.example` 复制为未被 Git 追踪的 `local.secrets.properties`，填入个人密钥后执行：

```powershell
.\scripts\build-personal.ps1 -BuildType debug -Install -Launch
```

</details>

---

## 声明与开源协议

- MiruEX 仅为本地与自建媒体服务器的播放器客户端，不提供任何影视内容或数据源，仅限个人学习、研究与合法自用；用户及再分发者需自行遵守所在地区的版权与音视频编解码相关法规。宣传截图中的作品画面、海报与片名均采用虚构或开源/公开领域展示素材。
- **TMDB 归属声明**：*This product uses the TMDB API but is not endorsed or certified by TMDB.*（本产品使用 TMDB API，但未获得 TMDB 的认可或认证。）
- 本项目基于 Meta Spatial SDK、AndroidX Media3、Jellyfin Media3 FFmpeg Decoder、libass-android、Jetpack Compose、OkHttp 与 Coil 构建；原创源码采用 [GNU GPL v3](LICENSE) 协议开源并附带针对 Meta Spatial SDK 的 [链接例外声明](LICENSE-EXCEPTION.md)，完整第三方组件版权与许可清单见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。Meta、Meta Quest 与 Horizon OS 为 Meta Platforms, Inc. 的商标，本项目与 Meta 官方无隶属或背书关系。

---

感谢 [LINUX DO](https://linux.do) 社区的交流与支持。
