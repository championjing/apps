# 竖屏满宽取景 Implementation Plan

> **For agentic workers:** REQUIRED: Use superpowers:subagent-driven-development (if subagents available) or superpowers:executing-plans to implement this plan. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让竖屏手机 / 折叠外屏在 16:9、4:3 等常见画幅下预览满宽、左右零黑边，完整画面不裁切；超宽画幅自动回退左右留边。录制时停止键常显。

**Architecture:** 不改 `PreviewGeometry.kt` 的几何逻辑——现有 `fittedPreviewViewport` 本身就是宽度优先。核心是把 compact 竖屏的预览容器从「顶栏下 / deck 上」的内缩区改为整窗口，并把底部控制区一拆为二：参数栏压进下留白、模式叠放，REC 常显浮层。`AdaptiveCaptureChrome` 的 `BoxWithConstraints` 是 `safeDrawing` 内缩坐标，**不能**直接把内缩 `width/height` 喂给 `fittedPreviewViewport`；改为复用该文件 overlay 分支已有的「内缩尺寸 + inset 反推全窗口」映射（`AdaptiveCaptureChrome.kt:506-534`），把宽视口算成 chrome（内缩）坐标，供 `pictureViewport` / 命中 / guide 使用，surface 侧仍用全窗口尺寸渲染。

**Tech Stack:** Kotlin, Jetpack Compose, Robolectric + Compose Driver, Gradle。

**Spec:** `docs/superpowers/specs/2026-12-01-portrait-wide-viewfinder-design.md`
**偏离说明:** spec §3.3 写「录制时停止键常显」。实现落地为：参数栏 + 模式行随 `chromeVisible` 收起，`PortraitCaptureTransport`（含 `CaptureButton`，录制时即停止键）**独立常显**，不受 `chromeVisible` 影响。已与用户确认采用此行为。

---

## File Structure

- `app/src/main/java/com/librestatic/opencinecam/capture/CaptureChromeLayout.kt` — 新增 `usesFullWindowPreview` 判定与 `chromeWideViewport`、`bottomLetterboxDp` 两个纯函数。
- `app/src/main/java/com/librestatic/opencinecam/capture/CaptureSurface.kt` — 预览容器满宽、全窗口坐标、裁切/命中几何。
- `app/src/main/java/com/librestatic/opencinecam/capture/AdaptiveCaptureChrome.kt` — 视口计算、deck 归零、底部拆分、顶部贴顶、命中收窄。
- `app/src/test/java/com/librestatic/opencinecam/capture/PreviewGeometryTest.kt` — 几何回归测试。
- `app/src/test/java/com/librestatic/opencinecam/capture/CaptureChromeLayoutTest.kt` — 满宽判定 / 坐标映射 / 下留白纯函数测试（文件已存在，Modify）。
- `app/src/test/java/com/librestatic/opencinecam/driver/DriverScreens.kt` — 新增 16:9 / 4:3 / 2.39 驱动画面。
- `docs/architecture.md` — 更新「default preview is aspect-fit」表述。

**已满足、无需改动的验收项:** `MainActivity.kt:133-141` 已设 `setDecorFitsSystemWindows(window, false)` 与 `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`，edge-to-edge 与挖孔避让已具备（spec §4 的 MainActivity 项）。

## Chunk 1：几何与坐标系地基

### Task 0：新增全窗口宽视口映射纯函数（复用 overlay 思路）

**Files:**
- Modify: `app/src/main/java/com/librestatic/opencinecam/capture/CaptureChromeLayout.kt`
- Modify: `app/src/test/java/com/librestatic/opencinecam/capture/CaptureChromeLayoutTest.kt`
- Read for reference: `AdaptiveCaptureChrome.kt:506-534`（overlay 分支的 inset 反推写法）

背景：chrome 根 `BoxWithConstraints` 带 `.windowInsetsPadding(WindowInsets.safeDrawing).padding(top = extraTop)`（`AdaptiveCaptureChrome.kt:391-396`），其 `width/height` 是内缩后的尺寸；而 `CaptureSurface` 是整窗口。要算满宽视口，必须用「内缩尺寸 + inset 反推全窗口」再平移回 chrome 坐标——overlay 分支已经这么做，抽成纯函数复用。

- [ ] **Step 1：** 在 `CaptureChromeLayoutTest.kt` 先写失败测试。

```kotlin
@Test fun chromeWideViewportReconstructsFullWindowWidth() {
    // chrome 内缩尺寸 411 x 880，四边 inset 分别为 0 / 24 / 0 / 9 → 全窗口 411 x 913。
    val v = chromeWideViewport(
        widthDp = 411f, heightDp = 880f, ratio = 9f / 16f,
        insetLeftDp = 0f, insetTopDp = 24f, insetRightDp = 0f, insetBottomDp = 9f,
    )
    assertEquals(411f, v.width, 0.01f)          // 满宽
    assertEquals(0f, v.left, 0.01f)
    assertEquals(67.16f, v.top, 0.01f)          // 全窗口居中(91.16) 减顶部 inset(24)
    assertEquals(67.16f + 411f / (9f / 16f), v.bottom, 0.01f)
}

@Test fun chromeWideViewportKeepsUltraWideLetterbox() {
    val v = chromeWideViewport(
        widthDp = 411f, heightDp = 913f, ratio = 1f / 2.39f,
        insetLeftDp = 0f, insetTopDp = 0f, insetRightDp = 0f, insetBottomDp = 0f,
    )
    assertTrue(v.left > 0f)                      // 超宽回退左右留边
    assertEquals(913f, v.height, 0.01f)
}
```

- [ ] **Step 2：** 运行，确认失败（函数未定义）。

Run: `./gradlew :app:testDebugUnitTest --tests "com.librestatic.opencinecam.capture.CaptureChromeLayoutTest"`
Expected: FAIL with unresolved reference `chromeWideViewport`。

- [ ] **Step 3：** 在 `CaptureChromeLayout.kt` 实现（返回 chrome 内缩坐标下的画面矩形）。

```kotlin
import androidx.compose.ui.geometry.Rect

/**
 * The full-window fitted viewport expressed in chrome's (safeDrawing-inset) coordinates.
 * Chrome's BoxWithConstraints sizes are inset; reconstruct the whole window, fit there, translate back.
 */
internal fun chromeWideViewport(
    widthDp: Float,
    heightDp: Float,
    ratio: Float,
    insetLeftDp: Float,
    insetTopDp: Float,
    insetRightDp: Float,
    insetBottomDp: Float,
): Rect {
    val fullWidth = widthDp + insetLeftDp + insetRightDp
    val fullHeight = heightDp + insetTopDp + insetBottomDp
    val fitted = fittedPreviewViewport(fullWidth, fullHeight, ratio)
    val left = fitted.left - insetLeftDp
    val top = fitted.top - insetTopDp
    return Rect(left, top, left + fitted.width, top + fitted.height)
}
```

- [ ] **Step 4：** 运行，确认通过。

Run: `./gradlew :app:testDebugUnitTest --tests "com.librestatic.opencinecam.capture.CaptureChromeLayoutTest"`
Expected: PASS。

- [ ] **Step 5：** 提交。

```bash
git add app/src/main/java/com/librestatic/opencinecam/capture/CaptureChromeLayout.kt app/src/test/java/com/librestatic/opencinecam/capture/CaptureChromeLayoutTest.kt
git commit -m "feat(capture): 全窗口宽视口映射到 chrome 坐标"
```

### Task 1：锁定拟合几何的满宽与回退行为

**Files:**
- Modify: `app/src/test/java/com/librestatic/opencinecam/capture/PreviewGeometryTest.kt`

说明：`PreviewGeometryTest.kt` 头部已 `import kotlin.test.assertTrue`（第 9 行），无需新增 import。

- [ ] **Step 1：** 在 `PreviewGeometryTest` 末尾追加回归测试（现有函数，预期直接通过，用于锁定本次依赖的行为）。

```kotlin
@Test fun portraitWindowFitsSixteenNineToFullWidth() {
    // 411 x 913 dp 竖屏窗口，9:16 显示比例。
    val v = fittedPreviewViewport(411f, 913f, 9f / 16f)
    assertEquals(0f, v.left, 0.01f)
    assertEquals(411f, v.width, 0.01f)
    assertEquals(411f / (9f / 16f), v.height, 0.01f) // ≈ 730.67
}

@Test fun portraitWindowFitsFourThreeToFullWidth() {
    val v = fittedPreviewViewport(411f, 913f, 3f / 4f)
    assertEquals(0f, v.left, 0.01f)
    assertEquals(411f, v.width, 0.01f)
    assertEquals(411f / (3f / 4f), v.height, 0.01f) // 548
}

@Test fun ultraWidePortraitFallsBackToLetterboxSides() {
    // 2.39:1 竖过来是 1:2.39 → 窗口放不下高度，回退左右留边。
    val v = fittedPreviewViewport(411f, 913f, 1f / 2.39f)
    assertEquals(913f, v.height, 0.01f)
    assertEquals(913f * (1f / 2.39f), v.width, 0.01f)
    assertTrue(v.left > 0f)
}
```

- [ ] **Step 2：** 运行，确认通过。

Run: `./gradlew :app:testDebugUnitTest --tests "com.librestatic.opencinecam.capture.PreviewGeometryTest"`
Expected: BUILD SUCCESSFUL，全部通过。

- [ ] **Step 3：** 提交。

```bash
git add app/src/test/java/com/librestatic/opencinecam/capture/PreviewGeometryTest.kt
git commit -m "test(capture): 锁定竖屏满宽与超宽回退的拟合几何"
```

### Task 2：新增「compact 竖屏满宽」判定与下留白纯函数

**Files:**
- Modify: `app/src/main/java/com/librestatic/opencinecam/capture/CaptureChromeLayout.kt`
- Modify: `app/src/test/java/com/librestatic/opencinecam/capture/CaptureChromeLayoutTest.kt`

- [ ] **Step 1：** 先写失败测试。

```kotlin
@Test fun compactPortraitWideOnlyWithoutTranslucentChrome() {
    assertTrue(usesFullWindowPreview(CaptureLayoutFamily.COMPACT_PORTRAIT, translucentChrome = false))
    assertFalse(usesFullWindowPreview(CaptureLayoutFamily.COMPACT_PORTRAIT, translucentChrome = true))
    assertFalse(usesFullWindowPreview(CaptureLayoutFamily.STACKED, translucentChrome = false))
    assertFalse(usesFullWindowPreview(CaptureLayoutFamily.SIDE_RAILS, translucentChrome = false))
    assertFalse(usesFullWindowPreview(CaptureLayoutFamily.INSPECTOR, translucentChrome = false))
}

@Test fun bottomLetterboxTracksAspectRatio() {
    assertEquals(91.16f, bottomLetterboxDp(411f, 913f, 9f / 16f), 0.05f)
    assertEquals(182.5f, bottomLetterboxDp(411f, 913f, 3f / 4f), 0.05f)
    assertEquals(0f, bottomLetterboxDp(411f, 913f, 1f / 2.39f), 0.05f) // 超宽回退，下无留白
}
```

- [ ] **Step 2：** 运行，确认失败（函数未定义）。

Run: `./gradlew :app:testDebugUnitTest --tests "com.librestatic.opencinecam.capture.CaptureChromeLayoutTest"`
Expected: FAIL with unresolved reference。

- [ ] **Step 3：** 在 `CaptureChromeLayout.kt` 实现。

```kotlin
/** Compact portrait draws its viewfinder across the whole window unless translucent chrome owns it. */
internal fun usesFullWindowPreview(family: CaptureLayoutFamily, translucentChrome: Boolean): Boolean =
    family == CaptureLayoutFamily.COMPACT_PORTRAIT && !translucentChrome

/** Height of the letterbox between a fitted preview and the window's bottom edge (0 when it fills). */
internal fun bottomLetterboxDp(windowWidthDp: Float, windowHeightDp: Float, ratio: Float): Float {
    val fitted = fittedPreviewViewport(windowWidthDp, windowHeightDp, ratio)
    return (windowHeightDp - fitted.bottom).coerceAtLeast(0f)
}
```

- [ ] **Step 4：** 运行，确认通过。

Run: `./gradlew :app:testDebugUnitTest --tests "com.librestatic.opencinecam.capture.CaptureChromeLayoutTest"`
Expected: PASS。

- [ ] **Step 5：** 提交。

```bash
git add app/src/main/java/com/librestatic/opencinecam/capture/CaptureChromeLayout.kt app/src/test/java/com/librestatic/opencinecam/capture/CaptureChromeLayoutTest.kt
git commit -m "feat(capture): 判定 compact 竖屏满宽并给出下留白"
```

## Chunk 2：预览容器与视口

### Task 3：让 compact 竖屏预览占满窗口（CaptureSurface）

**Files:**
- Modify: `app/src/main/java/com/librestatic/opencinecam/capture/CaptureSurface.kt:196-260`

- [ ] **Step 1：** 在 `overlayChrome` 附近新增判定。

```kotlin
val compactWide = fullChrome && usesFullWindowPreview(family, settings.translucentChrome)
```

- [ ] **Step 2：** 在 `previewPaneModifier` 的 `when` 中，`stacked` 分支之前加满宽分支：

```kotlin
compactWide -> paneModifier(null)
```

（`paneModifier(null)` 即 `fillMaxSize()`，全窗口、无 `safeDrawing` 内缩。）

- [ ] **Step 3：** 让 `deckSpace` 在满宽时为 0：

```kotlin
val deckSpace = if (stacked && !overlayChrome && !compactWide) stackedDeckHeightPx.toFloat() else 0f
```

- [ ] **Step 4：** 确认 `frame` 计算在满宽时走 `fittedPreviewViewport(paneWidth, paneHeight, displayRatio)`（此时 `paneWidth/Height` 即全窗口）。若 `reservedPreviewViewport` 因 `reserve` 仍缩小，满宽分支直接调用 `fittedPreviewViewport`，不经 `reservedPreviewViewport`。

- [ ] **Step 5：** 运行 driver 构建冒烟（无截图断言）：

Run: `tools/compose-driver.sh start CapturePortrait`
Expected: 打印 `ready`，无崩溃。

- [ ] **Step 6：** 提交。

```bash
git add app/src/main/java/com/librestatic/opencinecam/capture/CaptureSurface.kt
git commit -m "feat(capture): 竖屏预览占满窗口宽度"
```

### Task 4：Chrome 视口走全窗口映射、deck 高度归零

**Files:**
- Modify: `app/src/main/java/com/librestatic/opencinecam/capture/AdaptiveCaptureChrome.kt:437-438, 506-534`

- [ ] **Step 1：** 计算 `val compactWide = usesFullWindowPreview(layoutFamily, settings.translucentChrome)`（复用 Task 2 的纯函数，保证与 `CaptureSurface` 判定一致；`compact` 见 `:407`）。

- [ ] **Step 2：** `onStackedDeckHeight` 对满宽返回 0：

```kotlin
onStackedDeckHeight(if (stackedFamily && overlayViewfinderScale == null && !compactWide) stableDeckHeightPx else 0)
```

- [ ] **Step 3：** 取四边 inset（与 overlay 分支 `:506-534` 同样的 `safeInsets.getLeft/ getTop/ getRight/ getBottom` + `extraTop`），用 Task 0 的纯函数算出 chrome 坐标视口：

```kotlin
val unionLeft = safeInsets.getLeft(density, layoutDirection).toFloat()
val unionTop = (safeInsets.getTop(density) + extraTopPx).toFloat()
val unionRight = safeInsets.getRight(density, layoutDirection).toFloat()
val unionBottom = safeInsets.getBottom(density).toFloat()
compactWide -> chromeWideViewport(width, height, ratio, unionLeft, unionTop, unionRight, unionBottom)
```

（`extraTopPx` 即 `statusBarClearance()` 换算后的像素，overlay 分支已有同款变量，复用。）**不要**把内缩 `width/height` 直接喂给 `fittedPreviewViewport`。

- [ ] **Step 4：** 运行 driver 冒烟并截图：

Run: `tools/compose-driver.sh start CapturePortrait && tools/compose-driver.sh screenshot portrait-169`
Expected: 生成截图；画面左右无黑边（肉眼初检）。

- [ ] **Step 5：** 提交。

```bash
git add app/src/main/java/com/librestatic/opencinecam/capture/AdaptiveCaptureChrome.kt
git commit -m "feat(capture): compact 竖屏 viewfinder 视口走全窗口映射"
```

## Chunk 3：底部拆分与顶部贴顶

### Task 5：底部一拆为二（参数/模式随 chromeVisible，REC 常显）

**Files:**
- Modify: `app/src/main/java/com/librestatic/opencinecam/capture/AdaptiveCaptureChrome.kt:946-993`

背景：现有 deck 整段被 `AnimatedVisibility(visible = chromeVisible)` 包裹（`:946-947`），而 `chromeVisible = !recording || manualReveal || inspector`（`:413`），所以录制时 REC 也随之隐藏。要让停止键常显，compact 分支必须与这段 `AnimatedVisibility` 解耦。

- [ ] **Step 1：** 先读 `:946-993` 的实际作用域（Box/ColumnScope）与 `stableDeckHeightPx` 用法，确认 compact 分支外层结构。

- [ ] **Step 2：** 让 compact 走独立分支：参数栏 + 模式行放进 `AnimatedVisibility(visible = chromeVisible)`，`PortraitCaptureTransport` 放在其外面、始终组成同一贴底 Column。

```kotlin
if (compact) Column(
    Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    // 参数栏 + 模式：随 chromeVisible 显隐（录制时整段收起）。
    AnimatedVisibility(visible = chromeVisible) {
        Column(
            Modifier.fillMaxWidth().background(Panel).padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (hinge) OperatorButtonRow(state, settings)
            presets()
            CaptureHeldSlots(state, unlock, Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                CaptureSlotStrip(slots, activeSlot, onSlot)
            }
            if (settings.modeSelectorStyle == ModeSelectorStyle.DIAL) ModeDial(state, binder, onOpenSheet = openModeSheet)
            else CaptureModeButton(modeName, openModeSheet)
        }
    }
    // REC：常显，不受 chromeVisible 影响；空闲为录制键，录制中为停止键（CaptureButton 内部状态）。
    PortraitCaptureTransport(
        state, binder, settings,
        onOpenMedia = onOpenMedia,
        panelBackground = false,
        onShowMonitoring = { togglePane(CapturePane.Monitor) },
    )
}
```

要点：`PortraitCaptureTransport`（`CaptureTransport.kt:121`）内部的 `CaptureButton`（`:142`）在 recording 时已渲染为停止键，无需改 transport；只是不能让它随 `chromeVisible` 隐藏。外层 deck 的 `AnimatedVisibility(visible = chromeVisible)` 仅对非 compact 分支生效。

- [ ] **Step 3：** 运行 driver，截图核对 16:9 底部排布（贴底 Column 高度超下留白时向上溢到画面下缘属预期，必要时调 padding / 面板 alpha 让参数栏尽量落在留白）：

Run: `tools/compose-driver.sh reset CapturePortrait && tools/compose-driver.sh screenshot portrait-bottom`
Expected: 参数栏贴下留白、模式 + REC 在下方；画面主体不被压；16:9 下整体轻微上溢可接受。

- [ ] **Step 4：** 录制态核对（无需 reveal，停止键应常显）：

Run: `tools/compose-driver.sh reset CaptureRecording && tools/compose-driver.sh screenshot portrait-recording`
Expected: 参数与模式隐藏，**停止键可见**（常显浮层）。

- [ ] **Step 5：** 提交。

```bash
git add app/src/main/java/com/librestatic/opencinecam/capture/AdaptiveCaptureChrome.kt
git commit -m "feat(capture): 竖屏底部参数与模式随显隐、REC 常显"
```

### Task 6：顶部工具行贴安全区上缘

**Files:**
- Modify: `app/src/main/java/com/librestatic/opencinecam/capture/AdaptiveCaptureChrome.kt:751-762`（仅在需要时）

说明：chrome 根仍保留 `.windowInsetsPadding(WindowInsets.safeDrawing).padding(top = extraTop)`（`:391-396`），顶栏本来就在安全区内。满宽预览只是把画面映射到 chrome 坐标铺到窗口，顶栏位置不变，**不得**再叠加一层 `windowInsetsPadding`（会双内缩）。

- [ ] **Step 1：** 不改根内缩。确认 `CaptureTopBar`（`:759`）在现有安全区父容器内、`align(Alignment.TopCenter)` 正常；如需避让挖孔，`extraTop = statusBarClearance()` 已覆盖。
- [ ] **Step 2：** 仅当截图显示顶栏压到状态栏 / 挖孔时才微调 `padding(top = …)`，不要新增整体 `safeDrawing` padding。
- [ ] **Step 3：** driver 截图核对顶部不重叠：

Run: `tools/compose-driver.sh screenshot portrait-top`
Expected: 工具行在状态栏之下，不压画面内容。

- [ ] **Step 4：** 提交（仅当本任务产生改动）。

```bash
git add app/src/main/java/com/librestatic/opencinecam/capture/AdaptiveCaptureChrome.kt
git commit -m "feat(capture): 竖屏顶部工具行贴安全区上缘"
```

### Task 7：命中收窄到画面矩形

**Files:**
- Modify: `app/src/main/java/com/librestatic/opencinecam/capture/AdaptiveCaptureChrome.kt:554-583`（仅当验证失败）

- [ ] **Step 1：** 确认坐标同源：`pictureViewport` / `frameVisibleArea` 均来自 Task 4 的 `chromeWideViewport`（chrome 内缩坐标），而 `viewfinder-interaction-surface`（`:556` `matchParentSize()`）的 `pointerInput` 也在同一 chrome 内缩坐标内，所以 `frameVisibleArea.contains(position)` 自洽，无需改命中盒。在验证里断言「留白点按不对焦」。
- [ ] **Step 2：** 若 driver 验证发现落点偏移（对焦出现在错误位置），先核对 Task 4 传入的 inset 是否与 `pointerInput` 所在作用域的 inset 一致；仍不对再调整命中矩形。避免在坐标未验证前盲改。
- [ ] **Step 3：** 提交（有代码改动时）。

```bash
git add app/src/main/java/com/librestatic/opencinecam/capture/AdaptiveCaptureChrome.kt
git commit -m "fix(capture): 竖屏满宽下 tap 对焦命中跟随画面矩形"
```

## Chunk 4：驱动画面、文档与验证

### Task 8：新增驱动画面并截图核对多画幅

**Files:**
- Modify: `app/src/test/java/com/librestatic/opencinecam/driver/DriverScreens.kt:210`

- [ ] **Step 1：** 让 `CapturePortrait` 走真实 16:9 竖屏比例，并新增 4:3 与 2.39 画面：

```kotlin
@Composable fun CapturePortrait() = CaptureChrome(driverCaptureState(), previewAspectRatio = 9f / 16f)

@Composable fun CapturePortraitFourThree() = CaptureChrome(driverCaptureState(), previewAspectRatio = 3f / 4f)

@Composable fun CapturePortraitScope() = CaptureChrome(driverCaptureState(), previewAspectRatio = 1f / 2.39f)
```

- [ ] **Step 2：** 逐一渲染并截图：

```bash
tools/compose-driver.sh start CapturePortrait && tools/compose-driver.sh screenshot p-169
tools/compose-driver.sh reset CapturePortraitFourThree && tools/compose-driver.sh screenshot p-43
tools/compose-driver.sh reset CapturePortraitScope && tools/compose-driver.sh screenshot p-239
```

Expected：16:9 → 左右零黑边、上下留白；4:3 → 左右零黑边、上下留白更大；2.39 → 左右黑边（回退），上下贴边。

- [ ] **Step 3：** 检查留白区点按不触发对焦（可检查的断言）：

```bash
# 先记录画面外（画面 frame 之上的留白）坐标的语义树，再点同一坐标。
tools/compose-driver.sh tree
tools/compose-driver.sh click x=205 y=20      # 16:9 顶部留白内、画面之外
tools/compose-driver.sh tree
```

Expected：两次 `tree` 中均**不出现** `tap-focus-reticle`（对焦准星）节点；截图也无准星。

- [ ] **Step 4：** 提交。

```bash
git add app/src/test/java/com/librestatic/opencinecam/driver/DriverScreens.kt
git commit -m "test(driver): 新增竖屏 16:9 / 4:3 / 2.39 取景画面"
```

### Task 9：更新架构文档

**Files:**
- Modify: `docs/architecture.md:21`

- [ ] **Step 1：** 把「Default preview is aspect-fit with visible letterbox」一句改为说明：compact 竖屏采用宽度优先的 aspect-fit、留白位于上下（参数栏压进下留白）、超宽画幅回退左右留边，且不裁切；录制时 REC 常显。

- [ ] **Step 2：** 提交。

```bash
git add docs/architecture.md
git commit -m "docs: 记录竖屏满宽取景的默认行为"
```

### Task 10：全量验证

- [ ] **Step 1：** 单测：

Run: `./gradlew :app:testDebugUnitTest --tests "com.librestatic.opencinecam.capture.*"`
Expected: BUILD SUCCESSFUL。

- [ ] **Step 2：** 静态检查：

Run: `./gradlew staticAnalysis`
Expected: 无新增 ktlint / detekt 问题。

- [ ] **Step 3：** Compose Driver 回归截图：16:9 / 4:3 / 2.39 / 录制，设备 `phone`；确认左右零黑边、底部不压主体、录制时停止键常显、留白点按不对焦（Task 8 Step 3 的准星断言）。

- [ ] **Step 4：** 设备验证（真机）：`SurfaceView` 预览、edge-to-edge 挖孔 / 手势条、tap-to-focus 落点、录制时控件显隐（见 `docs/device-validation.md`）。

- [ ] **Step 5：** 提交验证记录（若有）。

```bash
git commit -am "test(capture): 竖屏满宽取景验证记录"
```

---

## 风险与依赖

- **Task 0 / Task 4 的坐标映射是硬前提**：chrome 内缩尺寸不能直接喂 `fittedPreviewViewport`；必须走 `chromeWideViewport`（内缩尺寸 + inset 反推全窗口再平移）。overlay 分支 `:506-534` 是参照。
- **Task 5 的 stop 常显**：已与用户确认。compact 分支必须与 `AnimatedVisibility(visible = chromeVisible)` 解耦，否则录制时 `CaptureButton` 的停止键会被一起隐藏（`chromeVisible = !recording || …`）。
- **超宽画幅（2.39）**：保持左右留边，是物理限制与设计约定。
- **范围**：仅 `COMPACT_PORTRAIT`（含外屏）；`STACKED` / `SIDE_RAILS` / `INSPECTOR` 与横屏不改。
- **视觉微调**：16:9 下留白约 91 dp，参数栏 + 模式 + REC 总高可能超过它，整体向上叠到画面下缘属预期；以 driver 截图为准确认，不裁切画面主体。
