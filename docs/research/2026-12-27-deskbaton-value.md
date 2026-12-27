# DeskBaton 值得为哪些用户做通用化

2026-12-27 · 对照 GitHub 项目自述和本仓库记录。未安装竞品，功能声明不代表在同一套接线上通过实测。

## 哪些用户已经有替代方案

| 用户的桌面 | 已有方案及适用范围 | 对 DeskBaton 的意义 |
|---|---|---|
| Mac 和 Windows 都醒着，共享一套键鼠和一台内置 KVM 的显示器 | [display-switch-control-diy](https://github.com/fanweng-code/display-switch-control-diy#readme) 在 MSI MPG 321URX 上由当前电脑按热键选另一路，两端独立运行。需要自行测量端口、配置和构建 | 接线和操作最相似。愿意自行配置的人，仅为切源就装两个联网程序的理由较弱 |
| Windows 和 Mac 各有键鼠，想碰哪台就看哪台 | [display-kvm](https://github.com/lovezongzi/display-kvm#readme) 提供双端安装包、配对、输入口探测和局域网委托。非当前端可以请当前端代发 DDC | 局域网委托和自动探测已有先例。共用一套 USB 键鼠时，另一台电脑还接收不到这套键鼠的操作 |
| 多屏，需要通过网络共享键鼠 | [VKVM](https://github.com/aluo96078/vkvm#readme) 记录了 MacBook Pro、Windows 和两台 ASUS 显示器的组合，支持主机与代理协作及软件输入转发。其 Auto Wake 指唤醒显示器 | 电脑仍在运行时点亮屏幕，和从整机睡眠恢复到可以接管，需分别验证 |
| Windows 常开，另一端是 Linux 或 Mac | [Moniswitch](https://github.com/galactrex/Moniswitch#readme) 由 Windows 控制各屏输入源，通过 Deskflow 等共享键鼠，macOS 标为实验性 | 没有内置 KVM 的用户也有选择。DeskBaton 的现有路径依赖显示器路由 USB |
| 已有外置 USB 切换器 | [display-switch](https://github.com/haimgel/display-switch#readme) 监听 USB 插拔，在各台电脑上触发 DDC，支持多屏 | 此类用户已有实体切换键，优先级可低于只有显示器内置 KVM 的用户 |

## 需要验证的差异

更值得验证的场景是「工作电脑合盖睡着，另一台电脑上还有刚复制的内容」。按一次热键，等待目标电脑恢复连接，再由当前电脑切源，确认键鼠可用，第一次粘贴也能成功。对照组可以用两端本地切源热键加原有文件共享工具。记录用户要做几次额外操作、多久能打字、失败时能否自行恢复。

这条路径结合了[双电脑交棒设计](../superpowers/specs/2026-12-19-dual-computer-handoff-design.md)和[剪贴板与文件规则](../superpowers/specs/2026-12-19-clipboard-file-interaction-design.md)。[硬件验收清单](../../TODO.md)中 H1、H3–H5、H7 仍有未确认项，不能据此声称已跨设备稳定实现。

## 需求信号及其局限

2026-12-27 读取 GitHub REST API 的仓库星标数和 Release 资产下载计数。链接指向会变化的页面。

- [display-switch](https://github.com/haimgel/display-switch) 3,517 星，[SimpleKVM](https://github.com/fiddyschmitt/SimpleKVM) 863 星。两者均在 2020 年创建，支持外置 USB 切换器触发切屏。可见这类桌面自动化有长期关注。
- [display-kvm](https://github.com/lovezongzi/display-kvm) 13 星，[Moniswitch](https://github.com/galactrex/Moniswitch) 4 星，[VKVM](https://github.com/aluo96078/vkvm) 和 [display-switch-control-diy](https://github.com/fanweng-code/display-switch-control-diy) 都是 0 星。这四个项目均在 2026 年创建，曝光时间与前两者不同。星标无法推算内置 KVM、双电脑和合盖唤醒需求的交集。
- [DeskBaton v0.1.4](https://github.com/Rossettaylm/deskbaton/releases/tag/v0.1.4) 的 DMG 和 EXE 分别记录 2 次和 1 次下载。无法排除自用或重复下载，也无法衡量留存。

## 游戏主机的两个独立问题

[本机实测](2026-12-27-p275mv-switch-return.md)中，Switch 已输出时能从电脑切入 HDMI 1。Switch 保持输出时，两台电脑分别尝试从非当前接口发命令，画面仍留在游戏。手柄让 Switch 休眠后，显示器曾自动回到 Windows。自动搜到哪台、是否保留自动模式和 USB 是否跟随仍需逐项确认。

[display-switch #38](https://github.com/haimgel/display-switch/issues/38) 的用户通过在 USB 断开时由原电脑切源解决单向问题。[ddcctl #78](https://github.com/kfix/ddcctl/issues/78) 记录了不同显示器的相反结果。电脑之间能让原电脑代发命令，Switch 占屏时没有这个执行端。

- 进入游戏要先有视频信号。[任天堂说明](https://www.nintendo.com/sg/support/qa/detail/34225)描述主机醒来带动兼容电视开启，不能推断选择 HDMI 会唤醒主机。[NS1-Wakeup-Demo](https://github.com/608/NS1-Wakeup-Demo/blob/main/README.en.md) 展示初代 Switch 的 ESP32 唤醒方案，依赖特定芯片修订版，无法解决回程。
- 返回电脑要区分是否允许游戏主机休眠。[PS5_PC_OneClick_Switch](https://github.com/lucasziiN/PS5_PC_OneClick_Switch) 能通过网络让 PS5 进入休眠再恢复电脑画面。这依赖 PS5 的控制能力，不能直接移植到 Switch，也没有证明保持游戏输出时能抢回画面。
- 若必须保持游戏运行，先验证独立于当前视频输入的选源方式，例如显示器专用控制接口或可控外置视频切换器。后者还需验证 USB 键鼠归属。当前接线只承诺辅助操作，保留显示器按键恢复。

## 建议的投入门槛

先找 5 位有内置 KVM 的双电脑用户，覆盖至少 3 款显示器。记录现有做法、无需作者介入的安装结果、在线双向切换、睡眠后恢复、首次粘贴和一周后实际使用。建议以至少 3 人持续使用、覆盖至少 2 款显示器，并能说清替代了什么操作作为继续投入的信号。该门槛用于决定下一轮工程投入，不代表市场规模。
