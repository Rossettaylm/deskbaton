# DeskBaton 显示器亮度与音量设计

日期：2026-10-27　状态：已实现，待硬件验收

调研依据：`docs/research/2026-10-27-brightness-volume-landscape.md`。本文扩展 `2026-10-16-display-panel-design.md`：在「显示器」分页的输入源卡片下方加「亮度与声音」卡片。两文冲突时，以本文为准。

## 1. 目标

画面在本机时，面板调节选中显示器的亮度，以及本机系统默认播放设备的主音量和静音。切换显示器不会改变音量的控制目标。

## 2. 范围

- macOS 与 Windows 共用面板。Mac 优先调系统提供的显示器亮度，系统没有提供时与 Windows 一样使用 DDC 0x10。仅 DDC 明确不支持且没有系统亮度控制时才使用软件调光。
- 音量与静音只走系统默认输出，不探测或写入显示器的 0x62 / 0x8D，不安装虚拟声卡。
- 不涉及媒体键、对比度、遮罩调光、组合亮度或网络远控。

## 3. 不变量

- **只在本机持有画面时调节**：`current_input` 为 `None`（本机读不到当前输入源）时，卡片整体置灰，提示「画面不在本机，无法调节」。这与「只有持棒方发 DDC」一致。
- **不走网络**：不涉及交棒流程，也不改线上格式，`PROTOCOL_VERSION` 不变。
- **软件调光不留残留**：
  - 不持久化调光值。
  - 亮度回到 100% 时立即复原 gamma，面板退出时也复原。
  - 上次异常退出没复原的，下次启动时复原（第 5.4 节）。
  - 本条同时写进 `AGENTS.md`「产品不变量」。
- **区分「不支持」和失败**：只有显示器明确回「不支持」，才改用兜底。I/O 失败、回空消息只报错，不切换路径，也不缓存结果。

## 4. 代码组织

```text
crates/
  baton-display/
    src/levels.rs       Levels 状态、路径选择、百分比换算（纯逻辑，用假后端单测）
    src/macos.rs        Get / Set VCP 通用化；gamma 经 baton-macos-sys
    src/windows.rs      Get / Set VCP 通用化；gamma（SetDeviceGammaRamp）；端点音量
    src/vcp.rs          输入源和亮度 VCP 常量
  baton-macos-sys/
    native/brightness.m 按显示器查询和设置系统亮度
    native/audio.m      默认输出主音量与静音
    native/gamma.m      CGGetDisplayTransferByTable / CGSetDisplayTransferByTable / CGDisplayRestoreColorSyncSettings
  baton-core/
    src/config.rs       display.audio_device
    src/state_file.rs   dimmed_displays
  baton-gui/
    src/commands.rs     read_levels / set_level
    ui/                 「亮度与声音」卡片
```

`ScreenMode` 只供面板使用，所以放在 `baton-display`、不进 `ports`；亮度、音量也一样，作为 `baton-display` 的公开 API 提供。

## 5. 后端

### 5.1 公开 API

`Levels::default()` 创建平台后端，`Levels::simulated()` 在联调模式下隔离真实设备。`read` 返回亮度、音量滑条和可选静音状态，各行独立报告错误。只有亮度按显示器缓存路径，`forget` 清空路径判定，保留 gamma 基准表。

`set` 接收亮度或音量百分比、静音 0 / 1。设置亮度只探测亮度路径，设置音量和静音不探测 DDC。

### 5.2 系统亮度和 DDC 亮度

- macOS 按选中的外接屏匹配 CoreGraphics ID，动态加载 DisplayServices 的能力查询、读取和设置接口。系统允许调节时使用其 0–1 亮度值，标为「系统亮度」，不写 DDC、不改 HDR 设置、不叠加 gamma。每次刷新重新探测，切换模式后能重新选路。
- 符号缺失、没有对应系统屏幕或系统未提供调节能力时继续走 DDC。系统已声明可调但读写出错时仅报错，不误写另一条路径。

- macOS 按回包结果码判断不支持，Windows 按 `ERROR_GRAPHICS_DDCCI_VCP_NOT_SUPPORTED` 判断。百分比换算四舍五入，最大值截到 100，报 0 时按 100 算。
- Mac 写入 DDC 亮度后留出显示器处理时间，再回读亮度。回读失败或数值不符时有限重试，仍不生效时向面板报错，不改用 gamma。输入源切换沿用原写入流程。
- 回读一致只能确认显示器报告的 VCP 值。P275MV 实测存在数值变化、画面亮度不变的情况。验收需同时核对屏幕实际明暗、显示器菜单和输入信号模式，不能据回读一致判定背光已改变。

### 5.3 软件调光（gamma）

只在 DDC 亮度明确不支持时使用。

**macOS**（照 MonitorControl）

- 第一次调暗时，用 `CGGetDisplayTransferByTable` 读 256 项表作为基准。
- 设为 `p%` 时，三个通道都乘 `0.15 + 0.85 × p / 100` 再写回，所以 0% 对应 15%。
- CoreGraphics 显示器沿用 `screen.m` 的配对方式（厂商号、型号、序列号）。

**Windows**（照 twinkle-tray）

- 第一次调暗时，用 `GetDeviceGammaRamp` 读 `\\.\DISPLAYn` 的表作为基准。同一个 `DISPLAYn` 下的多台物理显示器共用这张表。
- 有效亮度 `20% + 0.8 × p`，按 twinkle-tray 的曲线生成新表：低于 70% 时峰值固定在 70%，只压中间调，避开 GDI 的静默拒绝。
- 写入后回读，误差在 256 以内才算成功，最多 3 次。仍不成功时报错「软件调光没有生效（HDR 下不可用）」。

**两端共同**

- **当前值**：每次 `read` 回读当前表。如果它已经不是「基准表套上我们最后一次写的系数」，就认为被系统或其它应用重置了（显示器重配置、交棒切回、f.lux 等）：显示 100%，丢掉基准表，不自动重新应用。
- **复原**：设回 100% 时写回基准表，并丢掉它。

### 5.4 残留恢复

- `state.toml` 新增 ``dimmed_displays`: Vec<String>`（默认空），记录当前调暗中的 `DisplayId`。调到低于 100% 时加入，复原时移除。
- **正常退出**：`RunEvent::Exit` 时调 `restore_all`，然后清空 `dimmed_displays`。
- **启动**：`dimmed_displays` 非空时调 `restore_dimmed`，然后清空。
  - macOS 调一次 `CGDisplayRestoreColorSyncSettings`，复原所有显示器。只在有残留时才调，以免平时冲掉 f.lux 的设置。
  - Windows 对记录里的每个 `DISPLAYn` 写恒等表。之后系统的校准加载器可能会再改，不影响。

### 5.5 系统音量

- 每次操作重新获取本机默认输出。macOS 通过 Core Audio 的 `kAudioHardwarePropertyDefaultOutputDevice` 选择设备，读取可写的主音量或虚拟主音量和独立的静音属性。固定音量的 DP / HDMI 输出不提供滑条。
- Windows 使用 `GetDefaultAudioEndpoint(eRender, eConsole)` 和 `IAudioEndpointVolume` 读写主音量标量与静音。沿用阻塞线程的 COM 生命周期。
- 音量用 0–1 标量和 0–100 百分比换算。调音量不主动改变静音状态。

### 5.6 Tauri 命令与写入合并

- `read_levels` 和 `set_level` 在阻塞线程中串行访问后端。前端同一滑条只允许一次在途写入，期间只保留最新值，松手确保最终值送达。拖动开始前发起的读取不得覆盖新值。
- 调暗的显示器有变化时立即写回 `dimmed_displays`。`list_displays` 不读亮度和音量。

## 6. 界面

```text
├──────────────────────────────────┤
│ 亮度与声音              静音 [●  ] │
│ 系统亮度  [━━━━━━━━●──────]  62%  │
│ 系统音量  [━━━●───────────]  30%  │
├──────────────────────────────────┤
```

- **加载**：主视图渲染完成后，前端对当前选中的显示器调用 `read_levels`，读取期间卡片显示「正在读取…」。切换显示器、交棒状态落定刷新、「⋯ → 刷新」时重读；「⋯ → 刷新」还会先 `forget`。
- **行布局**：左侧用太阳、扬声器图标区分两行，显示「亮度」「音量」，悬停或通过辅助功能查看控制来源。使用软件调光时直接显示「软件调光」。中间两条滑杆等长，右侧用等宽数字右对齐百分比，数值变化不挤动滑杆。
- **不支持或读取失败**：只在对应行显示原因。系统输出不支持静音时隐藏静音开关。
- **画面不在本机**：卡片置灰，只显示一行「画面不在本机，无法调节」，不调 `read_levels`。
- **拖动**：滑条拖动期间最多每 100 ms 发一次 `set_level`，松手时确保最终值写入。失败时滑条退回上次成功的值，状态行显示原因。
- **样式**：未填充的轨道用 `--line-focus`，已填充部分和滑块用 `--ink`，`--signal` 用于当前信号和交棒按钮。标题右侧的「静音」沿用设置页开关，开启时扬声器图标加叉，音量百分比仍可读、可调。开关和滑杆都有键盘焦点提示。

## 7. 配置

保留解析旧配置 `display.audio_device`，不再按名称筛选设备。

## 8. 测试

单测覆盖亮度路径与换算、写入确认、gamma 恢复、默认音频输出变化、独立读写和失败隔离。保留旧配置解析与状态清理测试。

**硬件验收清单**（手动）

1. Mac + P275MV / HP D27k：在同一静态画面下分别验证 SDR 和 HDR，记录显示器菜单中亮度能否手调。连续拖动后屏幕亮度应实际跟随变化。重新打开面板时，「系统亮度」应与 macOS 滑条一致，「DDC」应与可调的 OSD 亮度一致。内置扬声器的音量和静音与控制中心一致。
2. 交棒到对端后，本机面板的卡片置灰、提示画面不在本机；切回后数值正确。
3. 找一台不支持 DDC 亮度的显示器（或在显示器 OSD 里关掉 DDC/CI）：亮度显示为 `软件调光`，0% 时屏幕明显变暗但仍可读；退出面板后亮度复原；强制结束进程后重新启动，亮度复原。
4. Windows：重复第 1–3 项；HDR 开着时软件调光报错，不卡死。
5. Windows：显示器即使支持 DDC 音量，面板仍调节系统托盘中的音量和静音，默认输出为耳机或扬声器时同样生效。
6. 两端切换默认输出后刷新面板，数值跟随新设备。Mac 固定音量输出提示不可调，亮度仍可用。

## 9. 风险

| 风险 | 应对 |
|---|---|
| gamma 与 f.lux、夜览、校准工具冲突 | 只在 DDC 不支持时用；发现被改就显示 100% 并放手，不和别人抢 |
| Windows 静默拒绝过暗的表 | 采用 twinkle-tray 的曲线和下限，写后回读校验 |
| 异常退出后屏幕一直偏暗 | 用 `dimmed_displays` 标记，下次启动复原 |
| 部分显示器把 VCP 不支持报成 I/O 失败 | 不会误切兜底，只显示错误；遇到实例时按型号另行处理 |
