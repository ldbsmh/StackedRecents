# Stacked Recents for Pixel Launcher

把 ArkUI-Project Launcher3 的「堆叠最近任务」（iOS 式卡片层叠）移植到原生 Pixel 启动器，
以 LSPosed 模块实现，**不修改 Pixel 启动器 APK**。

**与上游的关键差异**：上游只让 3 张卡参与堆叠，第 4 张起淡出至不可见。本模块
**取消了这一上限，所有任务卡都参与堆叠且完全不透明**。

- 目标：`com.google.android.apps.nexuslauncher`
- 依赖：LSPosed（API 93+）
- 验证环境：Redmi K80 / Android 17 (API 37) / Pixel Launcher 17 (907)
- 支持竖屏与横屏（横屏走 Y 轴，见下文）
- 300 项离线校验

---

## 为什么不直接反编译改 APK

上游的堆叠实现是**直接改源码**：在 `RecentsView.java` 加字段和方法、在 `TaskView.kt` 加
`stackScale` 字段和 `Alpha.Stack` 枚举项。这些都需要往已编译的类里**新增成员**，而
smali 补丁能改方法体，却加不了字段和枚举常量。硬做要重写大量常量池和字段表，维护成本
远高于收益。

模块方案复用了上游的**全部几何逻辑**，只在类外部组合，因此：

- Pixel 启动器 APK 不动，系统更新不受影响
- 只 hook 少数几个方法（见下方映射表），其余全部走原代码
- 几何计算抽成纯函数，可以离线跑单元测试（见 `test/`）

---

## 唯一的算法改动

`src/com/arkui/stackedrecents/StackPose.java`：

```java
// 上游 RecentsView.updateStackedTaskTransform()
final float scale = 1f - stackScaleStep * Math.min(3f, behind) * amount;
final float alpha = 1f - bound(behind - 2f, 0f, 1f) * amount;

// 本模块
final float scale = 1f - scaleStep * behind * amount;   // 深度无上限
final float alpha = 1f;                                  // 不再淡出
```

两处钳制是同一个限制的两个面：

| 位置 | 上游 | 本模块 |
|---|---|---|
| `Math.min(3f, behind)` | 第 4 张起不再缩小，全部停在 `scale=0.925` | 随深度持续缩小 |
| `1 - bound(behind-2, 0, 1)` | `behind=3` 时 `alpha=0`，第 4 张完全不可见 | 恒为 1，全部可见 |

`1 - e^-behind` 的位移曲线本来就是渐近的，越往后露出的边缘越窄，因此不需要额外
的深度上限来「收口」。

实测（`taskWidth=960, pageSpacing=40, spacing=0.28, scaleStep=0.025`）：

```
behind  scale    alpha   translationX
     0  1.0000   1.00         0.00
     1  0.9750   1.00      -830.09
     2  0.9500   1.00     -1767.58
     3  0.9250   1.00     -2744.58   ← 上游从这里开始淡出
     4  0.9000   1.00     -3736.12   ← 上游这里是 alpha=0
     5  0.8750   1.00     -4733.01
     8  0.8000   1.00     -7731.29
```

第一张后置卡露出 `0.177 × 卡宽`，与上游注释 "about 18%" 一致。

---

## 横屏适配

竖屏的页面沿 X 轴排列，横屏沿 Y 轴。`StackOrientation` 把这件事抽象成一个主轴模型：

| handler | 轴 | 尺寸 | 起点 | 滚动 | 位移方法 |
|---|---|---|---|---|---|
| `PortraitPagedViewHandler` | X | `getWidth()` | `getLeft()` | `getScrollX()` | `applyTranslationX` |
| `LandscapePagedViewHandler` | Y | `getHeight()` | `getTop()` | `getScrollY()` | `applyTranslationY` |
| `SeascapePagedViewHandler` | Y | 同上 | 同上 | 同上 | 同上 |

轴的映射不是猜的，是对着目标 APK 的 DEX 方法体核对的（`getPrimarySize` 调 `getHeight()`、
`getChildStart` 调 `getTop()`、`getPrimaryScroll` 调 `getScrollY()`）。

两个横屏特有的坑：

**1. 方向不能靠 fallback。** 判断"后面的卡在哪个方向"时，不能用 `getScrollForPage()`——
它返回水平页位置，横屏下每页都相同，delta 恒为 0。必须比较主轴上的实际布局位置：

```java
int here = orientation.primaryStart(child.getLeft(), child.getTop());
int next = orientation.primaryStart(nextChild.getLeft(), nextChild.getTop());
```

**2. Configuration 不能当硬开关。** 用原生横屏应用（游戏、视频）时，系统转了屏，但
Pixel 启动器进程保持竖屏 Configuration。此时 handler 已是 Landscape、`config` 仍是竖屏，
若要求两者一致就会永久禁用堆叠。所以只把它当作旋转瞬间的 500ms 宽限期，
之后以 handler 为准。

---

## 启动动画起点对齐

只把卡片挪位置是不够的：点开一张卡时，动画驱动的是**真实窗口**，它的位姿来自
`TaskViewSimulator` 而不是 TaskView。不处理的话窗口会从未堆叠的位置起飞，动画开头会跳一下。

`TaskViewSimulator.apply()` 每帧从零重建 `mMatrix`，最后在 `onBuildTargetParams()` 里
`setMatrix(mMatrix)` 提交给 SurfaceControl。本模块在 `onBuildTargetParams` 的 **before** 阶段
把卡片的堆叠位姿 post 到矩阵上：

```java
matrix.postScale(scale, scale, bounds.exactCenterX(), bounds.exactCenterY());
matrix.postTranslate(tx, 0f);
```

因为 `apply()` 每帧都会重置 `mMatrix`，这个变换**每帧只生效一次，不会累积**。

两个实现细节：

- `RemoteAnimationTarget` 是隐藏类（不在公开 SDK 里），按字符串 `findClass` 解析，
  `taskId` 字段也走反射。
- pose 表用普通 `HashMap` 而非 `WeakHashMap`：键是装箱的 `Integer`，弱引用会被立刻回收，
  导致表永远为空。改用 `HashMap` 后，每次 `update()` 用当前存活的 taskId 集合做一次
  `retainAll`，避免任务消失后残留条目。

---

## 最近任务的两个小功能（移植自 PixelLauncherEnhanced）

`RecentsExtras.java` 提供两个可选开关（独立于堆叠几何，关掉不影响堆叠）：

| 开关（Settings.System） | 作用 | 做法 |
|---|---|---|
| `launcher_stack_popup_remove_screenshot` | 隐藏「截屏」按钮 | `OverviewActionsView` 的 `onAttachedToWindow` 之后按 id `action_screenshot` 找到按钮，设 `GONE` + pre-draw 监听维持隐藏 |
| `launcher_stack_popup_disable_selection` | 隐藏「选择」按钮并禁用预览的文字/图片选择 | 同上找到 `action_select` 按钮隐藏；再 hook `TaskOverlayFactory$TaskOverlay` 子类的 `initOverlay(..., boolean isAllowed)`，把最后一个参数改为 `false`（PLE 是置 `true` 强行开启，这里反过来关闭） |

- `install()` 里的两层 hook 各自独立（一个失败不影响另一个，也不影响核心堆叠）
- 开关的值在 `readPrefs()` 里按 1 秒节流读一次，`applyVisibility()` 统一应用
- 关掉开关后按钮的可见性恢复原样

---

## 抖动抑制（移植自 PixelLauncherEnhanced）

`getPrimaryScroll()` 和页偏移在轮播回弹过程中**不是单调变化的**，即使手指没动，两次
pass 之间也可能相差几百 px。一张正好停在几何边界上的卡（比如第 4 张在 `behind == 3`）
就会在两套位姿之间来回翻转 —— 表现就是「卡片一闪一闪」。

`CardSettle` 的做法不是去修 scroll，而是**主动吸收跳变**：

```java
if (!flinging && Math.abs(positionJump) > pageSize * 0.5f) {
    positionResidual -= positionJump;   // 抵消，渲染位置完全不动
    holdUntil = now + 80;               // 80ms 内不让抖动把它改回来
}
```

之后 residual 以 80ms 时间常数指数衰减，最终仍回到 layout 想要的位置。滑行中
（`mScroller` 未结束）不吸收，避免把真实滚动当成跳变。

配套测试直接模拟这个场景：位置在 3000 和 3700 之间来回跳 6 次，渲染位置必须纹丝不动。

---

## 移植映射

| ArkUI 原实现 | 本模块 |
|---|---|
| `RecentsView.updateStackedTaskTransforms()` | `StackGeometry.update()`，挂在 `updateCurveProperties()` 之后 |
| `RecentsView.updateStackedTaskTransform()` | `StackPose.compute()`（纯函数） |
| `TaskView.setStackTransform(s, tx, a)` + 字段 | `WeakHashMap<TaskView, float[]> POSE` |
| `applyScale(): ... * stackScale` | `applyScale` 的 AFTER 钩子：`scaleX *= pose.scale` |
| `applyTranslationX(): ... + stackTranslation` | `applyTranslationX` 的 AFTER 钩子：`translationX += pose.tx` |
| `MultiValueAlpha` 的 `Alpha.Stack` 通道 | `MultiValueAlpha.apply` 的 AFTER 钩子：`alpha *= pose.alpha` |
| `getChildDrawingOrder()` 覆写 | 框架 `ViewGroup.getChildDrawingOrder` 钩子 + 接收者类型过滤 |
| `isTaskViewVisible()` 的 `[-1, 3]` | 同名方法 BEFORE 钩子，放宽为 `distance >= -1` |
| `DesktopAnimationSettings` 的 stack_* 参数 | `Settings.System` 的 3 个键 |

实际挂载的全部 hook（共 11 处）：

| 类 | 方法 | 时机 | 作用 |
|---|---|---|---|
| `RecentsView` | `updateCurveProperties` | after | 每帧/每滚动的几何刷新入口 |
| `RecentsView` | `setFullscreenProgress` | after | 全屏进度变化后刷新 |
| `RecentsView` | `setGridProgress` | after | 网格进度变化后刷新 |
| `RecentsView` | `setTaskModalness` | after | 模态度变化后刷新 |
| `RecentsView` | `onAttachedToWindow` | after | 开启绘制顺序反转、读配置 |
| `RecentsView` | `onLayout` | after | 页宽变化后重算 |
| `RecentsView` | `isTaskViewVisible` | before | 放宽缩略图加载窗口 |
| `TaskView` | `applyScale` | after | 合成缩放 |
| `TaskView` | `applyTranslationX` | after | 合成位移 |
| `TaskView` | `dispatchTouchEvent` | before | 全透明卡片不吞触摸 |
| `MultiValueAlpha` | `apply` | after | 合成透明度 |
| `ViewGroup` | `getChildDrawingOrder` | before | 反转绘制/触摸顺序 |
| `TaskViewSimulator` | `onBuildTargetParams` | before | 启动动画从卡片位姿起飞 |

### 为什么必须同时改 `isTaskViewVisible`

只改几何公式不够。Pixel 原生的 `isTaskViewVisible()` 只认中心卡和相邻一张：

```java
if (Math.abs(indexOfChild(r4) - getNextPage()) > 1) return false;
```

`loadVisibleTaskData()` 依赖它决定加载哪些缩略图。堆叠把后面的卡挪到前面卡片之下，
但这个方法仍判定它们「不可见」，于是不加载缩略图 —— 卡片位置在，内容是空的。
所以窗口必须放宽到 `distance >= -1`，与「所有卡都参与堆叠」保持一致。

### 生效条件（与上游一致）

```
enabled && !tablet && portrait && !grid && !splitSelection
amount = (1 - fullscreen) * (1 - grid) * (1 - modal)
```

平板判断用 `smallestScreenWidthDp >= 600`，替代上游从 `DeviceProfile` 取的那份。

### 一个容易踩的坑：绝对赋值

Pixel 的 `applyScale()` / `applyTranslationX()` / `MultiValueAlpha.apply()` 都是
**绝对赋值**（`scaleX = ...`，不是 `+=`），每次调用都重置到基准值。所以 AFTER 钩子里
直接乘/加一次即可，不会累积，也**不需要**先反算上一次的应用量——加了反算反而会把
缩放抵消掉，表现为卡片并排不重叠。

---

## 最近任务卡片大小 / 下移（独立于堆叠）

两个开关，不依赖 `launcher_stack_recents`，在原生轮播上同样生效。模块自带一个设置界面
（启动器里的「Stacked Recents」图标 → `OverviewSettingsActivity`），也可以直接用 adb：

| 键 | 默认 | 范围 | 含义 |
|---|---|---|---|
| 设置项（设置界面） | 默认 | 范围 | 含义 |
|---|---|---|---|
| 卡片大小 | 100 | 70–130（%） | 100 = 原生（`overview_max_scale` 0.70） |
| 卡片下移 | 0 | 0–60（dp） | 底部按钮跟着走 |

设置值保存在模块私有文件 `overview_card.conf`（`Context.getFilesDir()`），由
`OverviewContentProvider`（`content://com.arkui.stackedrecents.overview`，只允许模块自身和
Pixel 启动器 uid 读取）提供给启动器进程里的 hook。**不写 Settings.System**：那条路需要
`WRITE_SETTINGS` 特权权限，模块没有，之前在这里抛过 `SecurityException`。`Settings.System`
里同名键仍作为只读兜底（adb 推送的值在设置界面里没有写文件时生效）：

```sh
adb shell settings put system launcher_stack_overview_card_scale 110
adb shell settings put system launcher_stack_overview_card_shift 16
```

做法：hook `RecentsView.getTaskSize(Rect)`（after）就地改这个矩形——先按比例绕中心缩放
（保留 `Gravity.CENTER` 的定位），再向下偏移。页面间距、Page/TaskView 的宽高、缩略图矩阵、
启动动画的 `TaskViewSimulator`、`OverviewActionsView` 的底部外边距都读同一个矩形，所以一起
跟随，不会出现「卡片挪了但动画/按钮没动」。数值每次变更后 1 秒内重新读取，并触发一次
`requestLayout()`；跨进程（adb 修改）需要重启启动器生效。平移会被屏幕底边夹住，不会把
卡片推出屏幕。

## 构建与安装

```sh
./build.sh                       # -> StackedRecents.apk
adb install -r StackedRecents.apk
```

然后在 **LSPosed → 模块 → Stacked Recents** 勾选作用域「Pixel 启动器」，**重启启动器进程**。

完整步骤、依赖、以及为什么不用 Gradle，见 [BUILD.md](BUILD.md)。

---

## 调参

用 `Settings.System`（无需权限）：

| 键 | 默认 | 含义 |
|---|---|---|
| `launcher_stack_recents` | `1` | 总开关 |
| `launcher_stack_spacing` | `28` | 层间距，百分数。越大后面卡片露得越多 |
| `launcher_stack_scale_step` | `25` | 每层缩放递减，千分数（25 = 2.5%） |
| `launcher_stack_popup_remove_screenshot` | `0` | 隐藏最近任务概览的截图按钮（`action_screenshot`） |
| `launcher_stack_popup_disable_selection` | `0` | 隐藏选择按钮（`action_select`）并关闭预览的文字/图片选择 |

```sh
adb shell settings put system launcher_stack_scale_step 15   # 缩小得更慢，露出更多
adb shell settings put system launcher_stack_popup_remove_screenshot 1
adb shell settings put system launcher_stack_popup_disable_selection 1
```

改完立即生效（最多每 1 秒读一次）。

## 已知限制

1. **绘制顺序反转是全局钩子**。`ViewGroup.getChildDrawingOrder` 在每个进程的每个
   `ViewGroup` 上都会被调用，靠 `isInstance(RecentsView)` 短路，开销是一次类型判断。
2. **`ClearAllButton` / `AddDesktopButton` 也会被反转**，和上游一样。它们通常在最后
   一页不与卡片重叠，所以没暴露问题，但这属于隐式依赖布局位置。
3. **平板 / 网格概览不生效**，与上游一致（这些情况上游也退回原生轮播）。
4. **横屏的实机验证不完整**。代码按 Y 轴适配（`getTop()` / `getScrollY()` / `getHeight()`，
   已用 DEX 核对），方向推导也改用真实布局位置，但最终画面只在竖屏下确认过；
   横屏的视觉结果需要自行验证。
5. **未实现概览态背景模糊联动**（上游的 `stacked overview blur`）。
6. **卡片很多时**：`scale` 会随深度线性下降，十几张之后后面的卡会缩得很小。
   这是取消上限的必然结果，需要的话可以调小 `launcher_stack_scale_step`。

---

## 多任务 Dock（dock 分支）

在多任务 / 概览界面底部加一条固定应用的 Dock（圆角半透明胶囊 + 一排应用图标），
寄存在 `NexusOverviewActionsView`，随概览窗口显示、隐藏，**不在主界面显示**。

- 内容：固定应用列表。默认 `电话 / 信息 / 相机 / 时钟 / Chrome`，也可用
  `Settings.System` 的 `launcher_stack_dock_apps`（逗号分隔包名）自定义。
- 显隐：只在 launcher 处于 `OVERVIEW` 状态时显示（状态一进入就出现，不等到动画结束）；
  上滑手势进行中不显示。离开概览后隐藏。
- 样式：沿用原生 taskbar 的胶囊外观——半透明 Material 表面、全圆角端头，无投影。
- 触摸：点击图标启动对应应用；在 Dock 上横向滑动仍然翻页任务卡。
- 开关：`launcher_stack_dock`（默认 1）。

```
adb shell settings put system launcher_stack_dock 1
adb shell settings put system launcher_stack_dock_apps com.android.chrome,com.google.android.dialer
```

相关常量：`launcher_stack_dock`、`launcher_stack_dock_apps`；hook 入口在
`RecentsExtras.install`（挂 Dock）和 `StackGeometry.update`（刷新 Dock 位置/显隐）。

---

## 目录

```
src/com/arkui/stackedrecents/
  Entry.java          LSPosed 入口，Launcher.onCreate 后安装 hook
  StackGeometry.java  全部 hook + 生效条件 + 逐卡应用
  StackOrientation.java 主轴模型（竖屏 X / 横屏 Y，无 Android 依赖）
  StackPose.java      纯几何（无 Android / Xposed 依赖）
  CardSettle.java     跳变吸收（无 Android / Xposed 依赖）
  RecentsExtras.java  两个 PLE 小功能：隐藏截图按钮 / 禁用选择
  OverviewCardHook.java     卡片大小 / 下移的 hook（getTaskSize after）
  OverviewRect.java         上述的纯几何（无 Android 依赖，可 JVM 测试）
  OverviewSettings.java     Settings.System 读写与范围钳制
  OverviewSettingsActivity.java  设置界面（两张 SeekBar + 恢复默认）
  RecentsDock.java    多任务底部的固定应用 Dock（胶囊 + 应用图标 + 点击启动）
test/…/GeometryTest.java     249 项几何校验
test/…/SettleTest.java       12 项抖动抑制校验
test/…/OrientationTest.java  34 项主轴与配置校验
test/…/DrawingOrderTest.java  5 项绘制顺序校验
test/…/OverviewRectTest.java  24 项卡片大小/下移校验
build.sh              一键构建
```

跑测试：

```sh
javac -d /tmp/t src/com/arkui/stackedrecents/StackPose.java \
      src/com/arkui/stackedrecents/CardSettle.java \
      src/com/arkui/stackedrecents/StackOrientation.java \
      src/com/arkui/stackedrecents/OverviewRect.java \
      test/com/arkui/stackedrecents/*.java
java -cp /tmp/t com.arkui.stackedrecents.GeometryTest       # 249
java -cp /tmp/t com.arkui.stackedrecents.SettleTest         # 12
java -cp /tmp/t com.arkui.stackedrecents.OrientationTest    # 32
java -cp /tmp/t com.arkui.stackedrecents.OverviewRectTest   # 24
```

## 许可

Apache-2.0。

- 几何算法来自 ArkUI-Project/android_packages_apps_Launcher3（Apache-2.0）
- `CardSettle` 的抖动抑制思路来自 Mahmud0808/PixelLauncherEnhanced（GPL-3.0），
  此处按 Apache-2.0 重新实现，未复制其代码
