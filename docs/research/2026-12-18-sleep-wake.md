# Windows 与合盖 Mac 双向唤醒

## 现场

- Mac15,7 合盖、接电、macOS 27.0.1，Wi-Fi 的 `womp 1` 和 `MAGICWAKE en0` 均有效。Windows 档案保存的是当前私有地址，与出厂地址不同。[上次实测](2026-10-17-mac-wifi-wol-probe.md)用脚本每 500 ms 发一轮，共三轮。旧版 agent 只发一轮。
- Windows 支持 S3。Realtek 2.5GbE 处于 `wake_armed`，魔术包唤醒已启用、模式匹配已关闭，Mac 档案匹配该网卡。[Microsoft 电源状态说明](https://learn.microsoft.com/en-us/windows/win32/power/system-power-states)区分 S3、Modern Standby 与关机。本次只验 S3。
- 已安装的 Mac 应用含助手二进制，缺少 LaunchDaemon plist。日志显示登记失败且只持有空闲断言。[Tauri 配置](https://v2.tauri.app/reference/config/)中 beforeBundleCommand 在打包前执行，此时目标应用可能尚未创建。[打包实现](https://github.com/tauri-apps/tauri/blob/dev/crates/tauri-bundler/src/bundle/macos/app.rs)的 macOS.files 以 Contents 下的目标路径为键，在签名前复制。

## 方案选择

[Apple 网络唤醒设置](https://support.apple.com/guide/mac-help/mh27905/mac)允许网络访问和周期性维护唤醒，无法单独证明某个魔术包生效。此前本机的电源记录里有持续 7 至 14 秒的 wifibt 暗唤醒。[XNU 电源状态机](https://github.com/apple-oss-distributions/xnu/blob/main/iokit/Kernel/IOPMrootDomain.cpp)区分图形能力恢复和暗唤醒，传统应用的电源通知受此影响。只在完整唤醒回调检查原因可能错过暗唤醒窗口。

保留局域网 WoL，等待完整唤醒期间用内核唤醒时间区分连续维护唤醒与新的 Wi-Fi 唤醒。wifibt 也可能来自其他流量，只用于短时保持和亮屏。控制权仍由配对 TLS 连接和显示器输入源判定。无需额外常开主机或 HID 配件。无网络唤醒支持或长期断网时，软件无法保证唤醒。

## 免切屏实测（北京时间）

两台机器均有虚拟网卡。按直连网段选择出口后，Windows 到 Mac 的三轮共 9 个包在接收侧逐字节匹配。反向用 Windows pktmon 只统计来自 Mac 的 UDP 9，Realtek 收到 9 个包。测试结束清理计数过滤器，防火墙保持原样。

首轮在 Mac 关屏后出现 USB 接收器活动，没有实际入睡。Windows 在 Mac 重启 agent 的间隙因空闲睡眠，未按时发送。该轮作废。重试前用 Windows 开发版 CLI 临时保持唤醒。Mac 以临时配置选择 duration，复用实际配对身份，退出恢复原面板。两个方向均由开发版 CLI 发 WoL，接收端使用实际网卡，Mac 运行新 agent，Windows 保留日常面板。

| 方向 | 系统记录 | 应用记录 |
| --- | --- | --- |
| Windows → Mac | 23:51:37 进入睡眠，约 25 秒。23:52:01.636 Windows 开始发送，Mac 的 waketime 为 23:52:01.774。airportd 先报 wakeParams[0]，取得 wakeParams[1] 后确认 Wi-Fi 唤醒。23:52:02.030 出现 DeskBaton 用户活动断言，02.354 转 FullWake（系统标为 HID Activity），外屏点亮，仍合盖 | 23:52:02 捕获 wifibt 并保持唤醒，06 秒旧心跳超时，07 秒重新握手。SleepDisabled 为 1，退出后为 0，标记消失 |
| Mac → Windows | 23:53:02 由系统 API 请求睡眠，Kernel-Power 42 的 EffectiveState 为 4（S3），离线期间 ping 不通。23:53:24.613 发送，28.493 恢复。系统将来源标为 Power Button，未直接指明网卡 | 23:53:12 Mac 判离线，SleepDisabled 回到 0。23:53:30 已重连并重新置 1，退出后恢复为 0 |
| Mac → Windows 对照 | 23:54:41 进入 S3，先用全零目标 MAC 发三轮。24 秒后仍然离线。23:55:24.653 换为正确 MAC，28.575 恢复。来源仍为 Power Button。两次分别在请求睡眠约 22 秒和 43 秒后发送，有效包到恢复均约 3.9 秒 | 23:55:30 已恢复 TLS，Mac 再次按在线状态持有 guard，退出后恢复为 0 |

Windows 两轮的时序和无效地址对照支持 WoL 生效的判断，系统记录本身无法证明来源是网卡。Mac 的 Wi-Fi 唤醒有驱动日志佐证，完整唤醒时接收器仍连接，无法单独归因于 DeskBaton 的活动断言。

本轮不改变输入源。真实交棒、KVM、超过一小时的长睡和电池供电仍需单独验收。开发版用已配置的 sudoers。DMG 中的助手另需安装后在系统设置允许。已恢复两端日常面板、清理临时任务与调试目录，未修改日常配置和防火墙。

## 2026-12-19 安装版真实切屏（北京时间）

两端均保留原有配对和显示器配置。用显示器实际读数判断输入源，用 USB 设备离开和重新枚举判断 KVM 迁移。Windows 在交互桌面读取 DDC，SSH 会话直接读取会因没有关联的物理显示器而失败。为允许 Mac 在 Windows 在线时真正进入睡眠，仅本次启动读取 `duration` 和 6 秒保持，随后立即恢复原配置文件。Windows 用有时限的 `stay-awake` 防止测试机也因空闲入睡。面板回切通过 UI Automation 调用离线 Mac 的按钮，不模拟按键。若失败，恢复动作单独记账。

- 00:05 在线对照。Mac 以 CLI 临时保持，Windows 接棒 5 秒后交回。00:05:24 Mac 两个 USB 设备消失，32 秒鼠标接收器、33 秒键盘以新设备 ID 重现。
- 00:09 首轮睡眠。Windows 已确认 DP（0x10）。Mac 00:09:18 开始睡眠，键鼠均在 Windows。44.358 秒点击离线 Mac，44.695 秒内核记录 wifibt 暗唤醒，45 秒转 FullWake。Mac 到 50 秒才清除睡前旧连接，在此之前连续拒绝新连接。Windows 45 秒首次断开即取消准备，51 秒连接稳定后没有继续交棒。核对 Windows 仍持棒、DP 和两件 HID 后，另发一次在线交棒恢复 USB-C（0x0F）。这一轮单击切回失败。
- 修复后只在唤醒窗口内等同一目标重连，每次重建准备消息 ID，切换前再次核对持棒方。已验证安装版助手能在默认策略下按对端在线状态置 SleepDisabled 为 1，标记属于面板进程，面板退出后恢复为 0。

### 修复版复测

两端均为验证快照 `db72e04` 对应的 0.1.1 代码，Mac 用本机 Tauri 构建，Windows 用 [Pack 安装包](https://github.com/Rossettaylm/deskbaton/actions/runs/50335229429)。以下是两机本地时钟的采样值，包含轮询误差。

| 合盖接电真睡 | Windows 面板点击 | Mac 内核唤醒 | Windows 确认已交棒 | Mac 两件 USB 均就绪 |
| --- | --- | --- | --- | --- |
| 26 秒 | 00:17:32.166 | 00:17:32.461 | 00:17:38.736 | 00:17:43.516 |
| 62 秒 | 00:20:05.195 | 00:20:05.553 | 00:20:13.165 | 00:20:17.231 |

两次各调用一次离线 Mac 按钮，均有短暂断线和重新连接，未触发额外恢复唤醒。两次 airportd 均记录 `was woken by WiFi, have wakeParams[1]`。第一轮 Windows 在接棒后第 3 秒还未枚举出 USB。第二轮改在第 8 秒、Mac 离线后和点击前采样，三次都看到键盘 05AC:024F 和鼠标 0B05:1ACE。切回后两件设备均从 Windows 消失，Mac 上出现新的 USB 设备 ID，键盘和鼠标 HID 驱动可用。P275MV 从 DP（0x10）回到 USB-C（0x0F），Mac 报告 144 Hz。用户保持合盖，确认外屏画面、鼠标点击和键盘输入均正常。

结束后两端按原配置启动，关闭调试入口并重新连通，Mac 持棒。已清理 Windows 临时任务。Mac 退出时 SleepDisabled 为 0 且标记消失，恢复默认运行后 Windows 在线，面板重新持有长时 guard。超过 1 小时的睡眠和电池供电未覆盖。
