<p align="center">
  <img src="docs/icon.png" width="96" height="96" alt="Stacked Recents 应用图标">
</p>

# Stacked Recents for Pixel Launcher

Stacked Recents 是一个 LSPosed 模块，把 Pixel 启动器的最近任务轮播改成层叠卡片，并在概览底部加上一排常用应用。它只在启动器进程内生效，不需要替换或修改 Pixel 启动器 APK。

- **堆叠卡片**：后面的任务依次缩小，露出的边缘逐渐变窄。堆叠不限制为三张，也不会按深度淡出卡片。可以分别调整层间距和缩放幅度。
- **多任务 Dock**：在概览中点击图标启动应用，从 Dock 上横滑仍可翻动任务卡。离开概览后 Dock 隐藏，不改变桌面底栏。
- **概览操作**：可以分别隐藏「屏幕截图」「选择」「全部清除」，也可以控制切换卡片时的触感反馈。

## 安装与启用

需要支持 **Xposed API 93 或更高版本**的 LSPosed 环境，且最近任务界面由 **Pixel 启动器**（`com.google.android.apps.nexuslauncher`）提供。其他桌面不在模块作用域内。

1. 从 [GitHub Actions](https://github.com/ldbsmh/StackedRecents/actions/workflows/build-apk.yml?query=branch%3Adock) 选择 `dock` 分支一次成功的构建，在 **Artifacts** 下载并解压，安装 `StackedRecents.apk`。也可以[自行编译](#本地构建)。
2. 打开 **LSPosed → 模块 → Stacked Recents**，启用模块，勾选作用域 **Pixel 启动器**。
3. 重启 Pixel 启动器进程或重启设备。打开几个应用，再进入最近任务，检查卡片是否已经层叠。
4. 从应用列表打开 **Stacked Recents** 调整设置。设置会自动保存；修改后可重新进入概览查看效果，未更新时请重启 Pixel 启动器。

> 构建产物名称带 `-ephemeral-` 表示使用临时签名。不同次构建的签名不同，不能直接覆盖安装。需要保留应用设置时，请使用与已安装版本签名一致的 APK。

## 设置

### 堆叠最近任务

| 设置项 | 默认值 | 作用 |
| --- | --- | --- |
| 启用堆叠桌面 | 开 | 关闭后恢复原生轮播，同时隐藏多任务 Dock。 |
| 层间距 | 28% | 范围 5%～80%。数值越大，后面的卡片露出越多。 |
| 每层缩放递减 | 2.5% | 范围 0.1%～10%。数值越小，远处的卡片越大；最低缩放比例为原尺寸的 10%。 |
| 滑动切换卡片时震动 | 关 | 开启后允许启动器原生的滑动触感反馈，不额外触发震动。 |

想让后面的卡片更容易看清，可以先调大「层间距」；如果任务多时卡片缩得太小，再调低「每层缩放递减」。

### 最近任务操作按钮

| 设置项 | 默认值 | 开启后的行为 |
| --- | --- | --- |
| 隐藏「屏幕截图」按钮 | 关 | 隐藏概览下方的截图入口。 |
| 隐藏「选择」按钮 | 关 | 同时禁用任务预览上的文字和图片选择。 |
| 隐藏「全部清除」按钮 | 开 | 隐藏批量清除入口，仍可单独划掉任务。 |

### 多任务 Dock

「启用 Dock 栏」和「图标跟随桌面形状」默认都开启。Dock 随堆叠概览显示；关闭图标跟随时，自适应图标优先使用圆形。

打开 **多任务 Dock → Dock 应用**，按希望显示的顺序勾选最多 **5 个**应用，点击「确定」。已选应用在列表顶部；要调整顺序，取消勾选后重新选择即可。

- 点右上角的放大镜，按应用名或包名搜索。搜索不会取消其他应用的勾选，清空关键词即可恢复完整列表。
- 卸载已选应用后，重新打开「Dock 应用」即可补选。点「确定」保存新列表，点「取消」保留原配置。
- 不选应用或点选择框内的「恢复默认」，会使用内置候选列表。未安装的应用会跳过，实际图标可能少于五个；如果一个都找不到，模块会从可启动的应用中选取。
- 只想隐藏 Dock，请关闭「启用 Dock 栏」。设置页底部的「恢复默认」会重置**所有**设置。

## 兼容性与排查

- **仍是原生轮播**：先确认作用域和启动器进程已重启。网格概览、分屏选择阶段，以及最小宽度达到 `600dp` 的设备布局均不启用堆叠。
- **横屏行为不同**：模块按启动器的分页方向计算位置，竖屏沿 X 轴，横屏及反向横屏沿 Y 轴。无法识别方向处理器时回退到原生布局。
- **更新启动器后失效**：模块依赖 Pixel 启动器内部的 Quickstep 类和方法。APK 的最低安装版本是 Android 8.0（API 26），不代表兼容所有系统或启动器版本。反馈问题时请附上 Android 版本、Pixel 启动器版本和 LSPosed 日志中含 `[StackedRecents]` 的记录。

## 配置与权限

设置页把配置写入模块私有的 `files/settings.conf`。只读的 `OverviewContentProvider` 只允许模块自身和 Pixel 启动器的 UID 读取配置。启动器在后台刷新缓存，不在绘制和触摸处理中同步读取配置。

模块声明 `QUERY_ALL_PACKAGES` 用于列出可选的 Dock 应用，无需授予「修改系统设置」权限。旧版 `Settings.System` 键仅作回退：如果某项已写入配置文件，`adb shell settings put system` 不会覆盖该项。键名、单位和默认值见 [ModuleSettings.java](src/com/arkui/stackedrecents/ModuleSettings.java)。

## 本地构建

使用 JDK 17、Python 3、Android SDK Build Tools 36.0.0、Android 37 的 `android.jar` 和 Xposed API 82 编译桩。编译桩版本与运行时要求不同。项目直接调用 `aapt2`、`javac`、`d8`、`zipalign` 和 `apksigner`，不依赖 Gradle。

```sh
# 在仓库根目录执行，先将 JAVA_HOME 指向 JDK 17，ANDROID_HOME 指向 SDK 目录
export BT="$ANDROID_HOME/build-tools/36.0.0"
export AJ="$ANDROID_HOME/platforms/android-37/android.jar"
export TMPDIR=/tmp
export XPOSED_JAR="$TMPDIR/api82.jar"
curl -fL -o "$XPOSED_JAR" \
  https://maven.aliyun.com/repository/public/de/robv/android/xposed/api/82/api-82.jar
sh ./build.sh
```

输出为仓库根目录的 `StackedRecents.apk`。未提供 `keystore.jks` 时，脚本会生成一次性签名。正式发布请保留自己的密钥库，并通过环境变量提供密码。签名配置见 [BUILD.md](BUILD.md#build)，自动构建流程见 [build-apk.yml](.github/workflows/build-apk.yml)。

## 运行测试

以下五组纯 Java 测试只依赖 JDK，分别检查卡片几何、回弹抖动、方向映射、绘制顺序和设置缓存。它们不覆盖真机上的 Hook 和手势交互。

```sh
set -e
src=src/com/arkui/stackedrecents
out=build/test-classes
mkdir -p "$out"
javac -d "$out" "$src/StackPose.java" "$src/CardSettle.java" \
  "$src/StackOrientation.java" "$src/TaskDrawingOrder.java" "$src/StaleCache.java" \
  test/com/arkui/stackedrecents/*.java
for suite in GeometryTest SettleTest OrientationTest DrawingOrderTest StaleCacheTest; do
  java -cp "$out" "com.arkui.stackedrecents.$suite"
done
```

## 许可与致谢

本项目采用 [Apache License 2.0](LICENSE)。

- [ArkUI-Project / Launcher3](https://github.com/ArkUI-Project/android_packages_apps_Launcher3)：堆叠卡片的几何算法。
- [PixelLauncherEnhanced](https://github.com/Mahmud0808/PixelLauncherEnhanced)：卡片回弹抖动抑制和概览操作按钮的实现思路。
- [PixelLauncherTools](https://github.com/leyodr9000/PixelLauncherTools)：设置页配色和 Dock 外观参考。
