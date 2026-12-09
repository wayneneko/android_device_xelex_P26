# Zinwa P26 (1440×1440 @ 416dpi) 方屏分屏增强架构设计规范

> **状态**：架构定稿 + 真机验证收敛（已按 P26 真机实测切换至 **方案 B：原生 `416dpi` 零重建分屏 + 对称黄金比例档位**，并闭环 4 项分割条比例持久化与防回弹加固）
> **适用设备**：Zinwa P26（`1440×1440` 1:1 方屏，`416dpi` / `density = 2.6`，逻辑尺寸 `553.8dp × 553.8dp`，内置 30 键电容触控实体全键盘）
> **涉及仓库**（均位于 `p26-lab` 个人分支，**零上游仓库污染**）：
> - `device/xelex/P26`（RRO Overlays：`FrameworksResDevice`、`SystemUIOverlayTarget`）
> - `frameworks/base`（`core/res`、`Settings`、`libs/WindowManager/Shell`）
> - `packages/apps/BB10Launcher`（Quickstep `ISplitScreen` 桥接、双任务手势过渡与 Active Frames 分屏交互）

---

## 1. 背景与源码级痛点诊断

在 AOSP Android 16/17（LineageOS 24.0，`cp2a` 开启 `enable_flexible_two_app_split = true`、`enable_flexible_split = false`、`delegate_request_fullscreen_handling_to_shell = true`）默认分屏实现下，将 P26 的屏幕参数代入 `WindowManager/Shell` 会触发四个结构性缺陷：

1. **非对称档位被 `220dp` 最小尺寸锁死，坍缩至中线附近**：
   - `DividerSnapAlgorithm.addFlexHybridSplitTargets()` 按 `33%` 计算屏内非对称档（`0.33 × 1440 - 13 = 462px`），但随即执行 `Math.max(size33, mMinimalSizeResizableTask)`（且 WM Core `Task.adjustForMinimalTaskDimensions()` 同步强制校验该阈值）。
   - AOSP 默认 `default_minimal_size_resizable_task = 220dp`（`572px`，占屏宽 `40%`），导致 `33:67` 被迫变成 `41:59`（`572px`），与 `50:50` 中点（`707px`）仅相距 `135px`（`52dp`）。用户拖动分割条时几乎无法停留在有效非对称比例，体感上“只能 1/2 对半分”。
2. **分屏方向被死锁在“左右分屏（Left/Right）”，丧失“上下分屏（Top/Bottom）”能力**：
   - `SplitScreenUtils.isLeftRightSplit()` 使用 `maxBounds.width() >= maxBounds.height()` 判定横屏；`1440 >= 1440` 恒为 `true` 且 `smallestScreenWidthDp = 553 < 600`，导致系统永久锁定左右竖切，无法满足“上半屏满宽看 `16:9` 视频（`1440×810` 零黑边）+ 下半屏实体键盘盲打聊天”的方屏核心场景。
3. **左右 1/2 对半分单侧仅 `272dp` 宽，跌破主流 App `360dp` 排版底线**：
   - 左右 `50:50` 分屏时，单侧物理分辨率为 **`707 × 1440`**（物理长宽比 **`1 : 2.04`**，恰好等同于现代全面屏直板手机！），但在系统 `416dpi` 下逻辑尺寸仅为 `271.9dp × 553.8dp`，低于现代 Android 应用 `sw360dp` 基准线，造成 UI 严重挤压换行。
4. **物理键盘候选词栏把顶部视频顶出屏幕、非焦点侧变暗 30%，且 BB10Launcher 缺少分屏支持**：
   - 在上下分屏底部聊天输入时，`LatinIME` 的薄候选词栏（`~48–60dp`）会触发 `SplitLayout.ImePositionProcessor` 计算负向 `mTargetYOffset`（约 `-130px`），不仅**将上半屏视频顶部 `130px` 推出屏幕外**，还会隐藏并锁死分割条手柄；同时 `config_dimNonImeAttachedSide = true` 会给另一侧视频盖上 `30%` 黑色遮罩。
   - `config_supportsNonResizableMultiWindow = 0` 默认阻止 `< 600dp` 设备将 `resizeableActivity="false"` 的国内主流应用拖入分屏。
   - `BB10Launcher` 尚未消费 `ISplitScreen` Binder，且 `BB10RecentsTransitionController` 在双窗口分屏上滑回桌面时会将左右两个应用与分割条全部按 `1440×1440` 全屏拉伸叠压。

---

## 2. 核心产品决策（已对齐）

| 维度 | 选定方案 |
| :--- | :--- |
| **新发起分屏的默认策略（方案 B）** | **记忆当前用户上次使用的分屏方向（`Settings.Secure.SQUARE_SPLIT_ORIENTATION`），全程保持原生 `416dpi` 零 `CONFIG_DENSITY` 重建**；首次默认 **「左右分屏（`50:50`）」**，通过胶囊菜单对称一键切换 **`68:32`（左主屏 `372dp >= 360dp`）** 与 **`32:68`（右主屏 `372dp >= 360dp`）**，消除微信（`MMResources` 进程级 `DisplayMetrics` 缓存）等国内应用在局部 Task DPI 覆盖下白屏重建却不缩放的缺陷。 |
| **分屏操控交互载体** | **放大版平行轴向分割条触控快捷胶囊菜单（`56dp` 胶囊厚度、`48dp` 大触控按钮 + `12dp` 防拖拽误判光环）**；暂不绑定全局物理键盘快捷键，确保与 `LatinIME` 的 30 键 `Alt` 符号输入零冲突。 |
| **BB10Launcher 发起与手势** | **双路径发起 + 完整分屏对管理 + 比例感知徽章**：① 卡片菜单点击「分屏显示」（可点选另一张运行卡片，或左滑到应用网格/文件夹/键盘搜索点选任意 App 组合分屏）；② 长按拖拽一张卡片叠放到另一张卡片上直接拼合分屏；③ 修复分屏态底部上滑回 Active Frames 的双窗口比例缩放过渡、按实时比例渲染双窗徽章（`SplitPairBadgeView`），并支持点击 100% 原比例（含自由悬停 `SNAP_TO_NONE`）恢复完整分屏对与一键解除分屏。 |
| **零副作用基线不变量** | 所有框架与 WM Shell 增强逻辑统一受控于 RRO 布尔开关 `config_squareSplitEnhancementsEnabled`（`frameworks/base` 默认 `false`，仅在 `device/xelex/P26` overlay 中开启），关闭时 100% 等价于原生 AOSP 行为。 |

---

## 3. 系统架构与分阶段详细设计（含对抗性审计加固契约）

### Phase 1：方屏基础解禁、多档黄金吸附、自由悬停与物理键盘薄候选栏协同

#### 3.1.1 框架资源与 P26 RRO 配置
1. **`frameworks/base/core/res/res/values/config.xml` & `symbols.xml`**（默认关闭，零副作用）：
   - `<bool name="config_squareSplitEnhancementsEnabled">false</bool>`
   - `<integer name="config_squareSplitCompactTargetSwDp">360</integer>`
2. **`device/xelex/P26/resource-overlay/FrameworksResDevice/res/values/`**（`targetPackage="android"`, `priority="600"`）：
   - `config.xml`：`config_squareSplitEnhancementsEnabled = true`、`config_supportsNonResizableMultiWindow = 1`
   - `dimens.xml`：`<dimen name="default_minimal_size_resizable_task">152dp</dimen>`（必须严格使用 `dp` 单位以满足 `DisplayContent` 启动校验；`416dpi` 下约 `395px`，同时解禁 `DividerSnapAlgorithm` 与 WM Core `Task.adjustForMinimalTaskDimensions`）
3. **`device/xelex/P26/resource-overlay/SystemUIOverlay/`**（Soong 模块名 `SystemUIOverlayTarget`，`targetPackage="com.android.systemui"`，在 `AndroidManifest.xml` 补齐 `android:priority="600"`）：
   - `res/values/config.xml`：`<bool name="config_dimNonImeAttachedSide">false</bool>`（已通过 `aapt2` 验证 WM Shell 资源合并进 `com.android.systemui` 且动态读取；打字时另一侧视频保持 100% 原亮度）

#### 3.1.2 方屏专属黄金档位与磁吸自由悬停（`DividerSnapAlgorithm`、`MagneticDividerUtils`、`SplitScreenFullscreenRequestHandler`）
当 `config_squareSplitEnhancementsEnabled == true` 时，保持 `DividerSnapAlgorithm.mTargets` **5 个非关闭锚点（共 7 个 `SnapTarget`）的对称奇数结构**，确保 `mMiddleTarget` 恒为 `SNAP_TO_2_50_50`，且所有预设档位均为合法的 `@PersistentSnapPosition`（天然兼容 Recents 比例保存恢复、`FlexHybridParallaxSpec` 无暗化区间以及视频播放器全屏切换按钮）：

- **左右分屏（Left/Right）5 档锚点**：
  1. `SNAP_TO_2_10_90`（`~10%` 边缘抽屉悬停，配合 `OffscreenTouchZone` 单击乒乓对调主副应用）
  2. `SNAP_TO_2_33_66`（方屏优化比例 **`32 : 68`**，主侧宽度 `~960px` = **`369dp >= 360dp`**，即使关闭紧凑 DPI 也能获得完整单栏手机排版；副侧 `~454px` = `175dp`）
  3. `SNAP_TO_2_50_50`（`50 : 50` 对称双屏，`707px : 707px`）
  4. `SNAP_TO_2_66_33`（**`68 : 32`**，左侧主屏 `369dp`）
  5. `SNAP_TO_2_90_10`（`~90%` 边缘抽屉悬停）
- **上下分屏（Top/Bottom）5 档锚点（第 4 档原生融合 `16:9` 满宽零黑边观影位）**：
  - 几何原因：在 `1440×1440` 上，精确 `16:9` 顶屏位（真实状态栏 `realStatusBarTop + 810 ≈ 884px`）与传统 `67:33`（`909~927px`）仅相距 `25~43px`（`10~16dp`），若并存会导致磁吸井互相吞噬，且在三键导航下若误用 `SplitLayout.updateLayouts()` 膨胀后的 `largerInsets`（`125 + 810 = 935px`）会越过 `secondLastSplitTarget` 导致下半屏聊天窗被 `FlexHybridParallaxSpec` 误变暗。
  - 因此在方屏**上下分屏**模式下，传入未膨胀的真实顶部 `realStatusBarInsetTop`，将 5 档锚点直接定义为：
    1. `SNAP_TO_2_10_90`（顶部 `10%` 抽屉）
    2. `SNAP_TO_2_33_66`（顶部 **`33%` 参考资料小窗** + 底部 `67%` 主操作区）
    3. `SNAP_TO_2_50_50`（`50 : 50` 上下对半）
    4. `SNAP_TO_2_66_33`（**精确 `16:9` 满宽零黑边观影档**：`divPos = realStatusBarInsetTop + Math.round(displayWidth * 9f / 16f)`，上半屏视频画面精确 `1440×810`，下半屏保留 `~530px × 1440px` 宽敞聊天区且因本身就是 `secondLastSplitTarget`，`FlexHybridParallaxSpec` 保证 **0% 暗化**、Recents 持久化 100% 原生恢复！）
    5. `SNAP_TO_2_90_10`（底部 `10%` 抽屉）
- **屏内自由无级悬停 + 紧凑磁吸井 + 防抬手微速度回弹（`[secondSplitTarget, secondLastSplitTarget]`）**：
  - 在 `SplitScreenUtils.allowOffscreenRatios(Resources)` 中对 `config_squareSplitEnhancementsEnabled` 豁免 `!isLargeScreen(res)` 限制，防止用户在系统显示设置中调小「显示大小」（`smallestScreenWidthDp >= 600dp`）时 5 档锚点坍缩为 3 档并丢失自由悬停区间。
  - 在 `MagneticDividerUtils.kt` 中，当方屏增强开启时，将屏内锚点磁吸依附半径从 `56.dp`（`145px`）收窄为 **`20.dp`（`~52px`）**，释放锚点之间的线性 1:1 自由拖拽区间，消除弹簧把手指强拉离目标位的问题。
  - 在 `DividerSnapAlgorithm.calculateSnapTarget(position, velocity, hardToDismiss)` 中，当分割条位于屏内自由悬停区 `(mSecondSplitTarget.position, mSecondLastSplitTarget.position)` 时，将触发跨档弹射的最小速度阈值从 AOSP 默认 `400 dp/s` 提升至 **`1400 dp/s`**（`SQUARE_ONSCREEN_FLING_VELOCITY_DP_PER_SECOND`），彻底消除正常手指松开时的微速度（`400~900 dp/s`）把自由悬停误弹回 `50:50`（`707px`）的问题，同时保留快速大幅甩动跨档能力。
  - 在 `DividerSnapAlgorithm.snap(position, hardDismiss)` 中（被 `calculateSnapTarget` 与 `calculateNearestSnapPosition` 共同调用，确保 `mSplitState.get() == calculateCurrentSnapPosition()` 恒成立，绝不触发 `SplitLayout:514` / `StageCoordinator:2700` 的 `Log.wtf`）：
    - 当 `secondSplitTarget.position < position < secondLastSplitTarget.position` 且与任一锚点距离 `> 20dp` 时，返回 `SnapTarget(position, SNAP_TO_NONE)` 原地自由悬停；否则吸附至最近锚点。
  - **全链路比例持久化与自由悬停恢复（`SplitLayout` & `StageCoordinator`）**：
    - 在 `SplitLayout.snapToTarget` 与 `flingDividerToCenter` 中严格先执行 `mSplitState.set(...)` 再调用 `setDividerPosition(..., true)`，并在 `StageCoordinator.onLayoutSizeChanged` 与 `switchSplitPosition` 中同步调用 `updateRecentTasksSplitPair()`，确保每次拖拽调比、胶囊快切或主副换位立即刷新 `RecentTasksController` 中的 `SplitBounds`。
    - 在 `SplitLayout` 中持久化最近一次有效非关闭分割比例 `mLastCustomDividerFraction`（`0f..1f`，跨越 `release()` / `resetDividerPosition()` 保留）；当从桌面 Active Frames / Recents 或视频全屏恢复 `snapPosition == SNAP_TO_NONE` 分屏对时，`SplitLayout.setDivideRatio(SNAP_TO_NONE)` 精确按 `Math.round(mLastCustomDividerFraction * totalSpan)`（安全钳制于 `[firstSplitTarget, lastSplitTarget]`）恢复原悬停像素位并同步 `mSplitState`。
  - 在 `SplitScreenFullscreenRequestHandler.kt` 中，当方屏增强开启时允许 `snapPosition == SNAP_TO_NONE` 进出应用内全屏并按原悬停比例恢复。
  - 严禁调用 `mSplitState.getCurrentLayout()` / `SplitSpec.getSpec()`（规避上游 `SplitSpec.java:159` 未启用的死代码坐标缺陷）。

#### 3.1.3 物理键盘薄候选词栏零位移与分割条可交互性（`SplitLayout.ImePositionProcessor`）
- 在 `SplitLayout.ImePositionProcessor.onImeStartPositioning()` 中，**在计算 `needOffset` 之前**判定薄候选词栏：
  ```java
  final int imeHeight = Math.abs(mEndImeTop - mStartImeTop);
  final boolean isThinImeBar = mSquareSplitEnhancementsEnabled && mImeShown
          && imeHeight <= mThinImeThresholdPx; // 96dp (~250px)
  ```
- 当 `isThinImeBar == true` 时：
  1. **强制 `needOffset = false`（`mTargetYOffset = 0`）**：底部聊天应用通过常规 `WindowInsets.Type.ime()` 自动上推输入框避让薄候选词条，**绝不整体上移 `SplitLayout` 把顶部 `16:9` 视频画面顶出屏幕外**；
  2. **保持 `setDividerInteractive(true, false, "thinImeBar")`**：分割条手柄保持可见、可拖拽、可点开胶囊菜单。

---

### Phase 2：原地【左右 ⇄ 上下】零重建热切换、对称黄金比例快切与放大版分割条快捷胶囊菜单（方案 B）

#### 3.2.1 多用户隔离的方向状态持久化（`Settings.Secure` + `ShellController.UserChangeListener`）
- 在 `android.provider.Settings.Secure` 定义隐藏键（`@hide`，**不加 `@Readable`**）：
  - `SQUARE_SPLIT_ORIENTATION = "square_split_orientation"`：`0` = 左右分屏（默认），`1` = 上下分屏。
  - `SQUARE_SPLIT_COMPACT_VIEWPORT = "square_split_compact_viewport"`（保留键值与 `SplitLayout` API 签名兼容，方案 B 下运行时 `isCompactViewportEnabled()` 恒为 `false`）。
- **跨模块可见性与多用户切换同步**：
  - `WindowManager-Shell` 不依赖 `SystemUI-core` 的 `UserTracker`，统一使用 WM Shell 原生 `ShellController.addUserChangeListener(UserChangeListener)` 获取 `onUserChanged(int newUserId, Context userContext)`。
  - 内存缓存当前 `mCurrentUserId` 的方向偏好，写入走 `@ShellBackgroundThread` 的 `Settings.Secure.putIntForUser(...)`（忽略自身写入触发的 `ContentObserver` 回环）；当 `User 0 -> User 10` 切换或新进入分屏时，立即按当前 `mCurrentUserId` 的偏好同步 `mIsLeftRightSplit`。

#### 3.2.2 方案 B：原生 `416dpi` 零重建分屏 + 对称 `68:32` / `32:68` 完整手机视口（真机实测演进决策）
- **为什么从运行时 `312dpi` Stage 覆盖收敛至方案 B**：
  1. **国内超级应用进程级 `DisplayMetrics` 缓存免疫**：P26 真机实测发现，微信（`com.tencent.mm` 的 `MMResources`）在进程启动时缓存Application/Display 级 `416dpi` `DisplayMetrics` 并强行覆盖 Activity `Resources`；对 `StageRootTask` 单独注入 `wct.setDensityDpi(token, 312)` 会触发微信 Activity 耗时 `~583ms` 销毁重建（白屏遮罩闪烁），但重建后文字与控件依旧按 `416dpi` 渲染，零视觉收益。
  2. **原生 `416dpi` 下 `68:32` / `32:68` 天然满足 `sw >= 360dp`**：在 `1440×1440 @ 416dpi`（分割条 `26px`）下，`68:32`（`967px : 447px`）与 `32:68`（`447px : 967px`）让主阅读侧在原生 `416dpi` 下即拥有 **`371.9dp >= 360dp`** 的完整标准直板手机宽度，副侧 `447px`（`172dp`）可同时保持信息流/参考窗常驻。
  3. **全生命周期零 `CONFIG_DENSITY` 重建**：`SplitLayout.getEffectiveStageDpi()` 恒返回 `Configuration.DENSITY_DPI_UNDEFINED`，无论是发起分屏、拖拽调比、`68:32 ⇄ 32:68` 快切、原地 `左右 ⇄ 上下` 翻转还是退出分屏，均无任何 `CONFIG_DENSITY` Activity 重启，切换丝滑顺畅；同时保留 `StageTaskListener.resetBounds` 与退出路径上的防御性 `DENSITY_DPI_UNDEFINED` 清理，确保任何历史状态 100% 干净自愈。

#### 3.2.3 原地【左右 ⇄ 上下】运行时轴向热切换（`SplitLayout` & `StageCoordinator`）
在 `StageCoordinator.toggleSplitOrientation()` 中按严格事务顺序执行：
1. **并发动画防护**：若 `mSplitLayout.isCurrentlySwapping() || mSplitLayout.isCurrentlyDividerFlinging()`，直接安全早退（绝不中途 `cancel()` `mSwapAnimator`，避免 `StageCoordinator.switchSplitPosition` 挂载在 `Integer.MAX_VALUE` 层的 `TouchInterceptLayer` 泄漏锁死全屏触控，或 `onAnimationEnd` 覆写旧 `dividerPos`）。
2. **IME 与交互态干净复位**：调用胶囊菜单 `hide()`；若 `mImePositionProcessor` 存在残留状态，调用复位并显式恢复 `setDividerInteractive(true, false, "toggleOrientation")` 与 `setExcludeImeInsets(false)`、归零 `setLayoutOffsetTarget(0, 0)`（防止 `SplitWindowManager.release()` 把 `mLastDividerInteractive = false` 继承到新轴向分割条导致分割条永久失灵）。
3. **翻转轴向、重建布局与分割条窗口**：
   - 切换 `mIsLeftRightSplit = !mIsLeftRightSplit` 并异步持久化到当前用户 `Settings.Secure`；
   - 通知 `mStatusBarHider.onLeftRightSplitUpdated(mIsLeftRightSplit)`；
   - 更新 `DividerSnapAlgorithm` 与 `SplitSpec`，映射目标档位（`10:90` / `50:50` / `90:10` 保持同名档位；其余落位 `50:50`，清空 `mContentBounds` 以强制写入新 Bounds 与 `effectiveStageDpi`）；
   - 重建 `SplitWindowManager`（不立即裸刷子应用裁剪面，交由下一步 Resize Transition 同步）。
4. **Resize Transition 平滑过渡 + Recents 配对同步**：
   - 组装包含双 Stage 新 `Bounds`、`DensityDpi`、`SmallestScreenWidthDp`、`ScreenSizeDp` 的 `WindowContainerTransaction`，通过 **`mSplitTransitions.startResizeTransition(...)`**（启用 `SplitDecorManager` 过渡遮罩消除 `312dpi ⇄ 416dpi` Activity 重建白闪）原子执行；
   - 同步调用 **`updateRecentTasksSplitPair()`** 与 `sendOnBoundsChanged()`，使 `RecentTasksController` 中的 `SplitBounds`（含 `appsStackedVertically`）立即更新。

#### 3.2.4 放大版平行轴向分割条快捷胶囊菜单（`DividerResizeMenu.kt`、`DividerView.java`、`SplitWindowManager.java`）
- **平行轴向大触控零裁切布局**：
  - 胶囊条沿分割条**平行方向**居中排布（厚度 **`56dp`**、内含 4 个 **`48dp × 48dp`** 大触控按钮，`24dp` 图标、`4dp` 间距、`6dp` 内边距，长约 `216dp`）：左右分屏时为竖向圆角胶囊（居中于 `y = 720px`），上下分屏时为横向圆角胶囊（居中于 `x = 720px`）。即使分割条停在 `10:90` 或 `90:10` 极限边缘，菜单依然 100% 位于屏幕正中不裁切。
  - **左右分屏对称 4 键**：
    1. 「🔄 切上下」（原地切换为上下分屏）
    2. 「⇄ 换位置」（左右主副应用动画互换）
    3. 「📐 左大右小 `68:32`」（直达 `SNAP_TO_2_66_33` 高亮；已在该档时再点恢复 `50:50`）
    4. 「📐 左小右大 `32:68`」（直达 `SNAP_TO_2_33_66` 高亮；已在该档时再点恢复 `50:50`）
  - **上下分屏 4 键**：
    1. 「🔄 切左右」（原地切换为左右分屏）
    2. 「⇄ 换位置」（上下主副应用动画互换）
    3. 「🎬 `16:9` 观影」（直达 `SNAP_TO_2_66_33` 精确满宽 `1440×810` 零黑边观影位高亮；再点恢复 `50:50`）
    4. 「📐 `33:67` 参考档」（直达 `SNAP_TO_2_33_66` 顶部小窗参考位高亮；再点恢复 `50:50`）
- **触控拦截与 `12dp` 防误拖光环加固**：
  - 在 `DividerView` 中将胶囊展开态窗口扩展与触控热区按 **`56dp` 胶囊外框 + 四周 `12dp` 防误判光环** 注入 `mSplitWindowManager.setTouchRegion(...)`：当菜单展开且手指落在胶囊或 `12dp` 边缘光环内时，拦截分割条拖拽事件以吸收手指微滑，彻底解决按钮边缘误变成拖动分割条导致点按失灵的问题；点击光环外侧仍正常立即收起胶囊。
  - 在 `DividerView.onInterceptTouchEvent()` 中拦截 `!mInteractive`，并在 `DividerView.setInteractive(false, ...)` 与 `StageCoordinator.onKeyguardStateChanged()` 中立即调用 `hideImmediate()`，杜绝过渡动画期间或锁屏下子按钮仍可被点击。

---

### Phase 3：BB10Launcher 分屏全链路集成（发起、拖拽拼合、手势上滑过渡、恢复与解除）

> 已验证 `packages/apps/BB10Launcher/Android.bp` 已链接 `SystemUISharedLib`、`WindowManager-Shell-aidls`、`WindowManager-Shell-shared`，且拥有 `platform` 签名及 `MANAGE_ACTIVITY_TASKS`、`START_TASKS_FROM_RECENTS`、`INTERACT_ACROSS_USERS` 权限。

#### 3.3.1 Quickstep `ISplitScreen` 桥接与 `GroupedTaskInfo` 解析（`BB10QuickstepService`、`BB10SystemUiBridge`、`RecentTasksRepository`）
1. 在 `BB10QuickstepService.onInitialize(params)` 提取 `ISplitScreen.Stub.asInterface(params.getBinder(ISplitScreen.DESCRIPTOR))` 注入 `BB10SystemUiBridge`；当 `IRecentTasks` 连接就绪时注册 `IRecentTasksListener` 并触发 `RecentTasksRepository.refreshNow()`（冷启动尚未绑定前自动回退 `atm.getRecentTasks(...)`）。
2. **精确适配 Android 16/17 `GroupedTaskInfo`（规避 `TYPE_MIXED` 异常与主副反转陷阱）**：
   - `IRecentTasks.getRecentTasks(...)` 返回 `com.android.wm.shell.shared.GroupedTaskInfo[]`（内部封装 `android.app.TaskInfo`，重构 `resolveTaskTitle` 接收 `TaskInfo`）；
   - 遍历时先处理/解包 `TYPE_MIXED`、跳过 `TYPE_DESK`，仅对 `isBaseType(TYPE_SPLIT)` 读取 `splitBounds`；
   - **主副位置铁律**：`GroupedTaskInfo.taskInfo1/2` 按最近焦点顺序排列而非左右/上下位置排列！恢复分屏对时**必须严格使用 `splitBounds.leftTopTaskId` 与 `splitBounds.rightBottomTaskId` 搭配 `SPLIT_POSITION_TOP_OR_LEFT` 和 `splitBounds.snapPosition`**，绝不传 `taskInfo1/2` 导致主副位置被意外颠倒。
3. **后台单卡关闭防悬空清理**：
   - 当用户在 Active Frames 点击某张处于后台分屏配对中的卡片右上角 `×` 关闭单任务时，除调用 `atm.removeTask(taskId)` 外，同步调用 `ISplitScreen.exitSplitScreen(INVALID_TASK_ID)`（并在 `StageCoordinator.onChildTaskStatusChanged` 兜底清理后台半空 Stage），防止剩余单任务被留在 `312dpi` 的 `mMainStage` 中导致下次点击报“不支持分屏” Toast。

#### 3.3.2 Active Frames 发起路径 1：卡片菜单「分屏显示」+ 全入口选伴模式
1. 在 `LauncherActivity.showActiveFrameMenu(task)` 新增「分屏显示」，并在 `ILauncherProxy.enterStageSplitFromRunningApp(displayId, leftOrTop)` 中通过 `mainHandler.post` 识别当前非桌面/非锁屏前台任务（记录 `desiredPosition = leftOrTop ? SPLIT_POSITION_TOP_OR_LEFT : SPLIT_POSITION_BOTTOM_OR_RIGHT`），统一进入 **BB10 分屏选伴模式**（顶部显示悬浮引导条 + `[取消]`，若待配对源任务中途被移除则自动退出选伴模式）。
2. **统一收口所有应用启动入口**：
   - 点选另一张 Active Frames 卡片 B：调用 `ISplitScreen.startTasks(taskA.taskId, Bundle(), taskB.taskId, Bundle(), desiredPosition, SNAP_TO_2_50_50, null, instanceId)`。
   - 在 `launchAppViaHome(entry)` 统一拦截（同时覆盖 **App Grid 图标、文件夹弹窗 `FolderOverlayView`、以及实体键盘直接打字搜索 `UniversalSearchOverlayView`**！）：
     - **参数铁律**：`ISplitScreen.startIntentAndTask(pendingIntent, userId1, options1, taskId, options2, sidePosition, snapPosition, ...)` 中 `pendingIntent` 固定进入 `sidePosition`（而 `taskId` 进入另一侧），故当 `taskA` 在左/上时 **`sidePosition` 必须传 `SPLIT_POSITION_BOTTOM_OR_RIGHT`**；`pendingIntent` 必须使用 **`PendingIntent.getActivityAsUser(context, 0, explicitComponentIntent, PendingIntent.FLAG_MUTABLE, null, entry.userHandle)`**（支持工作资料/双开用户与 `fillInIntent`），且 **`options2` 必须传非空 `Bundle()`**。

#### 3.3.3 Active Frames 发起路径 2：跨层浮起拖拽叠合拼合分屏
- **防 `ViewPager2` 抢手势与防快照重排瞬移**：
  - 长按卡片进入拖拽预备态时，**立即在 `ACTION_MOVE` 前设置 `flowPager.isUserInputEnabled = false` 及 `parent.requestDisallowInterceptTouchEvent(true)`**，杜绝横向拖卡片时触发 BB10 Hub / App Grid 翻页；
  - 若手指未超过 `dragSlop` 即松手，弹出原有 `showActiveFrameMenu(task)`；一旦移动超过 `dragSlop`，在顶层无裁切 `dragOverlayContainer`（而非 `clipChildren = true` 且会随后台 `TaskSnapshot` 刷新重置 `translationX/Y` 的 `PassportFramesLayout` 原卡片）生成半透明缩放拖拽浮层；
  - 拖至目标卡片 B 上方时高亮 BB10 青色描边（`#0092CC`），松手调用 `ISplitScreen.startTasks(taskB.taskId, Bundle(), taskA.taskId, Bundle(), SPLIT_POSITION_TOP_OR_LEFT, SNAP_TO_2_50_50, null, instanceId)`，并在结束/取消时 `finally` 恢复 `flowPager.isUserInputEnabled = true`。

#### 3.3.4 已分屏任务的恢复、原子解除分屏与底部上滑手势过渡（`BB10RecentsTransitionController.kt`）
1. **点击恢复与原子解除分屏**：
   - 点击处于分屏配对中的 Active Frame 卡片时，按 `SplitBounds` 调用 `ISplitScreen.startTasks(...)` 完整恢复双屏；
   - 长按菜单点击 **「解除分屏 / 单独全屏打开」** 时，**严禁异步并发调用 `exitSplitScreen` + `startActivityFromRecents`**（会产生竞态重入分屏），统一调用 WM Shell 原子单任务退分屏入口：**`ISplitScreen.startTasks(task.taskId, opts, INVALID_TASK_ID, null, SPLIT_POSITION_UNDEFINED, SNAP_TO_2_50_50, null, null)`**（内部走 `StageCoordinator.startSingleTask`，单事务完成退分屏、`removeSplitPair`、挂回全屏 TDA 并拉起目标任务）。
2. **修复分屏态底部上滑回桌面手势动画（`BB10RecentsTransitionController.kt`）**：
   - 在 `RunnerImpl.onAnimationStart` 中识别分屏多目标场景：分离分割条图层（`target.taskInfo == null` / `FLAG_IS_DIVIDER_BAR`）与多个 `MODE_CLOSING` 应用图层；
   - 上滑跟手预览（`applyPeekTransformAndHostStage`）期间，将左/上应用、右/下应用及分割条**按各自在 `1440×1440` 屏幕中的真实起始 `localBounds`/`screenSpaceBounds` 比例映射进 `currentAppRect` 整体协同缩放**（不再把每个半屏和 `52px` 分割条各自全屏拉伸 2× / 27× 叠压！）；
   - 松手落位 Active Frames（`settleCommitActiveFrames`）时：多关闭目标场景跳过单应用 `trySettleAutoPip`（防止另一半屏与分割条冻结在屏幕上），对两个分屏 `taskId` 同步抓取快照，并将两个窗口平滑缩回各自对应的 Active Frame 卡片槽位、分割条同步淡出。

---

## 4. 对抗性边界矩阵与验证清单（Adversarial Invariants）

| 边界场景 | 防御机制与预期不变量 |
| :--- | :--- |
| **开关关闭 / 非方屏目标** | `config_squareSplitEnhancementsEnabled == false` 时，所有 WM Shell 代码 100% 走原生 AOSP 分支，零行为差异。 |
| **方案 B 零 `CONFIG_DENSITY` 重建 + 对称 `372dp` 视口** | 原生 `416dpi` 下 `68:32` / `32:68` 两侧一键直达 `967px = 372dp >= 360dp` 标准手机布局，微信等缓存启动 `DisplayMetrics` 的应用零白屏重建、零缩放失真。 |
| **回桌面 / Recents 恢复任意比例与自由悬停** | `snapToTarget` 先更新 `mSplitState` 再触发 `onLayoutSizeChanged -> updateRecentTasksSplitPair()`，`SplitLayout` 持久化 `mLastCustomDividerFraction`，使 `68:32`、`32:68`、`16:9` 及任意 `SNAP_TO_NONE` 自由悬停比例回桌面后点击卡片 100% 原位恢复。 |
| **屏内自由拖拽松手不回弹 + 显示大小调小不坍缩** | 屏内自由区 `(secondSplitTarget, secondLastSplitTarget)` 弹射速度阈值提升至 `1400dp/s`，消除手指抬起微速度误回弹 `707px`；`SplitScreenUtils.allowOffscreenRatios` 豁免 `sw >= 600dp` 限制，防止调小系统显示大小导致 5 档坍缩。 |
| **上下分屏 `16:9` 观影 + 实体键盘盲打** | 薄候选词栏（`<= 96dp`）强制 `mTargetYOffset = 0` 且 `config_dimNonImeAttachedSide = false`：顶部 `1440×810` 视频不偏移、不变暗，分割条保持可点按，三键导航下底部聊天窗亦 0% 暗化。 |
| **自由悬停下视频全屏按钮与磁吸手感** | `MagneticDividerUtils` 屏内磁吸半径收窄至 `20dp`；`SplitScreenFullscreenRequestHandler` 放行 `SNAP_TO_NONE` 全屏进出并原比例恢复；`calculateNearestSnapPosition` 与 `calculateSnapTarget` 一致，零 `Log.wtf`。 |
| **轴向热切换防触控锁死与防白闪** | `isCurrentlySwapping/Flinging` 早退保护 `TouchInterceptLayer`；复位 `DividerInteractive`；走 `startResizeTransition` 遮罩过渡并同步 `updateRecentTasksSplitPair()`。 |
| **多用户 / 工作资料 / 应用双开** | `ShellController.UserChangeListener` 切换用户时同步分屏轴向偏好；`PendingIntent.getActivityAsUser(..., FLAG_MUTABLE, ..., entry.userHandle)` 原生兼容工作资料与双开应用分屏。 |
| **锁屏遮挡与原生 `Launcher3` 兼容** | `DividerView.onInterceptTouchEvent` + `setInteractive(false)` 自动收起并锁死胶囊按钮；切回原生 `Launcher3QuickStep` 时 WM Shell 全套分屏增强依然 100% 独立工作，无需改动 `Launcher3`。 |

---

## 5. 改动文件清单规划

1. **`device/xelex/P26`**：
   - `docs/SQUARE_SPLIT_SCREEN_DESIGN.md`（本文档）
   - `resource-overlay/FrameworksResDevice/res/values/config.xml` & `res/values/dimens.xml`
   - `resource-overlay/SystemUIOverlay/AndroidManifest.xml` & `res/values/config.xml`
2. **`frameworks/base`**：
   - `core/res/res/values/config.xml` & `core/res/res/values/symbols.xml`
   - `core/java/android/provider/Settings.java`
   - `libs/WindowManager/Shell/src/com/android/wm/shell/common/split/SquareSplitController.java`（多用户 `Settings.Secure` 分屏轴向偏好管理）
   - `libs/WindowManager/Shell/src/com/android/wm/shell/common/split/SplitScreenUtils.java`、`DividerSnapAlgorithm.java` & `MagneticDividerUtils.kt`
   - `libs/WindowManager/Shell/src/com/android/wm/shell/common/split/SplitLayout.java`、`SplitWindowManager.java`、`DividerView.java`、`DividerResizeMenu.kt`
   - `libs/WindowManager/Shell/src/com/android/wm/shell/splitscreen/StageCoordinator.java`、`StageTaskListener.java`、`SplitScreenFullscreenRequestHandler.kt`
   - `libs/WindowManager/Shell/res/`（胶囊菜单图标、尺寸与中英文文案）
3. **`packages/apps/BB10Launcher`**：
   - `src/main/java/org/p26/bb10launcher/quickstep/BB10QuickstepService.kt`、`BB10SystemUiBridge.kt`、`BB10RecentsTransitionController.kt`
   - `src/main/java/org/p26/bb10launcher/model/RecentTasksRepository.kt`、`ActiveFrameTask.kt`
   - `src/main/java/org/p26/bb10launcher/ui/activeframes/PassportFramesLayout.kt`、`ActiveFrameCardView.kt`、`LauncherActivity.kt`
   - `src/main/res/values/strings.xml` & `values-zh-rCN/strings.xml`
