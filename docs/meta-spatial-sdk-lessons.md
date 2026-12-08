# Meta Spatial SDK 0.15.0 真机踩坑复盘与官方规范记录

> **记录日期**：2026-12-08  
> **触发背景**：MVP 首次上 Meta Quest 3 真机连续出现 3 轮返工（界面过远过小 → 界面过近过大/全英文 → 无法唤起系统输入法、长按 Meta 键重置无效、界面偏高、UI 缩放依然过大），遭到用户严肃批评：  
> **“严格按 Meta 规范开发，先搞明白文档再写，别写了改、改了写，记住了！”**

本文档将本次逐项对照 **Meta 官方样板仓库（`meta-quest/Meta-Spatial-SDK-Samples`）** 与 **`meta-spatial-sdk-0.15.0` 字节码** 查证得到的硬事实永久落盘，严禁后续再次踩坑或回退。

---

## 一、踩坑清单与根因实锤

| # | 真机现象 | 当时的错误假设 / 盲猜 | 查证后的真实根因（官方实锤） | 正确标准解法 |
| :-: | :--- | :--- | :--- | :--- |
| 1 | 主界面离得极远（~4.65m）且很小，与左翼前后错层 2.7m | 以为 `CylinderShapeOptions` 曲面中心就在 `Transform.t` | 反编译 `PanelShape.createLayer` 实证：OpenXR `SceneCylinderLayer` 的实体原点是**圆柱圆心**，实际画面位于原点前方 **`+radius`** 处；原代码把实体放 `z=+2.25m` 且 `radius=2.4m`，实际视距变成 `4.65m` | 圆柱面板实体位置必须补偿 `-radius`：`centerZ = targetDistance - radius`；左翼 `Quad` 放在同一圆心、同一半径的圆弧切线上 |
| 2 | 界面元素巨大、缩放离谱 | 凭感觉设为 `480 dp/m`、`640 dp/m`、`760 dp/m` | 查阅 Meta 官方 `PremiumMediaSample/HomePanelConstants`：`PANEL_DP_PER_METER = 1178f`（`1296dp × 650dp` → `1.10m × 0.55m`）；`geo_voyage`：`1000 dp/m` | 统一采用 Meta 官方精细密度区间 **`1000–1178 dp/m`**（本项目定为 **`1050 dp/m`**），主屏 `1.32m × 0.76m` @ `1.85m`（FOV ~39°），左翼 `0.28m × 0.76m` |
| 3 | 长按右手柄 Meta 键重置视角完全无效 | 以为系统会自动重置，或者自己写了一个“视角居中”按钮 + 450ms 延迟抓取头部姿态 | 查阅官方 `MediaPlayerSampleActivity.kt`（第 299 行）与 `UISetSample/ImmersiveActivity.kt`（第 77 行）：SDK 默认 `STAGE` 房间坐标系**不响应长按 Meta 键重置**；只有显式调用 `scene.setReferenceSpace(ReferenceSpace.LOCAL)`（或 `LOCAL_FLOOR`）才会启用系统原生重置 | `onSceneReady()` 中显式调用 `scene.setReferenceSpace(ReferenceSpace.LOCAL)` + `scene.setViewOrigin(0f, 0f, 0f, 0f)`；彻底删除手写头部锚点与界面上的点击重置按钮 |
| 4 | 视角怪异 / 摇杆误漂移 | 未察觉 `VRFeature` 默认激活了移动系统 | 查阅官方 `PremiumMediaSample`、`UISetSample`、`geo_voyage`：三者均在 `onCreate()` 显式调用 `systemManager.unregisterSystem<LocomotionSystem>()` | 在 `MainActivity.onCreate()` 注销 `LocomotionSystem`，避免摇杆推动时镜头乱跑 |
| 5 | 界面偏高，需要抬头看 | 硬编码 `DEFAULT_EYE_HEIGHT_M = 1.25f` 或强制 `coerceIn(0.85f, 2.1f)` | 在 `ReferenceSpace.LOCAL` 下，`y = 0` 即为用户当前实时眼高（无论站姿、坐姿、躺姿）；硬加 `1.25m` 会把界面顶到头顶上方 | 使用 `ReferenceSpace.LOCAL`，直接以 `y = 0` 为眼高基准，主浏览器置于 `y = -0.06m`（平视略低 6cm 最放松） |
| 6 | 无论怎么点输入框都拉不起 Meta 系统输入法 | 起初用 `ComposeViewPanelRegistration`（VirtualDisplay Presentation 无独立 Activity 窗口）；改为 `ActivityPanelRegistration` 后仍拉不起，却没检查 Manifest 与 `dumpsys input_method` | 1）真机 `dumpsys input_method` 显示 `BrowserPanelActivity` 已绑定 `KeyboardInputMethodService`，但 `mInputShown=false`；<br>2）对照官方 `PremiumMediaSample` / `UISetSample` / `geo_voyage` 的 `AndroidManifest.xml`，发现缺失四项必需声明：`horizonos:uses-horizonos-sdk (69)`、`libossdk.oculus.so`、`oculus.software.overlay_keyboard`、`com.oculus.feature.VIRTUAL_KEYBOARD`；<br>3）面板主题错误使用了 `windowFullscreen=true` 和 `windowSoftInputMode="adjustNothing"` | 1）严格按官方补全 `AndroidManifest.xml` 全部 Horizon OS 声明；<br>2）使用官方 `PanelAppThemeTransparent`（`windowIsTranslucent=true`, 无 `windowFullscreen`、无 `adjustNothing`）；<br>3）使用 `ActivityPanelRegistration` 原生管理焦点 |
| 7 | 密码框点击弹出键盘后立刻失焦输不进去（其余输入框正常） | 使用了 `KeyboardType.Password` 并在 `onFocusChanged` 额外手调底层 `imm.showSoftInput()` | Quest Horizon OS 遇到 `KeyboardType.Password` 会切换独立安全键盘覆层导致 VirtualDisplay/Compose `InputConnection` 失焦；重复调用 `imm.showSoftInput()` 也会与 Compose 焦点打架 | 密码框改用 `KeyboardType.Ascii` + `autoCorrectEnabled = false` + Compose `PasswordVisualTransformation()`（配小眼睛显隐按钮），并移除手调 `imm.showSoftInput()` |
| 8 | 播放视频时，视频画面直接挡住底部播控面板与字幕 | 以为空间坐标 Z 更近的面板就会画在前面，只给 VR180/360 设了 `zIndex = -1`，未给 2D 平面/微曲视频与 UI 设 `zIndex` | `javap` 实锤：OpenXR Compositor Layer 之间不做 GPU Z-Buffer 像素深度测试，同 `zIndex=0` 时按**头部到实体原点 `Transform.t` 距离**排序；`CylinderShapeOptions` 实体原点因补偿 `-radius` 离头更近（如 `-0.6m`），直接压住 `1.65m` 的 HUD | 所有 `VideoSurfacePanelRegistration` 统一显式降层：`Quad`/`Cylinder` 设 `zIndex = -1`、`VR180`/`VR360` 设 `zIndex = -2`；字幕与播控在 `ComposeViewPanelRegistration` 第 4 参数 `panelSceneObject.layer?.setZIndex(1 / 2)` 显式提权，且 HUD 空间距离（`1.38m`）保持在视频曲面之前 |
| 9 | 接入 Quest 手柄 B 返回 / A 确认时易与面板点击双触发或被系统返回销毁面板 Activity | 误以为 `PanelInputListener` 会分发 Android `KeyEvent`，或全局无条件监听 `ButtonA`，或手动猜测手柄射线方向 | `javap` 实锤：`PanelConfigOptions.DEFAULT_CLICK_BUTTONS` 已包含 `ButtonA \| ButtonX \| TriggerL \| TriggerR`，`Controller.isPressed(bits)` 已内置上升沿检测；`PanelSceneObject` 继承自 `SceneObject`，原生支持 `addInputListener(InputListener)` 的 `onHoverStart`/`onHoverStop`（与 SDK 底层射线同源，兼容手柄与手势追踪） | 用 `PanelSceneObject.addInputListener` 维护各面板的精准 Hover 指针集合；`CinemaInputSystem` 用 `Controller.isPressed(ButtonBits.ButtonB)` 做全局分层返回，监听 `ButtonA`/`Trigger`/摇杆前先判断对应指针未悬停可见 UI；在 `BrowserPanelActivity` 拦截 `OnBackPressedCallback` 转发同一 250ms 防抖返回逻辑 |
| 10 | 竖屏（9:16）与超宽屏（2.39:1 / 21:9）视频被强行拉伸成 16:9 | `VideoSurfacePanelRegistration` 将 `Quad`/`Cylinder` 写死为 `3.00m × 1.6875m`（16:9），且未监听 Media3 `onVideoSizeChanged` | `javap -c` 实锤：`PanelSceneObject.reshape(PanelShapeConfig)` 会销毁并重建底层 `PanelShape`（Mesh + `SceneQuadLayer`/`SceneCylinderLayer`），同时**100% 复用原 `PanelSurface`（OpenXR `Surface`）**，不会中断 ExoPlayer 解码或黑屏；且 `MediaPanelSettings.toPanelConfigOptions()` 完整保留 `zIndex = -1` 与 `StereoMode` | 在 `SpatialPlaybackEngine` 监听 `onVideoSizeChanged`（兼容 `unappliedRotationDegrees`、SAR、`Full/Half-SBS/TB` 与手动覆写），在 `MainActivity` 通过 `VideoSurfacePanelRegistration` 第 4 参数持有 `PanelSceneObject`，按等面积包络计算精确 `(width, height)` 并调用 `panelSceneObject.reshape(buildVideoMediaPanelSettings(...).toPanelConfigOptions())` 实现零闪断原比例适配 |
| 11 | 升级 Vision Pro 全景大视口时如何防止超 Quest 3 纹理上限（4096px）与低性能 | 仅按绝对 `dp/m`（`960 dp/m`）拉宽到 `2.06m × 1.16m` 时，角密度飙至 `35.6 dp/度`（控件过小），且 Swapchain 达 `3560×2005px`（7.14MP，超 Quest 3 原生 25PPD 4.8 倍像素面积）导致性能低下 | `javap -c` 实锤：`DpPerMeterDisplayOptions(dpPerMeter, resolutionScale)` 决定 `px = width * dpPerMeter * 1.8 * resolutionScale`；人眼在 VR 中只感知**角密度（`dp/度`）**（Meta `PremiumMediaSample` 实测为 `26.3 dp/度`） | 按角密度（`~23–26 dp/度`）配比钢铁侠大视口：主屏 **`2.36m × 1.32m @ 700 dp/m (resolutionScale = 0.85f)`**，视距 `1.85m`、环绕曲率半径 `2.15m`（视野 `~71°×39°`，逻辑画布 `1652dp×924dp` = `23.3 dp/度` 控件大气易点；实际纹理 `2527×1414px` = 3.57MP，像素填充减半且仍为 1.42x 超采） |
| 12 | 在含横向 `LazyRow` 的页面下推 Quest 摇杆会导致横向滚动、完全无法下翻页 | 误以为 Compose `LazyRow` 只消费纯横滚，忽略了模拟摇杆斜向分量 | `javap -p -c` 反编译 `PanelInputListener.injectScrollEvent` 与 Compose `MouseWheelScrollingLogic.canConsumeDelta` 实锤：SDK 将模拟摇杆 X/Y 同时写入单条 `ACTION_SCROLL`（`AXIS_HSCROLL` + `AXIS_VSCROLL`），下推摇杆的轻微斜偏会让子 `LazyRow` 看到 `delta.x != 0` 并直接 `consume()` 吞掉整条事件（含 `delta.y`） | 在 `BrowserPanelActivity.dispatchGenericMotionEvent` 接入 `ThumbstickScrollAxisFilter`：上下 ±65.8° 扇区（`|v| >= |h| * 0.45f`）强制清零 `AXIS_HSCROLL = 0f`，仅明确横推时清零 `AXIS_VSCROLL = 0f` |
| 13 | 半透明磨砂面板显暗、且多层叠放时上下层互相透字+掉帧 | 1）沿用 `UIPanelRenderOptions()` 默认 `PanelRenderMode.Layer(MASKED)`（硬二值透切，无真半透混合）；<br>2）全屏叠层直接把半透明画布盖在可见 Layer 0 上导致透字与 2–3 倍过度绘制；<br>3）滑动期每像素触发 `_uiState.update` 与卡片逐帧动态 `shadowElevation` | `javap -c` 实锤 `PanelRenderMode.Layer` 默认 `layerBlendType = MASKED` 而非 `ALPHA_BLEND`；Compose 滚动期每像素改 `StateFlow` 会引起 90Hz 全树重组；HWUI 动态 `shadowElevation` 每帧重建阴影网格 | 1）UI 面板显式设置 `UIPanelRenderOptions(PanelRenderMode.Layer(PanelShapeLayerBlendType.ALPHA_BLEND))` + 明亮银灰磨砂底板 + GPU 真模糊（`Modifier.blur`）环境底光；<br>2）全屏叠层激活时用 `Modifier.drawWithContent` 跳过被遮蔽层绘制（保留 `LazyGridState` 且 0% 透字/0% 过度绘制），弹窗开启时仅对底层施加 `Modifier.blur(22.dp)`；<br>3）仅在 `!gridState.isScrollInProgress` 及 `onDispose` 保存滚动锚点，并去除卡片逐帧 `shadowElevation` |
| 14 | 在 `BrowserPanelActivity` 点击语音申请麦克风权限时弹出品红色界面，提示「您无法在Android8上访问此内容，请从手机上访问」 | 误以为 `BrowserPanelActivity` 是 `ComponentActivity` 就可直接用 `ActivityResultContracts.RequestPermission()` 弹系统权限窗 | 真机 `logcat` 实锤：`ActivityPanelRegistration` 承载的 `BrowserPanelActivity` 运行在 Android VirtualDevice 虚拟屏（如 `displayId: 52`），Horizon OS 会直接中止在该虚拟屏拉起 `GrantPermissionsActivity` 并重定向为 `android/com.android.internal.app.BlockedAppStreamingActivity`（品红拦截页） | 所有运行时权限（`RECORD_AUDIO` 等）严禁从 `ActivityPanelRegistration` 子 Activity 申请；必须通过 `ViewModel` 委托给运行在主 VR 显示器（`displayId: 0`）的 `MainActivity`（`AppSystemActivity -> VrActivity -> Activity`）调用 `ActivityCompat.requestPermissions()` 并在 `onRequestPermissionsResult()` 回调结果 |
| 15 | 氛围模式播放 2D 视频时，背景出现大量矩形疯狂闪烁 | 在空场景（无不透明球幕）中叠放 5 块相距 2cm 的 `AlphaMode.TRANSLUCENT` + `BlendMode.ADDITIVE`（`DepthWrite.DISABLE`）矩形板，并由 `SystemBase` 以 30Hz 高频调用 `setAlbedoColor` 改写材质 UBO | `MediaPanel`（`zIndex=-1` Underlay 挖孔层）与无不透明封闭背景的多个 `TRANSLUCENT`/`ADDITIVE` 重叠面产生半透明排序跳变、Eye Buffer Alpha 污染，同时 30Hz 实时改写飞行中帧的 Vulkan `MaterialUniform` UBO 触发 Quest 3 Adreno 分块渲染器矩形闪烁 | `VR_AMBIENT` 全程采用 **100% 不透明（`AlphaMode.OPAQUE` + `SortOrder.OPAQUE` + `DepthWrite.ENABLE`）双层架构**：外层 24m 360° 深黑球幕（`#020306`）彻底封闭视场，内层仅 1 片位于银幕后方 `0.55m` 的 256×256 纯不透明烘焙辉光纹理板（边缘严格收敛到 `#020306`）；零半透明绘制、零叠加混合、零逐帧 UBO 改写，仅在换片时延迟释放旧纹理并切换 `setAlbedoTexture` |

---

## 二、Meta 官方权威参考源（后续开发先查再写）

1. **Meta Spatial SDK 官方 LLM 文档索引**：
   - `https://developers.meta.com/vr/llmstxt/documentation/spatial-sdk/llms.txt/`
2. **Meta 官方开源样板仓库**（`github.com/meta-quest/Meta-Spatial-SDK-Samples`）：
   - **影院/媒体播放器标杆**：`PremiumMediaSample`（重点看 `AndroidManifest.xml`、`HomePanelEntity.kt`、`HomePanelCompose.kt`、`ImmersiveActivity.kt`、`styles.xml`）
   - **Media3 + 360 视频 + `onSessionStateChanged` 标杆**：`MediaPlayerSample/MediaPlayerSampleActivity.kt`
   - **系统输入法与 Spatial UI 组件标杆**：`UISetSample`（`ImmersiveActivity.kt`、`PanelRegistry.kt`、`BirdseyeTextField.kt`）与 `Showcases/geo_voyage`（`SettingsTextFieldListItem.kt`、`AndroidManifest.xml`）
3. **本地真机诊断三板斧（上机异常必先抓取再改代码）**：
   - 窗口与焦点：`adb shell dumpsys window windows | Select-String "spatialcinema|InputMethod"`
   - 输入法状态：`adb shell dumpsys input_method | Select-String "mCurMethodId|mInputShown|mCurFocusedWindow|spatialcinema"`
   - 崩溃与 SDK 警告：`adb logcat -d -v brief *:E`

---

## 三、协作流程铁律（防止再次“写了改、改了写”）

1. **先查实锤，再动一行代码**：涉及 Meta Spatial SDK / Horizon OS / OpenXR / Media3 底层机制，先读官方文档/官方 Sample 原码或 `javap` 本地 AAR，列清依据后再修改。
2. **真机出问题先抓现场**：先用 `adb logcat` / `dumpsys window` / `dumpsys input_method` 拿到精确状态，不靠肉眼猜原因。
3. **一次改到位**：合并相关改动一次性验证单测与真机，避免碎片化低质量试错打扰用户。
