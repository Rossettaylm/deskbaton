# DeskBaton Android 0.4

手机是前台遥控器。Mac 和 Windows 通过局域网切换画面和键鼠，手机通过红外选择音箱输入。Switch 不需要安装软件。联动版使用协议 v10，电脑和手机要一起更新。离线仍可发送音箱按键。

## 第一次连接

1. 两台电脑先互相配对，确认能交棒。手机与电脑连接到同一个局域网。
2. 在手机「设备与联动」中选择一台电脑。也可以输入局域网 IPv4 地址和端口。核对电脑「设置 → 设备管理」与手机显示的六位数，两边都确认。
3. 在这台电脑选择允许交棒的目标，按需要勾选交棒、前台跟随和共享系统默认输出名称。另一台电脑也要单独确认并选择反向目标。每台电脑只绑定一部手机。手机不参与热键轮换，不能读取剪贴板或收发文件。
4. 若底座接在 HDMI 1，且已确认可以用显示器按键返回，在两台电脑「设置 → 设备管理」的手机条目中分别开启「玩 Switch · 允许切到 HDMI 1」。只能调用本机唯一、不冲突的 HDMI 1 预设。预设变更后需重新核对权限。

## 使用

| 入口 | 画面 | 音箱 |
|---|---|---|
| Mac 工作 | USB-C | 蓝牙。保持 Mac 蓝牙开启，手机不抢连音箱 |
| Windows | DP | LINE 1 |
| 玩 Switch | 先用手柄唤醒底座里的 Switch。当前电脑写入 HDMI 1 后退出持棒 | 仅在本轮写入成功后发送 LINE 2 |
| 同步音箱 | 复核当前电脑，不切屏 | 重发该电脑对应的音源 |
| 下方独立按键 | 保持画面 | LINE 1、LINE 2、蓝牙、音量减、静音切换、音量加 |

保持应用在前台并把红外端对准主音箱。电脑用热键或面板切换时，由获授权的前台手机跟随。锁屏、断开或退到后台后不补发。无红外的手机可以切换画面，音箱需另行操作。

「已请求 HDMI 1」表示电脑的 DDC 写入调用成功。「已发送」表示手机发射调用成功。都要以实际画面和声音为准。若声音没切过去，单点对应音源即可。返回电脑时，用显示器按键选 USB-C 或 DP，在「设备与联动」中点「刷新画面归属」，再按需点「同步音箱」。

本版沿用[一加 15T 与漫步者 RC12B 的实测配置](../docs/research/2026-12-26-edifier-rc12b.md)。其他显示器应先核实本机接口和 KVM 行为。详见[场景设计与硬件验收](../docs/superpowers/specs/2026-12-26-android-desktop-scenes-design.md)。

## 本地构建和验证

在仓库根目录运行。纯 Java 测试需要 JDK 17 或 21。构建还需 Android SDK Platform 35、Build Tools 35.0.0 和 zip。macOS 默认使用 Android Studio 的 JBR 和用户 SDK，也可以指定 `JAVA_HOME` 和 `ANDROID_HOME`。

```sh
bash android/build.sh --test
bash android/build.sh
```

产物为 `android/build/DeskBaton.apk`，支持 Android 10 及以上。首次本地构建会生成测试签名。升级需使用同一签名，保留原签名文件。可以通过 `DESKBATON_ANDROID_KEYSTORE` 指向此前独立遥控版或联动版的本地 `probe.jks`。测试签名不能用于正式发布。构建脚本不会安装应用、操作手机或执行切屏。

隔离联调可在专用 Android 模拟器上安装 APK，再运行以下测试。按终端提示只添加两台回环测试电脑，核对名称、指纹和六位码。测试依次覆盖往返、固定 HDMI 1、模拟按键返回、刷新画面归属和解除配对。无需连接真实显示器。

```sh
cargo test --locked -p baton-agent --lib android_emulator_roundtrip -- --ignored --nocapture
```

电脑本地可用 `deskbaton phone` 核对状态。使用 `deskbaton phone-hdmi1 <完整手机指纹> on` 或 `off` 单独开关 HDMI 1 授权，使用 `deskbaton revoke-phone <完整手机指纹>` 解除本端配对。不要公开包含配对码的命令输出。
