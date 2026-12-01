# 竖屏满宽取景：消除 16:9 左右黑框

- 日期：2026-12-01
- 状态：设计已与用户逐节确认，待写实现计划
- 范围：竖屏手机（`COMPACT_PORTRAIT`）与折叠外屏（cover，411dp）

## 1. 背景与问题

用户提供两张竖屏截图对比：

- **16:9（1080p）**：预览画面居中，左右各有一条黑框。
- **4:3（1.6 MP）**：预览画面左右撑满，没有黑框。

现状（`PreviewGeometry.kt`、`CaptureSurface.kt`）：普通（非透明浮层）模式下，compact 竖屏的预览固定走「等比完整显示（aspect-fit）」。16:9 竖屏是 9:16 的画面，比屏幕更细长；在顶部工具行与底部控制区夹出的可用高度里，按高度缩放后宽度撑不满窗口，于是左右留黑。4:3（3:4）更宽，按同一高度缩放宽高比更大，正好撑满宽度。

项目里已有 `ViewfinderScale { FIT, FILL }`，默认 `FILL`，但它只在 `translucentChrome`（透明浮层）模式生效（`overlayChrome`）。用户当前使用的普通模式下始终是 FIT，用不到该开关。

`docs/architecture.md` 现有约束：

> Default preview is aspect-fit with visible letterbox; crop/fill is explicit and never alters recording.

本次设计不裁切画面（保持「完整画面」），因此不走 FILL，而是通过**让预览获得足够的竖直高度、并把上下 UI 用于消化黑白边**来消除左右黑框。

## 2. 目标与约束

1. **完整画面优先**：必须看到完整构图，不裁切。黑边用 UI 或视觉手段消化。
2. **消除左右黑框**：16:9、4:3 等常见竖屏画幅在竖屏手机上左右零黑边。
3. **范围**：仅竖屏手机与折叠外屏。横屏手机（`SIDE_RAILS`）、平板 / 折叠内屏（`STACKED`）、`INSPECTOR` 保持现状。
4. **录制不受影响**：预览布局不改变录制几何；录制内容与取景关系不变。

## 3. 方案：半沉浸满宽（方案 B）

在「完整画面优先」前提下，16:9 要宽度撑满，必须多出约 180dp 的竖直高度；多出来的部分会在画面上下各形成约 90dp 的留白（左右黑框消失）。设计把这个高度从上下 UI 里让给预览，并用上下留白重新组织顶栏与底部控件。

### 3.1 几何

关键结论：**不需要新增几何函数**。现有 `fittedPreviewViewport` 本身就是「等比完整、宽度优先」——当容器宽高比 `W/H ≤ ratio` 时，它取 `width = W`、`height = W / ratio`（留白在上下）；反之才按高度适配（留黑在左右）。现在 16:9 出现左右黑框，是因为预览容器被顶栏和底部 deck 挤成「又高又窄」（例如 `411 × 650`，`W/H ≈ 0.63 > 0.5625`），于是走进了按高度适配的分支。

因此本设计的核心是把 compact 竖屏的预览容器改为**整个窗口**（`W/H ≈ 0.45`）：

- 16:9（`ratio 0.5625 ≥ 0.45`）→ 走宽度优先分支，`width = W`，上下各留约 91dp。
- 4:3（`ratio 0.75 ≥ 0.45`）→ `width = W`，上下各留约 183dp。
- 超宽（`ratio < 0.45`，如 2.39 的 `0.418`）→ 走进按高度适配分支，`height = H`、左右留边，即自动回退，**绝不裁切**。

即 `PreviewGeometry.kt` 不改逻辑，只把 compact 竖屏容器尺寸从内缩区改成窗口全尺寸，就同时得到满宽与超宽回退。

数值参考（按 411 × 913dp 窗口计，宽高比约 `0.45`；设备标称 411 × 914dp，1dp 取整差可忽略）：

| 画幅 | 显示宽高比 | 满宽后上下单侧留白 |
|---|---|---|
| 16:9（9:16） | 0.5625 | 约 91dp |
| 4:3（3:4） | 0.75 | 约 183dp |
| 1:1 | 1.0 | 约 251dp |
| 2.39:1（竖过来 1:2.39） | 0.418 | 溢出 → 回退左右留边 |

### 3.2 布局

预览垂直居中、上贴顶、下贴底，占满整个窗口（不再被顶栏 / 底部控制区内缩）。

- **顶部**：状态栏图标 + 顶部工具行（`BAT`、旋转、分屏、设置）收进上留白并紧贴安全区上缘（状态栏之下），利用现在那段「没到顶」的空隙。
- **底部**：参数栏（RES / FPS / SHUTTER / ISO / WB / FOCUS，含预设）实体，压进下留白、紧贴画面下边；**模式入口保留在底部**，与 REC、相册缩略图上下叠放。两行合计高度超出下留白，超出部分向上轻微叠在画面下缘（约 40dp），半透明底、录制时淡出。
- 4:3 下留白更大（约 183dp），同一套排布自然更宽松。

### 3.3 交互、贴边与安全区

- **全窗口 edge-to-edge**：状态栏 / 导航栏透明，系统图标（时间、电量、手势条）白色浮在上下留白上；挖孔 / 灵动岛落进上留白。需将窗口 cutout 模式从默认 letterbox 改为延伸到短边。顶部工具行放在状态栏高度之下，并让出 `WindowInsets.displayCutout` 覆盖的挖孔区域，避免与系统图标或挖孔重叠。
- **点按**：只有画面矩形内触发 tap-to-focus；上下留白（画面外）不触发对焦。命中范围从现在的 `matchParentSize`（`viewfinder-interaction-surface`）收窄到 frame 矩形。
- **录制时**：参数栏淡出、模式行隐藏、停止键**常显**（REC 变为停止）；预览已占满窗口、布局不变，不再需要向上扩展动画；点画面唤出控件（沿用现有）。
- **面板**（参数拨盘 / 模式面板）仍从底部弹出并盖住画面（沿用 compact 现有 sheet）；打开时预览不重排。
- 侵入画面的模式 / REC 区域用现有半透明底（`chromeOpacity`）保持可读。

### 3.4 边界与回退

- 超宽画幅（2.39:1、2x 变形宽银幕 desqueeze 后的 32:9、RAW 2.39 裁剪窗口）：自动回退等比完整、左右留边。这是物理限制，不是遗漏。回退时上下没有留白，顶部工具行与底部参数 / 模式 / REC 以半透明浮层叠在画面上（沿用浮层底），左右黑边保留。
- 横屏手机、平板、折叠内屏、`INSPECTOR`：本次不改。
- 超窄设备下留白塞不下时，REC 允许轻微上溢到画面边缘（兜底）。

## 4. 实施映射

- **几何**（`PreviewGeometry.kt`）：逻辑不改，复用现有 `fittedPreviewViewport`；全窗口容器即得到宽度优先与超宽回退。不新增几何函数。
- **预览容器**（`CaptureSurface.kt`）：compact 竖屏的 `previewPaneModifier` 从「顶栏下 / deck 上」内缩改为 `fillMaxSize()`；`restingFrame` / `frame` 用全窗口宽高调用 `fittedPreviewViewport`。
- **命中**（`AdaptiveCaptureChrome.kt` 的 `viewfinder-interaction-surface`）：tap-to-focus 命中范围从 `matchParentSize` 收窄到 frame 矩形，留白区不触发对焦。
- **Chrome**（`AdaptiveCaptureChrome.kt` / `CaptureChromeLayout.kt`）：
  - compact 底部 deck 一拆为二：参数栏（实体、压下留白）+ 模式 / REC（浮层、上下叠）。
  - 顶部工具行贴安全区上缘（状态栏之下），并避让 `displayCutout`。
  - compact 满宽模式下不再把 deck 高度从预览里扣掉（`onStackedDeckHeight` 对 compact 满宽返回 0）；录制时无预览扩展动画。
  - 视口计算（`previewViewport` 的 compact 分支）改用全窗口。
- **窗口**（`MainActivity.kt`）：切 edge-to-edge，cutout 延伸到短边，状态栏 / 导航栏透明。
- **文档**（`docs/architecture.md`）：更新「default preview is aspect-fit」一句，说明 compact 竖屏为宽度优先的 aspect-fit、留白位于上下。
- **不动**：`SIDE_RAILS` / `STACKED` / `INSPECTOR` 布局、`translucentChrome + FILL` 的浮层裁切路径、录制几何。

## 5. 验证

- **单测**（`PreviewGeometryTest`）：宽度优先适配在 16:9 / 4:3 / 1:1 满宽，2.39 回退左右留边，容器退化为 0 / `ratio` 非法等边界。
- **布局单测**：下留白排布、模式 / REC 浮层定位、录制时布局不变（无扩展）。
- **Compose Driver（`phone`）**：更新 `CapturePortrait` 等，截图核对 16:9 满宽、4:3 满宽、录制中、2.39 回退；确认左右零黑边、底部不压画面主体、录制时停止键可见、留白内点按不触发对焦（语义 / 命中）。
- **设备验证**：真实 `SurfaceView`、edge-to-edge 挖孔 / 手势条、tap-to-focus 落点、录制时控件显隐。

## 6. 范围外（YAGNI）

- 横屏 / 平板 / 折叠内屏 / `INSPECTOR` 的满宽重排。
- 超宽画幅的裁切式满屏（与「完整画面优先」冲突）。
- 新增用户可见的「满宽」设置项：本次作为 compact 竖屏的默认行为；`ViewfinderScale` 的 FIT / FILL 仍服务于浮层模式。
- 顶部工具行的信息架构重排（模式入口留在底部）。

## 7. 风险与取舍

- **底部上溢遮挡画面下缘**：用户明确接受；录制时参数栏淡出、模式隐藏来缓解。
- **edge-to-edge 挖孔 / 手势条**：需真机验证，Robolectric 不建模。
- **超宽画幅仍有左右黑边**：完整画面优先的必然结果，已在文档说明。
- **视觉回归**：满宽改变了竖屏取景的整体构图，需用 Compose Driver 对 16:9 / 4:3 两种画幅做对照截图确认。
