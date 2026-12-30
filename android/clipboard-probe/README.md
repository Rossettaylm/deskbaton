# Android 剪贴板离线试验

[试验设计](../../docs/superpowers/specs/2026-12-27-android-clipboard-probe-design.md) · Android 13 及以上。与手机遥控器、桌面程序、协议和配对完全独立。

**运行会覆盖系统剪贴板，结束后保留最后一个合成样本。** 请先在全新模拟器关闭与宿主的剪贴板共享。真机需本人同意，确认剪贴板中只有可以丢弃的公开测试内容。试验期间不要复制其他内容。已有输入法或互联软件仍可能自行传播这些合成样本。公司设备不安装、不改设置。

## 构建

需要 JDK 17 或以上、Android SDK Platform 35、Build Tools 35.0.0、zip 和 unzip。在仓库根目录执行以下命令。首次使用可运行 `android/gradlew --version` 准备 Gradle 8.13 自带的 Kotlin 编译器，或用 `KOTLIN_HOME` 指向本机 Kotlin 2.0 及以上版本。macOS 也可直接使用 Android Studio 自带的 Kotlin。脚本不安装或运行应用。

```bash
android/clipboard-probe/build.sh --test
android/clipboard-probe/build.sh
```

默认使用 `ANDROID_HOME` 或 `~/Library/Android/sdk`。构建目录为 `android/clipboard-probe/build/`，可用 `OUT_DIR` 指定。保留该目录下的试验专用签名文件 `probe.jks` 才能覆盖安装。不要用发布签名。

| 产物 | 用途 |
|---|---|
| `Probe.apk` | 普通观察端，只有样本启动所需的自定义签名权限 |
| `Samples.apk` | 另一 UID 的前台样本端，无申请权限，只接受同签名启动 |
| `ProbeShizuku.apk` | 可选观察端，与普通包同包名，增加官方授权入口。构建需另加 `--shizuku` |

可选构建首次从 Maven Central 取得 [Shizuku API](https://github.com/RikkaApps/Shizuku-API) 13.1.5，从 Google Maven 取得编译期注解。下载文件按 [固定摘要](shizuku/dependencies.sha256) 校验。Shizuku MIT [许可](shizuku/LICENSE)随可选 APK 打包。普通构建不下载依赖。每次构建检查 APK 签名、申请权限和样本访问限制。两个应用都不申请网络权限。

## 普通权限对照

从屏幕解锁状态开始，先安装观察端，再安装样本端。以下命令只用于已选定的隔离设备。将 `SERIAL` 设为该设备序列号。

```bash
apk=android/clipboard-probe/build
runner=org.deskbaton.clipboardprobe/.ProbeRunner
adb -s "${SERIAL:?请先指定隔离设备}" install -r "$apk/Probe.apk"
adb -s "$SERIAL" install -r "$apk/Samples.apk"
adb -s "$SERIAL" shell am instrument -w -r "$runner"
```

也可从应用列表打开「剪贴板离线试验」点「开始普通权限试验」。打开应用不会读写。短时试验先在观察端写入，再自动切至样本端。两者只传步骤、时间和结果。正文比对仅接受本轮随机标签的固定短句，无历史和网络传输。

## 可选授权对照

仅限已知情同意的非 root 环境，按 [Shizuku 官方设置](https://shizuku.rikka.app/zh-hans/guide/setup/) 启动 13 或更高版本。系统检查不允许时停止，不更改系统保护。授权范围超出剪贴板，按需要选择。

```bash
android/clipboard-probe/build.sh --shizuku
adb -s "$SERIAL" install -r "$apk/ProbeShizuku.apk"
adb -s "$SERIAL" shell am start -n org.deskbaton.clipboardprobe/.ProbeActivity
```

先点「单独授权 Shizuku」，在官方界面独立选择。授权本身不启动监听。点「对照辅助读取」或执行下列命令。未授权时应显示 `not_authorized`，不启动试验。每轮结束解绑。非驻留辅助服务另有 20 秒退出时限。

```bash
adb -s "$SERIAL" shell am instrument -w -r -e mode shizuku "$runner"
```

辅助服务仅允许本次试验应用触发。对照使用实际调试用户已获授权的身份。操作归属不匹配时用系统已有的非 SDK 构造器绑定该 UID 自身。另在系统具备来源查询权限时核对最后写入应用。非 SDK 方法跨版本可能变化，系统不提供时不得推断来源。

## 复制后立即锁屏

单独复跑普通或辅助路径，在 `"$runner"` 前再加 `-e scenario lock`。看到 `phase=sample_written` 后立即按休眠键，不在手机上继续操作。约 2.2 秒后输出状态。手机若未真正上锁，本轮只记录熄屏现象。也可单独点应用中的手动锁屏试验，在样本页显示后按休眠键。

## 读报告

`trial=complete` 只表示完成了时序。以下各项单独判定。

- `CONTROL` 有焦点对照。成功比对样本应见 `MATCH_UNKNOWN`。这里的 UNKNOWN 表示单凭文字无法识别原始设备。
- `LOCAL` 与 `REPLAY` 由样本应用写相同文字，后一条模拟没有远端标记的回写。观察端应为 `focus=false`，样本端为 `focus=true losses=0`。普通和辅助两行分别看。
- `callbacks` 是系统实际通知次数，系统文字分类可能额外通知。`first_ms` 为首次回调处理完的耗时，`match_ms` 为首次内容命中，`verified_ms` 为同一回调内写入应用、描述版本和内容均命中。均从写调用前的单调时钟开始，-1 表示窗口内未观察到。
- `read` 是窗口末的主动回读。`NO_DESCRIPTION` 表示系统未给描述，未尝试读取正文。`writer=MATCH` 表示核对到预期写入应用。相同应用的两次同文写入仍不能区分原始设备。`SKIPPED` 和 `UNAVAILABLE` 均不能作为来源证明。
- `SENSITIVE`、`PRIVATE` 应为 `SENSITIVE`，`MARKED`、`REMOTE` 应为 `REMOTE_HINT`，均应在取正文前跳过。无描述时只能报告不可读。
- `WRITE` 的 `write_called` 需结合前台 `verify=MATCH_UNKNOWN` 和零焦点丢失。此项仅测试受控写入。`CONFLICT` 的 `version=CHANGED` 表示能检测新版本，`UNREADABLE` 表示无法核验。样本端已明确通知新复制，所以一律取消迟到写入，核对新样本仍在。
- `LOCK` 只在解锁时比对正文，锁后仅试读描述。分别看 `interactive`、`keyguard`、`device_locked`、`secure`。锁前捕获不证明电脑已收到。未设置凭据的模拟器无法替代安全锁屏验收。

试验结束后在 Shizuku 撤销试验应用权限，再运行辅助试验确认拒绝。按需卸载 `org.deskbaton.clipboardsamples` 和 `org.deskbaton.clipboardprobe`。日常应用和输入法不受卸载影响。
