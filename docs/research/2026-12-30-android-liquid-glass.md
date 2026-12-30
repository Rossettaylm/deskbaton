# Android 液态玻璃选型

DeskBaton 在提交 `526fd93` 保存了原生 View 版本。主应用现已全量迁移到 Kotlin 与 Compose，沿用原有构建脚本入口，最低支持 Android 10。

| 库 | 集成取舍 |
|---|---|
| [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) | 基于 Compose，主应用通过 Maven Central 直接使用上游的 Backdrop。 |
| [QmDeve/AndroidLiquidGlassView](https://github.com/QmDeve/AndroidLiquidGlassView) | 支持原生 View，文档说明 Android 13 以下仅有透明背景。 |
| [Citrussss/AndroidViewLiquidGlass](https://github.com/Citrussss/AndroidViewLiquidGlass/tree/52eec3c1146a13a7a8c6d7920f4e6fed90dbb61f) | 原生 Java 17，支持背景分层、模糊和折射。原生 View 版本曾采用 1.1.1，迁移后移除了随包源码和资源。 |

## Compose 实现

[Kyant0 的组件说明](https://github.com/Kyant0/AndroidLiquidGlass#components)将玻璃绘制与示例控件分开。Backdrop 提供背景采样与效果组合，按钮、开关、滑块和底部标签在示例应用中。例如 [LiquidButton](https://github.com/Kyant0/AndroidLiquidGlass/blob/kmp/app/src/commonMain/kotlin/com/kyant/backdrop/catalog/components/LiquidButton.kt) 还引用了示例的交互高光工具。两种实现都能做模糊、折射和高光。单纯更换依赖无法让静态背景产生更多可见折射。

[构建配置](../../android/build.gradle.kts)锁定 `io.github.kyant0:backdrop:1.0.6`。[玻璃组件](../../android/src/DeskGlass.kt)采样应用自己的石墨或雾白背景，按系统版本启用模糊、折射和高光。场景、音箱、设备页、对话框与顶部提示共用这套绘制逻辑。音箱插画由 Compose Canvas 绘制。手势只向控制层发送操作，重组不触发新的设备指令。
