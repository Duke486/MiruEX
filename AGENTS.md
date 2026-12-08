# MediaLib-VR — 开发铁律与 Meta Spatial SDK 规范（所有 Agent 必读）

> **开工前必读**：在修改任何 `spatial/`、`ui/`、`AndroidManifest.xml` 或空间交互代码前，必须完整阅读本文档与 [docs/meta-spatial-sdk-lessons.md](docs/meta-spatial-sdk-lessons.md)。

## 0. 最高工程纪律（来自用户的严肃训斥，永久生效）

> 用户原话警醒：**“严格按 Meta 规范开发，先搞明白文档再写，别写了改、改了写，记住了！”**

- **严禁凭印象/经验盲猜 Meta Spatial SDK / Horizon OS / OpenXR API 行为。**
- 改动任何 SDK 特性（输入法、面板注册、坐标系、视角重置、曲率、音频/视频层、Manifest 权限）之前，**必须先查阅**：
  1. Meta 官方样板库 `meta-quest/Meta-Spatial-SDK-Samples`（重点：`PremiumMediaSample`、`MediaPlayerSample`、`UISetSample`、`geo_voyage`）；
  2. Meta 官方文档索引 `https://developers.meta.com/vr/llmstxt/documentation/spatial-sdk/llms.txt/`；
  3. 本地已下载的 `meta-spatial-sdk-0.15.0` / `meta-spatial-sdk-toolkit-0.15.0` JAR 字节码（`javap`）。
- 未查清官方文档与底层实现前，**禁止盲目试错发包**。

## 1. 产品底线（禁止回退）

1. **全界面 100% 简体中文**：面向用户的标题、按钮、表单、播控、网页导入页与状态提示均须使用自然简体中文。
2. **正式客户端严禁内置任何 Demo / 假片库**：`app/src/main` 中不得包含假影片、演示模式或自动回落；未配置媒体源时只展示干净的中文接入引导页（局域网网页导入 / 手动配置 Emby / WebDAV）。Mock 数据只允许存在于 `mock-server/` 与 `app/src/test/`。
3. **主导航栏极简**：脱敏诊断日志等排错功能收纳在设置弹窗内，不直接暴露于主导航栏。
4. **Zero-Leak 零泄露**：所有真实服务器地址、Token、账密、TMDB/AI Key 只存设备本地 Keystore 加密存储，绝不写进源码、配置或 git。

## 2. Meta Spatial SDK 0.15.0 核心硬规范速查

详见 [docs/meta-spatial-sdk-lessons.md](docs/meta-spatial-sdk-lessons.md)，关键硬性条目：
- `AndroidManifest.xml` 必须声明 `horizonos:uses-horizonos-sdk (69)`、`libossdk.oculus.so`、`oculus.software.overlay_keyboard`、`com.oculus.feature.VIRTUAL_KEYBOARD`、`HAND_TRACKING` + `V2.0`、`largeHeap="true"`。
- 需要唤起 Meta 系统虚拟输入法（IME）的面板必须使用 `ActivityPanelRegistration` + 官方 `PanelAppThemeTransparent`（无 `windowFullscreen=true`、无 `adjustNothing`）。
- 必须在 `onCreate()` 注销 `LocomotionSystem`；必须在 `onSceneReady()` 调用 `scene.setReferenceSpace(ReferenceSpace.LOCAL)` 使**长按 Meta 键原生重置视角**生效，且 `y = 0` 即实时眼高（禁止手写点击重置按钮、禁止手写歪斜锚点或硬编码 `y = 1.25m`）。
- `CylinderShapeOptions(radius = R)` 实际渲染曲面位于实体原点沿 `+Z` 前方 `+R` 处；实体 `z` 必须设为 `目标视距 - R`。
- UI 像素密度必须对齐 Meta 官方 `PremiumMediaSample`（`1178 dp/m`）与 `geo_voyage`（`1000 dp/m`）区间（本项目取 `1050 dp/m`），严禁使用 `480–680 dp/m` 导致界面过度放大。
