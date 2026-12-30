# Android Kotlin 与 Compose 迁移实施计划

目标是按[手机端设计](../specs/2026-12-26-android-desktop-scenes-design.md#4-手机端设计)更换 UI 技术栈，升级后复用现有身份、配对和控制能力。用独立任务实施并复核，通过仓库脚本统一提交。

## 全局约束与复核重点

- 保持最低 Android 10、原包名、原签名和协议帧。旧设备可降级显示。
- 测试配对身份、输入源版本失效、手动选源覆盖自动操作、后台过期回调和重组重复触发。
- 试验工具保持独立，不把剪贴板或蓝牙试验权限引入主包。

## 实施与验证

- [x] 在 `android/tests` 移植场景和回程测试，再在 `android/src` 移植 Scenes、ReturnPlan、Link 和 Wire 等 Kotlin 实现，验证时序和边界。
- [x] 在 `scripts/probe` 和 `android/clipboard-probe` 分别迁移测试、工具及构建入口，检查独立 APK 权限。
- [x] 在 `android/build.sh` 和 Gradle 模块中接入原版 Backdrop。用 `bash android/build.sh --test` 与 `bash android/build.sh` 检查 Kotlin 测试和签名包。
- [x] 在 `android/src` 用 Compose 实现首页、玻璃、音箱、弹窗和 Toast。独立事件处理保持一次点击只提交一次操作。
- [x] 用 `android_emulator_roundtrip` 验证配对、睡眠取消、回程及解除。在测试模拟器验证深浅主题及窄屏操作。核对权限、签名和源码清单后保留数据覆盖安装，再用 `scripts/ship.sh` 验证提交推送。
