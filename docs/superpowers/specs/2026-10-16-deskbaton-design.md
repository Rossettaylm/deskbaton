# DeskBaton 产品与架构设计

2026-12-27 更新 · 当前主线为[单屏双电脑交棒体验](2026-12-19-dual-computer-handoff-design.md)。本文定义产品边界和架构，专项设计定义交互与验收，[TODO](../../../TODO.md)记录执行顺序和完成状态。

## 1. 目标

DeskBaton 面向在同一局域网内使用多台设备的个人。先让一台显示器、一套键鼠在两台电脑之间可靠切换，再让信息和任务跟随用户正在使用的电脑。长期方向是个人跨设备协作助手。

| 用户要做的事 | 当前体验 | 下一步 |
|---|---|---|
| 切到另一台电脑 | 按热键或点「切换到」，显示器内置 KVM 跟随输入源 | 一次操作完成双向交棒。合盖 Mac 无需打开，等待中有反馈，失败后仍有恢复路径 |
| 把内容带过去 | 两台电脑间文字和图片实时同步，文件主动发送，切屏不触发传输 | 手机与两台电脑共享剪贴板，手机发文件默认选当前持棒电脑 |
| 知道另一台电脑发生了什么 | 面板显示[对端基础状态](2026-12-19-peer-status-design.md)和传输状态 | 后续只接收主动订阅的任务事件，减少为了查看进度而切屏 |
| 切换整个桌面场景 | 电脑切换画面和键鼠，Android 端联动音箱选源 | [手机一次选择电脑和音源](2026-12-26-android-desktop-scenes-design.md)，支持手动只重发声音。电脑热键继续独立工作 |
| 让另一台设备做事 | 交棒和文件快传可按需唤醒对端 | 后续探索独立唤醒和明确授权的操作，结果回到当前设备 |

优先解决日常桌面上能反复验证的问题。安全和可恢复性优先，正常操作尽量一步完成。沿用热键、单页托盘面板和系统分享入口，不为低频功能增加常驻操作步骤。

## 2. 范围

### 当前支持与验证边界

- 桌面端面向 macOS 和 Windows。优先验证接电合盖的 Apple Silicon MacBook 与 Windows 台式机，共用一台支持 DDC/CI 和内置 KVM 的显示器。切换写 VCP `0x60`，键鼠由显示器随视频切换。不同型号的输入源编码和跟随行为须独立验证。
- [发现与配对](2026-10-17-pairing-design.md)使用局域网、双向 TLS 和证书指纹固定。日常按[零配置设计](2026-10-17-zero-config-design.md)在两端分别同意，自动学习接口。无需云账号，不开放公网控制。
- [在线与离线交棒](2026-10-18-offline-switch-design.md)区分 Mac 和 Windows。两端默认允许自然睡眠，按需唤醒。唤醒信号、在线、持棒、键鼠可用分别判断。
- [剪贴板和主动快传](2026-12-19-clipboard-file-interaction-design.md)不依赖切换。离线时每台电脑只保留最新一次有效复制，待发内容 10 分钟后丢弃，保护离线期间本机新复制，过滤敏感标记，超过 32 MiB 跳过。普通内容不展示正文或历史。文件只在用户选择发送后传输。
- [显示器面板](2026-10-16-display-panel-design.md)和[亮度与声音](2026-10-27-display-levels-design.md)保留。可识别多台显示器或管理多台已配对电脑，多屏整机交棒和多机轮换仍待设计验证。

### 应用图标

Mac、Windows 与 Android 的应用和面板图标统一使用橙色圆角底、白色实心显示器和橙色向右箭头。单色托盘图标用镂空箭头。

### 桌面设置页

设备管理展开后随设置页整体滚动，列表不单独限高。设置页隐藏系统滚动条，保留滚轮、触控板和键盘滚动。

### 手机场景联动

[手机电源控制](2026-12-27-phone-power-design.md)分别授权状态、睡眠和唤醒。离线只显示最后已知信息。睡眠、单独唤醒均不联动屏幕和音箱。关机暂留方案。三端同步升级。

Android 的[弹窗与设备菜单](2026-12-26-android-desktop-scenes-design.md#手机弹窗与设备菜单)共用首页的深浅主题和操作样式。场景、电源、配对和音箱操作的短暂提示统一用[应用内 Toast](2026-12-26-android-desktop-scenes-design.md#手机操作提示)，等待进度和需要持续处理的状态留在页面。手机按电脑分别显示[睡眠受限原因](2026-12-27-phone-power-design.md#手机体验)，保持原有交棒、唤醒与传输保护。

首批落地[手机场景首页与电脑联动](2026-12-26-android-desktop-scenes-design.md#联动首版的实现边界)。协议 v12 在现有双向 TLS 监听端口按首帧分流，手机只使用独立的通道 4。电脑每端独立核对配对码、固定手机证书、指定唯一目标和授权。手机不登记为普通对端。手机可请求现有协调器交棒、只读复核，或在单独授权后选择本机预设的 HDMI 1。手机不能传入任意输入码。电脑只报告成功写入，不等待手机。台式机和 Mac 要一起更新。

### 后续方向

按[方案 A](2026-12-27-phone-desktop-flow-discussion.md)规划三端共享剪贴板。公司设备只保留微信输入法的跨端粘贴，不加入 DeskBaton。[一加离线验证](../../research/2026-12-27-android-clipboard.md#离线实测)未通过后台读取，现阶段保留原有输入法跨设备粘贴和双电脑同步，优先推进主动分享。后台读取和来源识别均通过后再试「同步空间」。来源直接发给各已授权设备，持棒状态不限制接收范围。仅允许在接收端手动复制已送达的最新一条。确认共存后再评估手机自动写入。

手机从系统分享入口主动发文件，默认选唯一、可信、在线且已授权的持棒电脑，显示目标名称。切换中、Switch 占屏或状态不明时手选。提交前若目标改变，重新确认，发送后不自动改投。电脑可向打开应用的手机回传文件。打开链接需要明确操作。

手机不参与持棒、热键轮换或长期保持唤醒。手机请求切屏仍由持棒电脑判断并执行，不能绕过 DDC 所有权。现有 v12 手机控制权限不包含剪贴板。后续按设备分别授权自动同步和主动传输。接入时再扩展协议，不影响原双电脑独立工作。

[电脑端与手机端桌面场景方案](2026-12-26-android-desktop-scenes-design.md)规定两种入口。手机发起时，在持棒电脑成功写入输入源后联动音箱。电脑通过面板或热键发起时，完成授权和音源绑定的指定手机在前台默认跟随。没有可用手机时照常交棒。手机首页显示联动状态，点「同步音箱」只为当前已确认的电脑重发音源。Switch 仅作为外部输入源。在持棒电脑切入固定的 HDMI 1 后，手机只发一次 LINE 2。回程见[自动搜源实测](../../research/2026-12-27-p275mv-switch-return.md)。手机在单独授权后可直接唤醒点选的电脑。用户让 Switch 休眠，显示器自动搜源或手动选到电脑。若先搜到另一台，由这台持棒电脑执行原交棒。回程在目标电脑确认接管后才发音源，不从非当前接口写 DDC。

手机首页另设「音箱音量」。减、静音切换、加只接受用户本次点按，直接发红外，与电脑「系统音量」分开。交棒、切场景、前台跟随和重连均不触发音量操作。

一加 15T 独立测试应用已[实测三路红外直选、音量加减与静音切换](../../research/2026-12-26-edifier-rc12b.md)。Mac 蓝牙开启且手机未抢占音箱时，Mac 自动回连已确认。手机日常版只发红外，不主动连接音箱。[独立只读检查](2026-12-27-speaker-remote-probe-design.md#独立的蓝牙服务检查)确认手机短连 R1700BT+ 的低功耗蓝牙服务时 Mac 持续出声一次。调音能力、合盖唤醒后的实际输出与完整场景仍需单独验收。

任务通知、远程锁屏与休眠、预定义任务及结果回传按实际使用需求推进。屏幕预览先验证合盖切走后能否获取有效画面。多屏整机交棒保留原方向，等具备多屏条件再设计。软件键鼠、跨屏拖拽、HID 配件、更多平台及 AI 调度暂缓。

## 3. 硬件与环境假设

| 项目 | 值 | 是否已验证 |
|---|---|---|
| 显示器 | 泰坦军团 P275MV（Mini-LED，带 KVM，USB-C 65W PD） | 型号已确认 |
| Windows 接法 | DP 视频 + USB-B 上行，有线网 | 已确认 |
| Mac 接法 | 单根 USB-C（视频 + USB + 供电），Wi-Fi，合盖 | 已确认 |
| KVM 跟随输入源（DP ↔ USB-B，USB-C ↔ USB-C） | 2026-10-16 在 P275MV 上实测：切到 DP 约 4 秒后键鼠离开 Mac 并能操作 Windows，切回后回到 Mac | 已验证 |
| 输入源编码（按实测学习） | P275MV 实测 USB-C = `0x0F`、DP = `0x10`，与常见值不同但不撞码 | 已验证（`docs/research/2026-10-16-p275mv-ddc-probe.md`），做成配置项 |
| 显示器只接受当前活跃输入口发来的 DDC 命令 | 按最坏情况设计；实测画面在 DP 时 Mac 的读请求只收到 Null Message | 读取已证实，写入未测 |
| 未保持唤醒时合盖 Mac 切回可能睡着 | 实测：切走时 Mac 仍有外接屏，不睡；**切回时 USB-C 重新协商，外接屏短暂消失，触发合盖睡眠**，键鼠在睡眠后才接入 | 已验证（`docs/research/2026-10-16-p275mv-ddc-probe.md`） |
| 合盖睡眠的 Mac 能被 Wi-Fi 魔术包唤醒 | 实测：睡 45 秒和约 30 分钟后，Windows 发魔术包都能唤醒，无需睡眠代理和配件；目标 MAC 须为 `en0` 当前在用的（私有）地址 | 已验证（`docs/research/2026-10-17-mac-wifi-wol-probe.md`）；超过 1 小时、电池供电未测 |

[近期交棒实测](../../research/2026-12-18-sleep-wake.md)区分了免切屏唤醒和真实交棒。接电合盖 Mac 真睡 26 秒、62 秒后的单击回切已确认画面和键鼠。长睡与电池供电仍需单独验收。

## 4. 架构总览

两台机器各运行一个 `deskbaton` agent，结构相同。核心层只依赖端口接口（trait），各平台实现由 agent 组装后注入。

```mermaid
flowchart LR
    subgraph Core["baton-core（与平台无关）"]
        CO[交棒协调 Coordinator]
        WC[唤醒链 WakeChain]
        HP[交棒参与者 HandoffParticipant]
    end
    subgraph Ports["端口实现（按平台）"]
        DC[DisplayControl<br/>baton-display]
        PW[PowerControl / Waker<br/>baton-power]
        IR[InputRouter<br/>baton-input]
        PL[PeerLink 多通道<br/>baton-net]
        CB[ClipboardSync<br/>baton-clipboard]
    end
    HK[热键] --> CO
    CO --> DC & PW & IR & PL
    CO --> WC --> PW
    CO --> HP
    CB -. 实时同步 .-> PL
    DC -- DDC/CI --> MON[显示器]
    PL <-- TLS / 局域网 --> PEER[对端 agent]
```

**关键不变量**：任一时刻，键鼠和画面都在同一台机器上，这台机器就是"持棒方"。只有持棒方会响应热键并发 DDC 命令。

## 5. 模块

### 5.1 代码组织（Cargo workspace）

```text
crates/
  baton-core/       领域类型、协议消息、配置、端口接口、唤醒链、协调器。不依赖系统 API，可完整单测
    src/ids.rs          DeviceId / HandoffId / DisplayId / InputCode / MacAddr
    src/config.rs       Config、DisplayMode、InputRouting、PowerConfig、WakeMethod
    src/protocol.rs     Message（JSON，tag = type）
    src/state.rs        AgentState
    src/ports.rs        DisplayControl / PowerControl / Waker / InputRouter / PeerLink / ClipboardAccess
    src/channel.rs      ChannelId：control / clipboard / file
    src/participant.rs  HandoffParticipant：交棒时打包、接收随身数据
    src/wake.rs         WakeChain：按配置顺序尝试唤醒方式
    src/coordinator.rs  Coordinator + Ports
  baton-display/    DisplayControl：macos（经 baton-macos-sys）、windows（Dxva2）；quirks 厂商怪癖
  baton-power/      PowerControl：macos、windows；wake/ 下为 WolWaker、HidDongleWaker、PromptWaker
  baton-input/      InputRouter：MonitorKvmRouter；software/ 下为 SoftwareRouter + InputShareBackend（deskflow、native）
  baton-net/        identity（持久化 TLS 身份）、pairing（配对码与信任判定）、store（设备档案 peers.toml）、
                    discovery（mDNS）、iface（网卡 MAC）、frame（带通道号的分帧）、mux（控制优先的发送调度）、TcpPeerLink
  baton-clipboard/  ClipboardAccess（基于 clipboard-rs）+ ClipboardSync 参与者
  baton-files/      文件快传运行时：收发线程、.part 落盘、接收位置与剩余空间、传输期 AwakeGuard
  baton-macos-sys/  ObjC 胶水（native/*.m）+ FFI 声明，只在 macOS 编译
  baton-agent/      库 `Agent::start`：恢复睡眠设置、加载身份与档案、启动链路，协调器跑在独立线程。
                    无界面程序 deskbaton：主线程运行系统事件循环（macOS 为 native 中的 NSApplication，
                    Windows 为消息循环），全局热键依赖它分发；`--stdin` 可用回车代替热键调试；
                    Ctrl+C 经 Shutdown 事件退出，退出前释放保持唤醒
  baton-cli/        调试工具 deskbaton-cli：displays / get-input / set-input / wol / stay-awake / debug
  baton-gui/        面板 deskbaton-gui（Tauri 2）：进程内运行 agent；显示器信息、切换输入源、设备配对。
                    设计见 `2026-10-16-display-panel-design.md`、`2026-10-17-pairing-design.md`
```

**扩展方式**：新增一种能力只需新增对应 trait 的实现并在 agent 里注入，不改核心层。例如：

- 纯软件模式：实现 `InputShareBackend`；
- 新的唤醒方式：实现 `Waker` 并在 `WakeMethod` 加一个枚举值；
- 新的互联能力：分配一个 `ChannelId`，实现 `HandoffParticipant`（交棒时触发）或直接收发该通道的帧（随时触发）；

### 5.2 DisplayControl

```rust
pub trait DisplayControl: Send + Sync {
    fn list(&self) -> Result<Vec<DisplayInfo>>;
    fn get_input(&self, display: &DisplayId) -> Result<InputCode>;   // 多数显示器只在本机是活跃输入时响应
    fn set_input(&self, display: &DisplayId, input: InputCode) -> Result<()>;
}
```

| 平台 | 实现 |
|---|---|
| Windows | `GetPhysicalMonitorsFromHMONITOR` + `GetVCPFeatureAndVCPFeatureReply` / `SetVCPFeature`（Dxva2） |
| macOS | 移植 m1ddc（MIT）的 IOAVService 读写到 `baton-macos-sys/native/ddc.m` |

目标显示器由 `DisplayInfo::select` 选择：配置为 `auto` 时要求恰好一台，否则按型号子串匹配。

- macOS 的 `DisplayId` 取 framebuffer 的 EDID UUID；同一 UUID 出现多次时，后出现的追加 `#序号`。
- Windows 的 `DisplayId` 为 `\\.\DISPLAYn#序号`。Dxva2 给出的描述多为「通用即插即用监视器」，型号和序列号改从注册表 `Enum\DISPLAY\…\Device Parameters\EDID` 解析；读不到 EDID 时退回 Dxva2 描述。
- MCCS 报文的拼装和回包校验在 Rust 侧（`baton-display/src/mccs.rs`），原生层只做原始 I2C 读写。回包的长度、校验和、VCP 编码任一不对都按错误处理，不当作编码 `0`；读写失败共尝试 3 次，间隔 200 毫秒。
- 输入源（VCP `0x60`）只取低字节。

### 5.3 PowerControl 与唤醒链

```rust
pub trait PowerControl: Send + Sync {
    fn stay_awake(&self, duration: Duration) -> Result<AwakeGuard>;  // 含合盖睡眠；到期或 guard 释放后恢复；Duration::MAX 表示直到释放
    fn wake_display(&self) -> Result<()>;
    fn restore_sleep(&self) -> Result<()>;                           // agent 启动时恢复上次异常退出的残留
}
pub trait Waker: Send + Sync {
    fn method(&self) -> WakeMethod;
    fn wake(&self, target: &WakeTarget) -> Result<WakeOutcome>;      // Sent / NeedsUser(提示)
}
```

**Mac 的 `stay_awake`**：执行 `pmset -a disablesleep 1`（置 `SleepDisabled`）关闭包括合盖睡眠在内的所有睡眠，同时持有 `PreventUserIdleSystemSleep` 和 `PreventUserIdleDisplaySleep` 断言（后者等价 `caffeinate -d`，避免交出控制权期间显示器空闲关掉、切回时 USB-C 无视频）；恢复时执行 `pmset -a disablesleep 0` 并释放断言。`SleepDisabled` 已在 MacBook Pro + P275MV 上验证可挡住切回时的合盖睡眠。

- 不使用 `IOPMrootDomain` 的 `kPMSetClamshellSleepState`：它写的是 powerd 自己管理的位，外接屏消失时 powerd 会把它改写回 0，内核随即判定合盖睡眠。能被 powerd 计入的 `AppliesOnLidClose` 断言需要 Apple 私有 entitlement。
- 特权来源：开发版一次性写入 `/etc/sudoers.d/deskbaton`，只允许当前用户免密码执行 `/usr/bin/pmset -a disablesleep 1` 和 `/usr/bin/pmset -a disablesleep 0` 两条完整命令；agent 用 `sudo -n` 调用。由 `deskbaton-cli sleep-helper install / uninstall / status` 管理，写入前用 `visudo -cf` 校验。安装版（`.app`）改为 `SMAppService` 登记的助手，只执行同一对命令，见 `2026-10-18-installer-design.md`。
- 规则未安装、`sudo -n` 失败、或安装版助手未允许时，`stay_awake` 只持有断言并记录警告，不阻断交棒；托盘 / 底栏提示见安装器设计。
- `SleepDisabled` 重启后仍然保留，所以标记文件放在 `~/Library/Application Support/DeskBaton/`，不放临时目录；只有标记存在时 `restore_sleep` 才执行 `disablesleep 0`，不改动用户自己设置的值。

- 多个 guard 可以重叠，按引用计数共用一个系统级开关，最后一个释放或到期时恢复；释放会等待正在进行的恢复完成，保证进程正常退出前已恢复。
- 无法读取原值、原值已开启或无法写入恢复标记时，仅持有临时断言，不改系统设置。助手调用结果不明时保留标记，留给释放或重启时复核。
- 开启时写标记文件，恢复后删除；agent 启动时发现标记就执行恢复（`restore_sleep`），处理崩溃或被强杀的情况。
- `wake_display` 用 `IOPMAssertionDeclareUserActivity` 声明本地用户活动。

**Windows 的 `stay_awake`**：`PowerRequestSystemRequired` 拦住系统睡眠，不拦显示器；最后一个 guard 释放或进程退出即恢复。详见 `2026-10-18-offline-switch-design.md`。

使用场景：

1. Mac 和 Windows 默认 `stay_awake_until = "on_demand"`。在线、持棒、交出控制权、心跳和剪贴板同步均不申请保活。剪贴板不唤醒离线设备，重连后按原有有效期和冲突规则补发。
2. 交棒按需唤醒离线目标。接棒方收到 `prepare` 后申请 60 秒保护并 `wake_display`。成功后沿用剩余时间，覆盖画面到达后键鼠接入的间隙；失败、超时、再次交出或退出时提前释放，不因在线续期。
3. Mac 的 `kern.wakereason` 含 `wifibt` 时发 `Event::NetworkWake`，点亮显示并保护 60 秒等待重连。收到 `prepare` 时由接棒保护接替。`rtc` 定时暗唤醒不发该事件。
4. 主动发文件可唤醒离线目标。双方从同意传输到会话结束独立保活，取消、断线或失败也释放；等待确认不申请保活。并发保护由 `SharedSwitch` 计数。
5. 兼容显式配置：`peer_offline` 仍在任一已配对对端在线期间保持，`duration` 仍在交出控制权后保持 `power.stay_awake_secs` 秒。

**唤醒链**（`WakeChain`，顺序由 `power.wake_chain` 配置）：

| 方式 | 适用对象 | 首版状态 |
|---|---|---|
| `Wol` | 有线网络的 Windows；Wi-Fi 下合盖睡眠的 Mac | 已实现；Mac 已实测可用 |
| `HidDongle` | 合盖睡眠的 Mac：常插在 Mac 上的 USB / BLE HID 配件，收到局域网指令后模拟一次按键。因为它在 Mac 睡眠前就已接入，可以作为唤醒源 | 接口已留，按需评估（Wi-Fi 魔术包不可用的网络环境） |
| `Prompt` | 兜底 | 已实现 |

**用 `Wol` 唤醒 Mac**（实测见 `docs/research/2026-10-17-mac-wifi-wol-probe.md`）：

- 前提：「唤醒以供网络访问」开启（`pmset womp 1`），入睡前内核有 `MAGICWAKE en0` 断言。airportd 的「WoW is not active」不代表收不到魔术包，不作判据。
- 目标 MAC：`en0` 当前在用的地址。启用私有 Wi-Fi 地址时它不等于硬件地址，所以由 agent 在 `hello.wol_mac` 上报承载该连接的网卡当前 MAC，对端写入设备档案；配置里的 `peers[].wol_mac` 只作兜底。该网络的私有地址须为「固定」，「轮换」会让档案里的地址失效。
- 发送：已知对端 IPv4 匹配直连网段时，绑定最长前缀匹配的本机地址，只向受限广播、该子网广播和对端 IP 的 UDP 9 发包。无匹配时只广播，跳过回环和点对点隧道。共三轮，间隔 500 ms。首轮同步发送，agent 在后台补发，CLI 等待发完。发送结果只说明本地 UDP 提交情况。Mac 仍须通过配对握手并返回 ready 才切屏，Windows 保持原离线策略。
- macOS 的完整唤醒通知可能晚于暗唤醒。收到系统将睡眠通知后，记录 `kern.waketime`，仅在等待完整唤醒期间每秒检查一次。每次时间戳改变时检查原因，完整唤醒时再检查并停止轮询。启动、取消睡眠和重复通知不得重放旧原因。见[双端调研](../../research/2026-12-18-sleep-wake.md)。
- 魔术包只把 Mac 唤到暗唤醒。平台在醒来时读 `kern.wakereason`，含 `wifibt` 则发 `Event::NetworkWake`：协调器立刻 `wake_display` 并短时 `stay_awake`。
- 系统约每 15 分钟会因 `rtc` 定时任务暗唤醒一次，持续几十秒后自行睡回。agent 不能把醒来本身当作交棒信号，也不为 `rtc` 发 `NetworkWake`。
- 旧连接在网络唤醒后才被判离线时，短时 guard 仍须覆盖重连窗口。默认策略下新握手不延长保护。

USB-C 链路上的 KVM 键盘、蓝牙 HID 两条路径不再作为 M0 必测项。

### 5.4 InputRouter

```rust
pub trait InputRouter: Send + Sync {
    fn acquire(&self) -> Result<()>;                 // 本机成为持棒方后
    fn release(&self, to: &DeviceId) -> Result<()>;  // 本机交出控制权前
}
```

- `MonitorKvmRouter`：空实现，键鼠由显示器 KVM 跟随。
- `SoftwareRouter`：委托给 `InputShareBackend::focus(target)`。后端有两种：Deskflow（独立进程，保持与 GPL-2.0 代码的进程隔离）和自研（参考 Lan Mouse）。

### 5.5 PeerLink

握手见[配对设计](2026-10-17-pairing-design.md)，交互以[零配置设计](2026-10-17-zero-config-design.md)为准。

- **身份**：首次启动生成自签证书并持久化，证书指纹即设备身份。双向 TLS 1.3，TLS 层只验证对端持有证书私钥（加密库用 ring，不用含 OpenSSL 许可证成分的 aws-lc）。
- **发现**：mDNS 服务类型 `_deskbaton._tcp.local.`，默认端口 47800，TXT 带证书指纹。
- **配对**：握手时先交换承诺和随机数，面板显示对方名称、系统和 IP，不显示配对码。双方都同意后固定对方指纹，写入设备档案 `peers.toml`。
- **令牌**：两端配置相同的 `network.token` 时，`hello.auth`（令牌对「角色、发送方名称、双方证书指纹」的 HMAC-SHA256）校验通过即自动配对，不弹窗。中间人终止 TLS 时两端看到的指纹不同，证明无法通过。
- **传输**：TCP + TLS，一对机器复用一条控制连接传输心跳、交棒和剪贴板。文件数据另建独立的 TLS 连接，见 5.7。
- **心跳**：每 2 秒一次，走控制通道；连续 3 个周期收不到任何帧就判定对端离线。
- **拨号**：自动拨号发现的设备和档案里的设备（有令牌时还有配置了 `address` 的对端），每 2 秒重试；地址依次取 mDNS、档案、配置。双方都发出并收到 `pair_accept` 后才登记连接、报告上线。双方同时互拨时，两端都保留由名称较小一方拨出的连接，被替换的连接静默关闭，不报离线。

### 5.6 协议消息

| 消息 | 方向 | 含义 |
|---|---|---|
| `hello { device_id, protocol_version, platform, input_code, wol_mac, listen_port, auth? }` | 双向 | 交换身份、操作系统（`macos` / `windows` / `linux` / `other`，供界面标识设备）、本机输入源编码、WoL MAC（承载该连接的网卡当前地址）、监听端口、令牌证明（可选） |
| `pair_commit` / `pair_nonce` / `pair_reveal` | 握手 | 配对码的承诺与随机数交换 |
| `pair_pending` / `pair_accept` | 双向 | 需要用户确认配对 / 已信任对方 |
| `heartbeat { state }` | 双向 | 状态同步 |
| `prepare { handoff_id }` | 持棒方 → 接棒方 | 准备接棒 |
| `ready { handoff_id }` | 接棒方 → 持棒方 | 已完成接棒准备，不能据此确认物理画面 |
| `taken { handoff_id }` | 接棒方 → 持棒方 | 已确认成为活跃输入 |
| `abort { handoff_id, reason }` | 双向 | 放弃本次交棒 |

以上消息和接口变化消息 `input_code` 都走控制通道。文件会话在控制通道协商，独立文件连接以 `file_hello` 或 `file_pull_hello` 开始。详见[文件快传](2026-10-19-file-transfer-design.md)和[单向可入站时的回拨](2026-12-19-clipboard-file-interaction-design.md)。

### 5.7 多通道传输

**帧格式**

```text
| len: u32 大端 | channel: u8 | kind: u8 | payload |
  len = 1 + 1 + payload 长度，单帧不超过 1 MiB
```

| channel | 用途 | kind |
|---|---|---|
| `0` control | 交棒、心跳、状态 | `0` = JSON `Message` |
| `1` clipboard | 剪贴板实时同步 | `0` Begin（JSON 元数据）/ `1` Chunk（原始字节）/ `2` End / `3` Cancel |
| `2` file | 文件快传，只在文件连接上出现（见 `2026-10-19-file-transfer-design.md`） | `0` Manifest / `1` FileBegin / `2` Chunk / `3` FileEnd / `4` Done |
| `3` status | [对端基础状态](2026-12-19-peer-status-design.md) | `0` = JSON 快照或撤销，单帧上限 256 字节 |
| `4`–`255` | 预留 | 由各通道自行定义 |

**剪贴板通道的传输单元**是一次 transfer：Begin 帧携带 `{ transfer_id, handoff_id, format, total_len, sha256 }`，之后是若干 Chunk 帧（每块 64 KiB），最后是 End 帧。接收方校验长度和哈希后才交付。任一方可以发 Cancel 中止。

- Chunk / End / Cancel 的负载以 8 字节大端 `transfer_id` 开头（Chunk 后接原始字节），同一通道上交替发送的多个 transfer 据此区分。
- 单次 transfer 上限 256 MiB（`MAX_TRANSFER_LEN`），超过时发送方拒绝、接收方丢弃；参与者自己的上限（如 `clipboard.max_bytes`）更小。
- 线上格式版本 `PROTOCOL_VERSION = 12`。三端须同时升级。v12 增加手机逐台查看状态和请求睡眠。v11 增加手机独立唤醒授权、网卡地址和点亮本机输出请求。v10 增加单独授权的 HDMI 1 动作。v9 新增独立手机控制器通道。v8 新增独立状态通道，控制帧优先，待发快照只保留最新一份。v7 在 `Begin.format` 中携带剪贴板同步元数据，详见[同步设计](2026-12-19-clipboard-file-interaction-design.md)。

**发送调度**（`mux`）：每条连接一个写任务，维护两个队列。
- 控制队列永远优先发送；
- 数据队列按 transfer 轮转，每次只发一个 Chunk。

这样控制帧最多只需要等一个 64 KiB 的块，大数据堵不住交棒和心跳。

**为什么不用 QUIC**：局域网里单条 TCP 的队头阻塞影响很小，用分块加优先级就够了；TCP 依赖更少，在 Windows 防火墙下也更省心。

### 5.8 交棒参与者与剪贴板同步

```rust
pub trait HandoffParticipant: Send + Sync {
    fn channel(&self) -> ChannelId;
    /// 交出控制权前调用：返回要带给接棒方的数据（None 表示本次不带）
    fn pack(&self, to: &DeviceId) -> Result<Option<Payload>>;
    /// 接棒方收到完整数据后调用
    fn unpack(&self, from: &DeviceId, payload: Payload) -> Result<()>;
}
pub trait ClipboardAccess: Send + Sync {
    fn read(&self) -> Result<Option<ClipboardContent>>;   // Text(String) | ImagePng(Vec<u8>)
    fn write(&self, content: &ClipboardContent) -> Result<()>;
}
```

```rust
pub trait PeerLink: Send + Sync {
    fn send(&self, to: &DeviceId, msg: &Message) -> Result<()>;                // 控制通道，优先发送
    fn send_data(&self, to: &DeviceId, channel: ChannelId,
                 handoff_id: HandoffId, payload: Payload) -> Result<()>;      // 数据通道，排队后立即返回
    fn set_local_state(&self, state: AgentState);                              // 随心跳发给对端
}
pub enum Event { Hotkey, PeerOnline(PeerInfo), PeerOffline(DeviceId),
                 Message { from, message }, Data { from, channel, handoff_id, payload }, Shutdown }
```

握手和心跳由链路自己维护：协调器在交棒中会等待最长 `handoff_timeout_ms`，心跳不能依赖它。链路收到的一切以 `Event` 送入协调器的事件队列；热键也是一种 `Event`。面向用户的提示经 `Notifier` 端口输出。

**协调器**在交棒第 5 步并行调用所有参与者的 `pack`，结果经各自的通道发送。参与者失败只记日志，**不影响交棒**。

**ClipboardSync / ClipboardBridge**（`baton-clipboard`）：见[当前同步规则](2026-12-19-clipboard-file-interaction-design.md)。实时经通道 `1` 发送，`handoff_id = 0`；`pack` 不再带数据。失败仍不得阻断交棒。

## 6. 交棒流程

本节记录现行机制。本地进度反馈、持棒复核和故障恢复见[交棒专项设计](2026-12-19-dual-computer-handoff-design.md)。

### 6.1 状态

`Holding`（持棒）/ `Idle`（不持棒）/ `HandingOff(id)` / `Receiving(id)`。
启动时 `refresh_state`：`get_input` 读到本机的输入源编码即为 `Holding`，否则为 `Idle`。热键和面板请求都重新读取输入源，即使缓存为 `Holding` 也不例外。读取失败清除持棒，允许手动恢复后重试。

协调器是事件驱动的状态机：`handle(event, now)` 处理事件，`tick(now)` 处理超时和轮询，`next_deadline()` 给出下一次需要 `tick` 的时间。所有等待都不阻塞事件处理，测试用假时钟驱动。

### 6.2 流程（持棒方 A 按下热键）

1. A 核实本机持棒，再检查 B 的心跳。进度只在本机发布，重连不产生新的用户请求。
2. B 离线时，A 运行唤醒链。B 是 Windows / Linux / 其它：有输入源编码就复核本机持棒，再 `set_input`，不等 `ready` / `taken`，超时不切回（见 `2026-10-18-offline-switch-design.md`）。B 是 Mac 或档案里还没有 `platform`：结果为 `Sent` 就等 B 的配对连接恢复（最多 30 秒）；结果为 `NeedsUser` 就弹通知并结束。
3. B 上线（或被唤醒）后，A 立即发 `prepare`（上一步已经直接切走的除外）。合盖 Mac 醒来时可能仍持有睡前连接，导致前几次新握手后立即断开。仅在离线唤醒发起的交棒中，若发送准备消息失败或收到 `ready` 前断线，A 在原 30 秒窗口内等同一目标重新上线，用新交棒 ID 再准备。不得延长窗口、重复发 WoL 或接受旧 ID 的回包。切屏前复核 A 仍持棒。解除配对、明确拒绝和准备超时结束本次请求，切屏后按第 9 步恢复。
4. B 收到 `prepare` 后先 `stay_awake(60s)`，再调用 `wake_display()`，回 `ready`。A 等 `ready` 最多 3 秒。B 正在交棒或自己持棒时回 `abort`。
5. A 复核实际输入源属于本机、目标接口与本机不同后，才调用 `input.release(B)`，默认不申请额外保活。
   同时并行调用各交棒参与者的 `pack`，经数据通道发给 B，不等待传输完成。
6. A 调用 `set_input(B 的输入源编码)`；KVM 模式下，键鼠随之切给 B。
7. B 每 300 毫秒轮询一次 `get_input`，读到自己的编码就调用 `input.acquire()`，回 `taken`，进入 `Holding`。最长等 8 秒。默认保留第 4 步的保护至原定到期时间。
8. A 收到 `taken` 后进入 `Idle`，默认立即允许自然睡眠，独立文件传输不受影响。
9. A 超时没收到 `taken`（或 B 在此之前掉线、回 `abort`）：与写入报错一样，A 只读回输入源。确认在本机才收回键鼠并恢复持棒，否则进入 `Idle`，区分其他接口与位置未知，提示用显示器菜单恢复。禁止从非活跃口写回。第 2 步对非 Mac 离线直接切的那次不走这一步。B 轮询超时则回 `abort` 并进入 `Idle`。
10. B 收到完整的参与者数据后调用对应参与者的 `unpack`（可能早于或晚于 `taken`）。交棒被中止时，B 丢弃未交付的数据。

## 7. 错误处理

| 场景 | 处理 |
|---|---|
| DDC 写失败 | 按第 9 步复核，无论写入是否实际生效都不反切 |
| `stay_awake` 拿不到 `SleepDisabled`（特权助手未授权或执行失败） | 记录警告，继续交棒（合盖 Mac 切回时可能睡着，需要开盖）；托盘提示授权特权助手 |
| 唤醒链全部失败 | 对端是 Mac：通知用户手动唤醒。对端是 Windows 等且已有输入源编码：仍切画面，通知里附上原因 |
| 已切源、收到 `taken` 前对端掉线 | 只复核输入源，无法确认时提示手动恢复 |
| agent 崩溃或退出 | `AwakeGuard` drop 时恢复；下次启动时检查并清理残留的 `SleepDisabled` |
| 显示器"自动选择输入源"把画面跳回去 | 第 7 步超时后报错，提示关闭该选项 |
| 剪贴板读取、传输或写入失败 | 只记日志，不影响交棒 |
| 数据传输中途断线 | 剪贴板重连时仅补符合条件的最新内容。文件保留已完成项，由用户决定是否重发 |

## 8. 配置

路径：macOS 为 `~/Library/Application Support/DeskBaton/config.toml`，Windows 为 `%APPDATA%\DeskBaton\config.toml`。所有字段都有默认值。

```toml
name = "macbook"        # 本机名称，即对端的 peers[].name；默认取主机名
hotkey = "Ctrl+Alt+Space"
handoff_timeout_ms = 8000

[network]
port = 47800
# token = "两端相同的随机字符串"   # 可选：两端相同时自动配对，不弹窗

[display]
mode = "ddc"            # ddc | none
match = "auto"          # 或 EDID 型号子串
# input_code = 0x1B     # 示例。默认在本机操作键鼠时自动学习

[[display.inputs]]      # 显示器面板的输入源按钮；默认 DP 0x0F / HDMI1 0x11 / HDMI2 0x12 / USB-C 0x1B
label = "DP"
code = 0x0F

[input]
mode = "monitor_kvm"    # monitor_kvm | software（需再写 backend = "deskflow" | "native"）

[power]
stay_awake_until = "on_demand"      # on_demand | peer_offline | duration
stay_awake_secs = 300               # 仅 duration 模式使用
wake_chain = ["wol", "hid_dongle", "prompt"]

[[peers]]
name = "windows-desktop"
address = "192.168.1.20:47800"
wol_mac = "aa:bb:cc:dd:ee:ff"
```

`[[peers]]` 只作兜底（地址、WoL MAC），配对后可以不写。配对信息与设备档案存于同目录的 `peers.toml`，本机身份存于 `identity/`，都由程序维护，不写在配置文件里。

## 9. 测试策略

- **baton-core**：用假实现驱动协调器和唤醒链，覆盖正常交棒、各类超时、掉线、唤醒失败、并发热键。
- **baton-net**：分帧编解码单测；`mux` 调度单测（大数据传输期间控制帧的等待不超过一个块）；两个 agent 在本机回环地址上跑通配对、心跳、交棒消息和一次剪贴板 transfer。
- **baton-clipboard**：用假的 `ClipboardAccess` 测防回传、超限跳过、敏感内容跳过。
- **本地开发**：日常迭代跑受影响的测试。Mac 可用 `scripts/windows-dev.sh verify` 交叉编译、部署到已登录的 Windows 开发槽并做隔离回环，无需推送。真实切屏单独验收。提交用 `scripts/ship.sh` 执行本机检查并推送，不触发手动打包。
- **CI**：普通 `main` 代码推送只在 Windows 上跑 fmt、clippy 和测试。PR 和发布 tag 检查 Windows 和 macOS 的完整工作区。仅改根目录 Markdown 或 docs 下文档的推送和 PR 跳过。手动 CI 可选仅 Windows 或双平台。开发分支和 PR 只保留最新同类任务。
- **按需验证**：`scripts/verify-ci.sh` 将工作区快照推到专用 agent 分支，显式选择 Windows 检查（默认）、全平台检查（`--full`）或仅安装包（`--pack [windows|macos|all]`），Windows 验证包跑安装冒烟。相同分支、相同构建输入与验证范围复用正在运行的任务或产物仍有效的成功结果。失败、取消、产物失效或显式 `--force` 时重跑。正式发布独立验证 tag 所指提交。
- **发布**：Pack 只接受手动构建和版本 tag。只有推送版本 tag 才能创建 Release，先复用 CI 工作流做完整检查，成功后再创建 Release 并对两端更新包签名。手动出包不发版。
- **原硬件验收清单**（保留编号供旧文档引用，本阶段按[交棒专项第 5 节](2026-12-19-dual-computer-handoff-design.md)和[剪贴板专项第 6 节](2026-12-19-clipboard-file-interaction-design.md)验收）：
  1. 合盖 Mac 切到 Windows 后，5 分钟内切回，不需要开盖；
  2. 合盖 Mac 切走并睡眠超过 1 小时后，从 Windows 交棒，Mac 被唤醒并接管键鼠，不需要开盖；
  3. Windows 睡眠时从 Mac 切过去，WoL 生效；
     - 免切屏联调分别记录 Windows S3 和 Mac 合盖接电的入睡、对端发送时间、系统唤醒来源、30 秒内配对重连及 guard 释放后的状态。Mac 另检查暗唤醒转完整唤醒，排除定时维护、开盖及手动干预。该项与真实切屏、KVM 和长睡验收分开。
     - 真实切屏时先让 Windows 接管画面和 USB 键鼠，再让合盖接电的 Mac 真睡。Windows 面板只点一次离线 Mac，核对唤醒、重连、双方持棒状态、DDC 输入源、键鼠迁移，最后确认实际画面与键鼠操作。
  4. 关闭 Mac 上的 agent 后，系统睡眠策略恢复正常；
  5. 在 Windows 复制一段文字和一张截图，Mac 在线时立刻能粘贴、不必先切换；带敏感标记的剪贴板内容不会被同步。

## 10. 里程碑

| 阶段 | 优先验证 | 进入下一阶段的依据 |
|---|---|---|
| 当前 · 单屏双电脑 | 双向切换、合盖唤醒、离线直切、异常恢复、接棒后继续输入 | [交棒验收 H1–H8](2026-12-19-dual-computer-handoff-design.md)逐项有记录，区分模拟与实机。主设计第 9 节保留原验收编号 |
| 后续 · Android 联动 | [桌面场景 S1–S3](2026-12-26-android-desktop-scenes-design.md)覆盖配对、当前电脑、主动分享与双向快传，再验证唤醒、请求交棒和音箱联动 | 真机双向送达，切换中不误投；手机点一次，分别核对画面、键鼠和声音。手机连接与断开不影响电脑休眠和持棒 |
| 后续 · 电脑联动和外部输入 | S4 授权后默认前台跟随、S5 Switch 画面返回 | 电脑不等手机，不自动补发过期红外。手动同步只选音源。完整返回路径经实测后才开放相应自动化 |
| 远期 · 跨设备协作 | 任务完成和待确认提醒，再考虑按授权执行预定义任务 | 能在当前设备获知结果，取消授权后不再接收或执行，任务异常不影响交棒 |

执行顺序和维护事项见 [TODO](../../../TODO.md)。安装、更新与其他硬件的验证独立跟踪，不把无设备可测的扩展列为本阶段前置条件。

## 11. 风险

| 风险 | 影响 | 应对 |
|---|---|---|
| Wi-Fi 魔术包唤醒在部分环境失效（路由器不转发广播、长时间睡眠后网卡掉线、私有地址轮换等） | Mac 睡着时可能需要开盖 | 提示手动唤醒；可显式选用 `peer_offline`；超过 1 小时睡眠待实测 |
| 敏感剪贴板标记各平台不统一 | 可能误同步密码 | 跳过已知敏感标记，提供关闭同步的总开关 |
| 合盖控制必须用 root（无需 root 的 IOKit 接口已证实无效） | 需要特权助手，安装体验变差；`SleepDisabled` 是持久的系统设置，残留会让 Mac 一直不睡 | 首次运行引导授权；guard 释放、agent 启动时都恢复（标记文件兜底） |
| macOS 应用公证需要 Apple 开发者账号 | 未公证的应用首次打开会被拦 | 先在文档里写明处理方式，后续再申请账号 |
| GPL 许可证 | 对外分发必须开源 | 已确定以 GPL 开源 |
