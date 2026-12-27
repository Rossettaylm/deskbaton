# P275MV 从 Switch 返回电脑的实测

2026-12-27 · 单屏、合盖 Mac、Windows 与 Switch 底座。仅适用于这台显示器及本次接线。

| 路径 | 实际结果 |
|---|---|
| 当前电脑 → HDMI 1 | Switch 已亮屏时，用户确认手机「玩 Switch」可切入游戏画面并听到 LINE 2。HDMI 1 预设为 `0x11` |
| HDMI 1 有信号 → USB-C | 使用短时防睡保护，Mac 保持运行。从非当前接口请求 USB-C（`0x0F`）后仍然读不到本机输入，键鼠未回到 Mac。用户按显示器底部按键恢复 |
| HDMI 1 有信号 → DP 或 USB-C | Windows 点亮输出、请求 DP（`0x10`），前后读取输入均报 `0xC0262589`。随后 Mac 点亮输出、按日常双帧方式请求 USB-C，仍无有效回读。用户确认画面留在 Switch，手动选到 Windows 后用 DeskBaton 正常交棒给 Mac |
| 自动模式，Windows 恢复输出 | 用户确认 Windows 没有抢走 Switch 的画面。手柄让 Switch 休眠后，显示器自动回到 Windows |
| 自动模式，Switch 已休眠 | 用户确认手机请求「玩 Switch」未能停在 HDMI 1，显示器回到 Windows。尚不能据此推断每次写入都会保留「自动」选项 |

两轮诊断均经单独许可，未操作音箱，临时防睡保护已结束。Windows 能看到 USB 设备、系统响应点亮请求、DDC 调用未报错，都不能代替显示器当前输入的有效回读。已唤醒的电脑无法可靠地从非当前接口切走正在显示的 Switch，日常程序不启用这种写入。

## 隔离验证

Android 0.5.1 与协议 v11 在独立模拟器和两台回环测试电脑完成配对。对两台分别选择「只唤醒」时，画面都留在原来的模拟 Mac。普通双向交棒和选择 HDMI 1 正常。点 Mac 后取消、重新等待，模拟先搜到 Windows，记录到恰好一次 Windows → Mac 交棒。再测直接搜到 Mac，原有请求计数没有增加。最后两台均已解除测试配对。

这些测试只验证操作顺序、状态回读和模拟切换。回环环境没有真实网卡唤醒目标和红外发射器，不能据此认定真实电脑已醒、音箱已切换或显示器会保持自动模式。

## 对无配件方案的影响

- 进入游戏前用手柄唤醒 Switch。若画面退回原电脑，重新核对输入，避免把本次 HDMI 请求当成已经出现游戏画面。
- 返回时只需要显示器先搜到任一台已配对电脑。若搜到另一台，先确认它确实持棒，再用正常交棒流程到达用户点选的目标。两台都没接管时只等待，保留底部按键选源。
- 没有证据表明 DP 固定优先于 USB-C。还需区分手机写 HDMI 后的行为、只有 Mac 输出、双机同时输出、无有效信号、键鼠归属和合盖真睡后接管。

参考 [原版 P275MV 产品资料](https://www.titanarmy.cn/product/media-p275mv/)、[本机 DDC 实测](2026-10-16-p275mv-ddc-probe.md)和 [ddcutil 关于切源后无法回切的说明](https://www.ddcutil.com/faq/)。其他型号的菜单顺序不作为本机自动搜源优先级的证据。

## 「自动」要一直开吗

日常建议保留「自动」，让 Switch 停止输出后显示器自行找回电脑。Mac 与 Windows 互切由[当前电脑直接选源](../superpowers/specs/2026-12-26-android-desktop-scenes-design.md)，无需来回改菜单。若要让 Switch 保持亮屏，可用底部按键退出「自动」并手选 USB-C 或 DP，之后恢复「自动」以便下次搜源。

[原版 P275MV 规格](https://www.titanarmy.cn/product/media-p275mv/)及[厂商下载页](https://www.titanarmy.cn/support/)未说明搜源次序、DDC 选源后是否保留「自动」，也未明确这款显示器可通过 HDMI-CEC 或独立 USB 通道切源。[ddcutil 的说明](https://www.ddcutil.com/faq/#switching-input-left-me-unable-to-switch-back)指出部分显示器切源后原接口会失去 DDC 控制。读回 HDMI 1 只能确认当前输入。若 Switch 休眠后不再搜源，先看显示器菜单是否仍为「自动」，再核对电脑是否已输出视频。

## Switch 进出时能省掉哪一步

用户复测后反馈整体基本可用，进游戏仍需先唤醒，切出仍需让 Switch 休眠。这次反馈没有逐项区分两台电脑、真睡唤醒或搜源次序，保留各项硬件验收。

- **进入游戏。** [任天堂的操作说明](https://support.nintendo.com/tw/switch/support/setting/play.html)支持用手柄 HOME 键唤醒。当前[「玩 Switch」](../../crates/baton-core/src/coordinator.rs)直接向显示器请求 HDMI 1，无法判断底座已经输出视频。可评估手机先点、留几秒按 HOME 再切的方式。倒计时只能调整操作顺序，无法确认主机已醒。
- **回到电脑。** 可以先在手机点目标电脑，趁电脑准备输出时长按 HOME 至少一秒并选「睡眠」。底座在手边时也可轻按一次主机电源键。保持 Switch 运行且不动显示器按键，当前接线还没有验证成功的回程路径。
- **手机独立控制的边界。** [任天堂的 HDMI 电源联动说明](https://www.nintendo.com/sg/support/qa/detail/34225)记录了主机唤醒带动兼容电视开机、电视关机使主机睡眠，不能由此推断选中 HDMI 1 就能唤醒主机。[JoyCon Droid 项目说明](https://joycondroid.gitbook.io/joycondroid/faq)明确其配对方案需要 root，也没有本机从睡眠唤醒的验证，日常版不依赖这条路径。
