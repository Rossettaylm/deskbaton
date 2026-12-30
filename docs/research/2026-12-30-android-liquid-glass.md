# Android 液态玻璃选型

DeskBaton 使用原生 Java View、JDK 17 和 Android SDK 脚本打包，最低支持 Android 10。需要在离线构建中保留这个入口，文字和点击区域由原有控件负责。

| 库 | 集成取舍 |
|---|---|
| [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) | 基于 Compose，现有页面要增加 Compose 运行环境。 |
| [QmDeve/AndroidLiquidGlassView](https://github.com/QmDeve/AndroidLiquidGlassView) | 支持原生 View，文档说明 Android 13 以下仅有透明背景。 |
| [Citrussss/AndroidViewLiquidGlass](https://github.com/Citrussss/AndroidViewLiquidGlass/tree/52eec3c1146a13a7a8c6d7920f4e6fed90dbb61f) | 原生 Java 17，支持背景分层、模糊和折射。DeskBaton 选用此库的 1.1.1 版，保留原生 SDK 构建与本地降级路径。 |

取自上游 `glass/src/main` 的 `BackdropLayout`、`GlassView`、`GlassStyle`、`GlassShaders`、`LiquidButton` 和 `res/values/attrs.xml` 原样放在 [AndroidViewLiquidGlass](../../android/third_party/AndroidViewLiquidGlass) 下。`GlassView` 的自适应文字颜色逻辑引用了 `LiquidButton`。上游 Apache-2.0 许可证和 NOTICE 随 APK 一起放在 `assets/AndroidViewLiquidGlass/`。不包含上游演示程序、壁纸和时钟素材。

## Compose 迁移评估

[Kyant0 的组件说明](https://github.com/Kyant0/AndroidLiquidGlass#components)将玻璃绘制与示例控件分开。Backdrop 提供背景采样与效果组合，按钮、开关、滑块和底部标签在示例应用中。例如 [LiquidButton](https://github.com/Kyant0/AndroidLiquidGlass/blob/kmp/app/src/commonMain/kotlin/com/kyant/backdrop/catalog/components/LiquidButton.kt) 还引用了示例的交互高光工具。两种实现都能做模糊、折射和高光。单纯更换依赖无法让静态背景产生更多可见折射。

若继续扩展交互，可以按 [Android 渐进迁移建议](https://developer.android.com/develop/ui/compose/migrate/strategy) 先验证一张场景卡。构建侧需引入 Kotlin、Compose 编译器和依赖管理。界面侧需要把 `MainActivity.render` 的状态与 `Connections` 维护的设备和配对弹窗分开，手势与确认事件只触发一次。保留协议、场景判断、唤醒与红外发送的 Java 实现，音箱插画可先通过 [AndroidView](https://developer.android.com/develop/ui/compose/migrate/interoperability-apis/views-in-compose) 复用。对比同一台手机上相同背景下的动效、连续按键、首帧、滚动、包体积和锁屏恢复后再决定是否替换其余页面。
