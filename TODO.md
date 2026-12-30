# DeskBaton 工作清单

**当前目标**　按自用迭代。下一阶段有两项同级重点，扩展一加 15T 对漫步者 R1700BT+ 的控制，让手机与 Mac、Windows 之间的复制粘贴和文件互传更自然。尽量在原应用完成操作，沿用手里的选择，减少找设备、重复确认和切换应用。保留 Switch 的手柄唤醒和休眠回程。公开发版与其他显示器适配暂缓。

P0 的硬件验收随日常使用记录，未安排实测时先做 P1。影响画面、键鼠、睡眠恢复或数据的故障优先处理。

[产品与架构](docs/superpowers/specs/2026-10-16-deskbaton-design.md) · [交棒设计与 H1–H8 验收](docs/superpowers/specs/2026-12-19-dual-computer-handoff-design.md) · [联调流程](docs/superpowers/specs/2026-12-19-local-iteration-design.md)

按 [AGENTS.md](AGENTS.md) 从上往下每次做一项。标 🔧 的项等用户确认后勾选，缺环境时跳过。真实切屏需用户明确要求。已完成记录折叠在文末。

## P0 · 单屏双电脑交棒

- [x] [手机电源控制](docs/superpowers/specs/2026-12-27-phone-power-design.md) · 两台分别查看状态、请求睡眠和单独唤醒。关机只保留方案。
- [x] Android 分别显示电脑暂时不能睡眠的原因，适配小屏与大字号，统一[弹窗与设备菜单](docs/superpowers/specs/2026-12-26-android-desktop-scenes-design.md#手机弹窗与设备菜单)的深浅主题、地址输入和确认操作。
- [ ] 🔧 手机逐台验收 Mac、Windows 真睡与唤醒，含两台同时睡眠、断网、保护期、文件传输中拒绝和重连。不主动切屏或联动声音。

- [x] 手机直连唤醒目标电脑，不依赖另一台开机。单独授权网卡地址。等目标上线并点亮输出，确认接管后联动音箱。覆盖超时、退后台和重复点击。

### 1. 持棒判定与失败恢复

- [x] H6 · 在 `baton-core` 用假显示器复现手动切源后仍缓存 `Holding`、切源后丢失 `taken`、非活跃口拒绝 DDC。切源前复核持棒，超时先读回实际输入源，不从非活跃口强制切回。再次操作可重新判定。
- [x] H6 · 区分切换前失败、切换后未确认、已确认恢复和位置未知。面板给出下一步，不把「尝试切回」显示成「已恢复」。保留[离线 Windows 直切](docs/superpowers/specs/2026-10-18-offline-switch-design.md)例外。
- [x] H4 · 复核已有三轮 WoL、暗唤醒保护、旧连接断开后重连与[睡眠助手打包检查](scripts/check-sleep-helper.sh)。回归原 30 秒窗口、旧 ID、取消配对与准备超时，核实后收尾，避免重复实现。[已有修复与实测](docs/research/2026-12-18-sleep-wake.md)

### 2. 一次操作与等待反馈

- [x] H1、H2 · 协调器向本机 agent 和面板提供可查询的交棒进度及结束原因，覆盖唤醒、重连、准备、切源确认和离线直切。区分用户一次请求与内部重连，不改线上协议。
- [x] H2 · 移除 `main.js` 固定 3 秒解除等待。首页、热键和文件卡片「切过去」共享进度；重开可恢复，重复操作不排队，所有退出路径都解锁。用隔离面板验证。
- [x] H1、H7 · 面板分开显示当前电脑与在线状态，保留离线目标入口。传输或设置刷新不覆盖进度，正常完成不打断原应用。记录各阶段耗时，定位等待发生在哪一步。
- [x] H8 · 加固 Mac 睡眠助手 XPC，核对调用方，拒绝缺失或类型错误的 `disablesleep` 字段。用模拟调用回归恢复标记、释放和启动清理，检查安装包。系统授权和实际睡眠策略见下方 H8。
- [x] H3、H4 · 首次使用时检查 Mac 睡眠助手、`womp` 和 Wi-Fi 私有地址轮换风险。异常时给出处理方法，不能判断时提供核对指引，不自行改系统设置。

### 3. 双端回归与硬件验收

已确认合盖切走后 5 分钟内能切回，以及接电真睡 26 秒、62 秒后从 Windows 单击切回。以下验证新体验与未覆盖情形。免切屏结果和实际画面、鼠标、键盘分开记录。

- [x] H3 · 两端默认按需保活。回归在线空闲、接棒短时保护、网络唤醒重连、剪贴板和文件传输；日常版重连后确认空闲时无 DeskBaton 睡眠请求。
- [ ] 🔧 H1 · 日常版热键和面板分别双向往返，核对接口、高亮、原应用焦点和实际键鼠。Windows 在交互桌面核对 `deskbaton-cli displays / get-input / set-input`，记录独立切源结果。
- [ ] 🔧 H2 · 等待超过 3 秒，连点、按热键、收起再打开面板，不重复切换，完成后能再次操作。
- [ ] 🔧 H3 · 核对双端在线空闲、接棒 60 秒后和文件传输结束后的系统睡眠请求。两端分别自然睡眠后仍能一次切回，合盖 Mac 无需开盖。
- [ ] 🔧 H4、H5 · [免切屏双向唤醒记录](docs/research/2026-12-18-sleep-wake.md)待确认。分别核对 Windows S3、Mac 合盖接电的系统日志、配对重连与保持唤醒释放。
- [ ] 🔧 H4 · 接电合盖真睡超过 1 小时后，Windows 单击切回 Mac。核对唤醒来源、外屏画面、鼠标点击和键盘输入。
- [ ] 🔧 H5 · 从 Mac 切到 S3 睡眠的 Windows，核对 WoL、画面和键鼠。
- [ ] 🔧 H5 · Windows 按电源后尚未登录时从 Mac 直接切入，超时不反切。
- [ ] 🔧 H6 · 单独验收真实显示器的自动交棒往返、手动切源与故障恢复，恢复后无需重启或重新配对。
- [ ] 🔧 H7 · 双向首次粘贴文字和截图。Windows 用 Snow Shot Mini 截图后在 Mac 直接粘贴，确认未显示文件快传入口。大文件传输期间交棒不等待、不误发、不抢焦点。
- [ ] 🔧 H8 · 验证安装版睡眠助手首次授权、拒绝与重新允许，同一安装包的合法调用能生效。最后一个对端离线、正常退出、异常重启分别验证睡眠策略恢复，确认没有遗留标记或请求。

## P1 · 手机音箱控制与跨设备内容流转

### 1. 手机替代音箱遥控器

[RC12B 功能与候选码核对](docs/research/2026-12-26-edifier-rc12b.md) · 已验证的三路音源和音量键见 S0。手机保持独立红外，日常蓝牙留给 Mac。[独立版 0.3](scripts/probe/ir-remote/README.md)已通过波形、误触保护和模拟器共存验证，七个候选尚待试听。未确认的码不加入场景联动。

- [x] 扩展独立遥控测试版，加入三个蓝牙播放键、两个音效候选和两个待机 / 唤醒候选。只允许用户逐键点按，未确认映射不下放日常版。
- [ ] 🔧 用原遥控器对照试听，分别记录三个播放键、两种音效、待机和唤醒。核对已知六键仍可用。长按断开蓝牙另测，不影响日常回连。
- [x] 🔧 2026-12-27 用户用一加 15T 的[独立蓝牙检查版 0.1](scripts/probe/speaker-ble/README.md)确认 [R1700BT+ 的目标服务已匹配](docs/research/2026-12-26-edifier-rc12b.md#蓝牙控制与-mac-播放能否同时工作)，Mac 未断声。仅确认本次短连和服务发现。
- [ ] 🔧 分开记录 Edifier Connect 的预设、DIY 均衡器和独立高低音，断开后是否保留、两路 LINE 是否生效及 Mac 蓝牙回连，再决定是否接入。
- [ ] 将已验证按键收入手机端可展开的音箱遥控区。保留首页常用键、离线可用和锁屏不重放。待机与断开蓝牙防误触，不根据发射结果推断音箱实际状态。

### 2. 手机与桌面端的复制粘贴和文件互传（S2）

已选[方案 A](docs/superpowers/specs/2026-12-27-phone-desktop-flow-discussion.md)。三端共享是目标。先保留微信输入法与原双电脑同步，公司设备不装 DeskBaton。[离线试验](android/clipboard-probe/README.md)已构建，[一加普通权限](docs/research/2026-12-27-android-clipboard.md#离线实测)无法捕获其他应用的复制，Shizuku 服务能启动，授权受限。[桌面模拟回写](docs/research/2026-12-27-clipboard-coexistence.md)可能触发再次转发。手机端「同步空间」和自动同步暂缓。主动分享可以独立推进，文件默认选当前持棒电脑。现有 v11 手机控制权限不包含同步。

- [ ] 🔧 先用允许跨端的无敏感测试短句核对微信输入法与原有双电脑同步是否重复写入、回传或误把外来文本当作本机复制。公司设备不改配置。
- [x] 做离线纯文本验证版。在模拟器对照普通权限与可选的授权辅助读取，一加完成普通权限测试并核实授权受限。记录事件次数、延迟和结果，不记录正文。日常版不变。
- [ ] 🔧 一加 15T 在保留系统保护与原输入法的前提下，若能正常授权，再验证后台监听、来源识别、写入不抢焦点、系统提示、锁屏、重启回到受信任 Wi-Fi、撤权及本机新复制保护。记录恢复需要几次操作。
- [ ] 后台读取和来源识别验证通过后接入逐台授权的文本传输和[同步空间](docs/superpowers/specs/2026-12-27-phone-desktop-flow-discussion.md#同步空间怎样补救)。先只收最新一条，手动取用。复用双向 TLS，修改协议时升版并更新跨端测试。覆盖版本变化、过期、敏感过滤、撤权和不转发。
- [ ] 🔧 手机复制后不再操作手机，分别在两台电脑取回。测复制完立刻锁屏、手机离线、未送达与本机新复制。反向验证手机手动取用。
- [ ] 后续可选。确认能避免重复写入且不影响公司设备原有跨端粘贴后，再评估自用三端自动写入。保护本机新复制，冲突时可从同步空间手动取用。覆盖重复复制、并发、断线重连和防回传。
- [ ] 🔧 仅在隔离环境分别测试微信输入法与 DeskBaton 独立负责跨设备复制粘贴。对照三端六个方向的首次粘贴、耗时、过夜和重启后的恢复。交棒后无需重复制，手机退出后原双电脑正常同步。主动分享单独验收。
- [ ] 讨论照片、截图和文件的去向。区分要在原应用粘贴图片与要保留原文件，复用系统分享、访达和资源管理器已有选择。明确手机未打开时如何取件。
- [ ] 增加手机传输入口，按设备授权收发，绑定用户选择的目标。手机前台收件与系统分享独立于电脑自动剪贴板。
- [ ] 🔧 从系统分享入口发送照片、文件、文字和链接。显示「当前电脑」及名称，状态不明时手选，目标变化时防误投。
- [ ] 🔧 Mac / Windows 向前台手机回传文件，验证实际保存、拒绝、断线和重试。

## P2 · 日常体验与维护

### 桌面端

- [x] 桌面设置页统一滚动，移除设备列表内层滚动区，隐藏系统滚动条。

- [ ] 🔧 对端基础状态 · 两端实际锁屏与解锁、Mac 断电与重新接电后核对读数。

- [x] 运行中改绑热键。全局回调只响应当前注册，模拟事件和面板调用覆盖取消、保存、失败恢复及重载配置。实际按键随 H1 验收。

- [ ] 🔧 [配对](docs/superpowers/specs/2026-10-17-pairing-design.md)与[零配置](docs/superpowers/specs/2026-10-17-zero-config-design.md)合并验收。按现行双端同意流程验证防火墙开启时发现、拒绝与重试、重启重连、档案唤醒、重新识别和 P275MV 两端接口标识。
- [ ] 🔧 [剪贴板与单页面板](docs/superpowers/specs/2026-12-19-clipboard-file-interaction-design.md)日常验收。离线只补最新有效内容、本机新复制保护、冲突、开关、敏感过滤、真实剪切、系统右键、任务变化时防误触。旧交棒打包和分页验收以当前设计取代。
- [ ] 🔧 Windows 托盘浮层锚点正确，单页内容超出时可滚动。Mac 核对菜单栏定位。两端核对首次打开、从首页或设置页收起再打开时无闪动。
- [ ] 🔧 [亮度与声音](docs/superpowers/specs/2026-10-27-display-levels-design.md)第 1–6 项。
- [ ] 🔧 [文件快传](docs/superpowers/specs/2026-10-19-file-transfer-design.md)第 1–6 项中仍适用的场景，按当前单页面板验收。
- [ ] 🔧 在已配对的 Windows 真机上验收[隔离实例](docs/superpowers/specs/2026-12-18-windows-debug-design.md)，确认不影响日常面板。
- [ ] Mac 命令行 agent 在 `--debug-control` 下收到 SIGTERM 后清理本次会话目录与 active 标记。
- [ ] 改进 macOS `reports_idle_time` 测试。两次采样之间发生真实输入会重置空闲计时，需区分该情况与读取异常。
- [ ] 🔧 原 Linux 环境复核 `sends_a_folder_and_files_with_rename_on_conflict` 偶发 `Connection reset by peer` 导致结果为 `Canceled`。已改为双向等待 TLS 关闭，Mac / Windows 回归通过。
- [ ] 核对面板直接选源和亮度写入时的持棒判定。直接选源后回读失败或仍为原接口时，不应提示「已切到」。与双电脑交棒分开回归。

### Android 主动分享与桌面控制

依据[电脑端与手机端桌面场景方案](docs/superpowers/specs/2026-12-26-android-desktop-scenes-design.md)。手机红外三路直选、音箱音量和 Mac 有条件回连已验证。[Android 联动版](android/README.md)采用局域网直连，手机仅在前台跟随。真实切屏另需用户明确要求。

- [x] 三端统一使用橙底白屏右箭头图标，精简手机首页，设备菜单分组显示，红外发出后播放短声纹并显示回执。

### S0 · 接线与独立硬件验证

- [x] 🔧 用户确认一加 15T 可添加「漫步者功放」遥控器，LINE 与蓝牙可互切。Switch 接 LINE 2 已确认出声。
- [x] 🔧 [手机红外换源验收](docs/superpowers/specs/2026-12-26-android-desktop-scenes-design.md) · 用户确认从两路 LINE 分别切到蓝牙，再按两次 LINE 均选中 LINE 2，无法轮换到 LINE 1。
- [x] 🔧 [R1700BT+ 红外直选](docs/research/2026-12-26-edifier-rc12b.md) · 一加 15T 独立测试 APK 可直接发送三路选源指令。用户确认从 LINE 2 和蓝牙均能切回 Windows，LINE 2 听到 Switch，蓝牙亮蓝灯。
- [x] 🔧 三轮稳定性验收 · 用户确认 LINE 2 → 蓝牙 → LINE 1 首轮及追加两轮均正常，最后回到 Windows。
- [x] 🔧 用户确认 Mac 蓝牙已开且手机未抢占音箱时，音箱进入蓝牙档后 Mac 能自动回连。日常手机只发红外。
- [x] 🔧 [手机遥控音箱音量](docs/research/2026-12-26-edifier-rc12b.md) · 用户确认一加 15T 的[独立遥控版](scripts/probe/ir-remote/README.md)能减小、增大音量，静音和恢复均正常。

### S1 · Android 安全接入与独立遥控

现有手机授权只覆盖查看与控制。S2 交互讨论和验收已列入 P1。

- [x] 电脑端区分角色和逐项授权，隔离手机与电脑配对档案、热键目标、剪贴板、持棒和保活。变更线上格式时升版并更新稳定性测试，验证跨语言样本和版本不匹配。
- [x] Android 前台连接、场景和设备入口与本地红外配置。离线遥控、按键试听、无红外回退和单键重发独立可用。
- [ ] 🔧 Android 前台发现、配对和状态查询。覆盖局域网权限被拒、断网重连、解除配对。
- [ ] 🔧 正式版复测音箱按键长按、遮挡和锁屏不连发，核对不同输入下的音源及系统音量，检查前台跟随不重放音量操作。

### S3 · 手机一键切换电脑与音箱

- [x] 电脑端复用交棒请求和进度，区分新受理、繁忙、离线直切和结果未知。按授权报告系统默认输出，不自动改耳机、音量或通信设备。
- [x] 手机端组合 Mac 工作和 Windows 场景。切源写入成功后按本轮前台请求发一次红外，过期不补发。覆盖重复点击、热键竞争和断线。
- [x] 前台首次连接立即点按场景时，延后到达的跟随订阅不吞掉本次手机请求的选源机会。
- [x] 手机展示本桌接线，在独立控制中可只唤醒选中的电脑，不发交棒、不发红外。
- [ ] 🔧 手机独立唤醒电脑或请求交棒。先确认两台唤醒地址已保存，再分别验证只有一台可用、两台睡眠、合盖 Mac 和 Windows 真睡。只唤醒不发切屏或音源。仅持棒电脑可执行切源，目标不可达时提示限制。
- [ ] 🔧 在线及真睡后双向联调。分别核对画面、键鼠、蓝牙回连、系统默认输出和实际出声。覆盖合盖唤醒、Mac 蓝牙关闭、其他设备占用和耳机仍是默认输出。

### S4–S5 · 前台跟随与 Switch

- [x] 电脑面板、热键交棒在授权和配置后由指定的前台手机默认跟随。锁屏、退后台、断线或撤权即停，重新订阅不回放，不因手机不可用阻塞交棒。
- [x] 手机首页用「联动就绪 / 音箱待同步 / 独立控制」代替开关。「同步音箱」只重发当前可信电脑的音源。无目标时禁用，保留独立遥控。
- [x] 统一 [Android 操作提示](docs/superpowers/specs/2026-12-26-android-desktop-scenes-design.md#手机操作提示)，复核当前画面时保持场景卡和音箱卡位置稳定。
- [x] [Android 液态玻璃](docs/superpowers/specs/2026-12-26-android-desktop-scenes-design.md#手机液态玻璃) 迁移到 Kotlin、Compose 和 Kyant0 原版 Backdrop，保留配对与试验工具隔离。
- [x] 加强雾白主题的玻璃层次，设备菜单、所有二级弹窗和内部控件使用同一套液态玻璃材质。
- [x] 音源键的 Windows、Switch、Mac 平台名与每键上排图标和音源名居中对齐。
- [ ] 🔧 验证跟随只响应本次会话的新操作。覆盖双端发起不重复、漏发后单次同步、离线手动选源、重连不回放和撤权后电脑照常交棒。
- [x] 🔧 用户确认联动版的 Windows 和 Mac 场景正常。睡眠、遮挡以及多轮条件测试仍单独记录。
- [x] 「玩 Switch」由当前电脑经独立授权选择固定 HDMI 1，成功写入后手机发 LINE 2。保留单独选源和底部按键返回指引，不让 Switch 加入热键轮换。
- [x] 🔧 用户实测「玩 Switch」切入 P275MV 的 HDMI 1（本机预设 `0x11`），Switch 画面和 LINE 2 声音均正常。
- [x] 🔧 [P275MV 回程实测](docs/research/2026-12-27-p275mv-switch-return.md) · 用户确认 Switch 亮屏时两台电脑未能直接切回。自动模式下 Windows 未抢占，手柄让 Switch 休眠后能回到 Windows。已休眠的 Switch 未能留在 HDMI 1。
- [x] 手机点 Mac 或 Windows 返回，等待目标或另一台电脑接管。若先到另一台，只发起一次正常交棒。区分无持棒和离线。
- [ ] 评估「玩 Switch」先点手机再按手柄 HOME 的可取消短倒计时。保留已唤醒时立即切入的方式，明确提示倒计时无法判断 HDMI 是否有信号。统一电脑和手机的回程提示，区分自动搜源和底部按键手动选源。见[进出游戏的实测与限制](docs/research/2026-12-27-p275mv-switch-return.md)。
- [ ] 🔧 自动模式下先唤醒 Switch，再用手机切入游戏。回程验证手柄休眠后能否搜到电脑，分别记录直达目标、先落到另一台再交棒、音源与键鼠。
- [ ] 🔧 分别验收 P275MV 从 USB-C、DP 切入和返回、Switch 休眠后自动搜源与键鼠归属。覆盖单台、双台和无电脑信号，保留底部按键恢复。按实测决定可开放的操作。

## P3 · 需求或环境具备后评估

- [ ] 后台任务完成和待确认提醒，先验证 CLI 事件在当前电脑送达，再评估手机通知、锁屏、休眠和预定义任务回传。
- [ ] 🔧 合盖 Mac 切走后能否捕获有效画面，先验证再决定是否做按需预览。
- [ ] 🔧 电池供电下的 Mac Wi-Fi 唤醒。与接电长睡分开记录。
- [ ] 🔧 HP D27k 复测 DDC 读写；Windows 多屏按[显示器面板](docs/superpowers/specs/2026-10-16-display-panel-design.md)第 4 项验收。
- [ ] 读取 capabilities 识别输入口。
- [ ] 评估 `DisplayInfo::select` 按完整 ID 或序列号区分同型号显示器，改核心匹配逻辑前确认。
- [ ] 多台显示器按整机交棒（沿用 2026-10-19 决定）。具备环境后先设计各屏编码学习、持棒判定、部分失败恢复与面板展示。
- [ ] 按需评估 HID 唤醒配件、软件键鼠、不切屏模式及三台以上电脑轮换。
- [ ] 评估单屏首次接线检查与换屏、换线后的接口校准。区分面板当前查看的显示器与实际交棒目标，分别确认画面、鼠标和键盘。
- [ ] 评估桌面端自助排障，覆盖发现不到电脑、DDC 读写失败、Windows 网络唤醒检查、只唤醒测试与脱敏报告。

### 暂缓 · 公开发版与安装包

- [ ] 验证新版 macOS 和 Windows 安装包内的 CLI 与系统菜单入口，检查安装、升级和卸载。
- [ ] 🔧 [安装器](docs/superpowers/specs/2026-10-18-installer-design.md)第 1–5 项。
- [ ] 🔧 [应用更新](docs/superpowers/specs/2026-10-18-in-app-update-design.md)第 1–6 项。
- [ ] 核对首次配对引导。修正 `config.example.toml` 中与桌面双端同意流程不符的配对码说明，评估在同意前说明剪贴板同步与文件自动接收的默认行为。
- [ ] 验证旧安装包与新协议混用时的提示。两端分别升级后核对保留原配对、自动重连和文件连接。

## 已完成记录

<details>
<summary>展开历史实现与已确认的硬件结果</summary>

以下保留当时的实现记录。现行行为以主设计及专项设计为准。

### 对端基础状态

- [x] [对端基础状态](docs/superpowers/specs/2026-12-19-peer-status-design.md) · 按配对授权共享供电、电量、锁屏，离线显示最近在线。双端隔离验证摘要展开、授权开关与过期。日常版双向读数、撤销和重连通过。
- [x] [双电脑首页](docs/superpowers/specs/2026-12-19-peer-status-design.md) · 本机收成一行，对端状态和切换按钮放在同一卡片。双端隔离验证详情、单次交棒和异常状态，日常版更新后原配对重连、双向状态读取通过。
- [x] 对端详情在亮度与声音卡片内原位切换。双端隔离逐帧验证窗口、显示器图标和交棒按钮不动，展开与收起不调用 `fit_panel`。

### 硬件原型

- [x] Mac 端 DDC 读写
- [x] 🔧 实测 P275MV：USB-C / DP 的输入源编码，KVM 是否跟随输入源（[记录](docs/research/2026-10-16-p275mv-ddc-probe.md)：KVM 跟随已证实；USB-C `0x0F`、DP `0x10`，不撞码，2026-10-17 用户在 Windows 上实测）
- [x] Mac DDC 请求连发两次：P275MV 只收到一次请求时回 Null Message
- [x] 合盖 Mac 切回时外接屏短暂消失触发合盖睡眠，IOKit `kPMSetClamshellSleepState` 会被 powerd 覆盖而失效：设计文档改为以 `pmset -a disablesleep 1` 为 `stay_awake` 主路径
- [x] 🔧 手动 `sudo pmset -a disablesleep 1` 后合盖切走再切回，Mac 不睡、切回后不开盖画面恢复（2026-10-16 用户确认）
- [x] Mac `stay_awake` 主路径：经 sudoers 规则执行 `sudo -n pmset -a disablesleep 1/0`，去掉 IOKit 合盖控制；规则缺失时只记警告；标记文件挪到 `~/Library/Application Support/DeskBaton/`；`deskbaton-cli sleep-helper install / uninstall / status`
- [x] 🔧 装好 sudoers 规则后用 `deskbaton-cli stay-awake` 复测合盖切走再切回：Mac 不睡，不开盖画面恢复（2026-10-16 用户确认）
- [x] 收到 SIGTERM / SIGHUP / Ctrl+C 时释放 `AwakeGuard`：agent 的 `ctrlc` 开 `termination` 特性；CLI `stay-awake` 等待信号或到期后再释放。否则 `SleepDisabled` 残留到下次启动
- [x] Mac `stay_awake`：IOKit 合盖睡眠控制 + 防空闲睡眠断言
- [x] Mac 启动时检查并清理残留的睡眠设置
- [x] 🔧 验收清单第 1 项：合盖 Mac 切到 Windows，5 分钟内切回不用开盖（2026-12-19 用户确认）
- [x] Windows 端 DDC 读写（Dxva2，型号和序列号取自注册表 EDID）+ `wake_display`
- [x] CI 手动触发的 Windows 构建（`windows-build.yml`），产出 `deskbaton-cli.exe`、`deskbaton.exe`、`deskbaton-gui.exe` 供实测
- [x] 🔧 实测免配件唤醒：Windows 发 Wi-Fi 魔术包可唤醒合盖睡眠的 Mac，睡 45 秒、约 30 分钟均通过，不需要睡眠代理和 Bonjour 服务（2026-10-17 用户实测，[记录](docs/research/2026-10-17-mac-wifi-wol-probe.md)）；KVM 键盘、蓝牙路径不再必测
- [x] 把 HP D27k 实测记录到 `docs/research/2026-10-16-hp-d27k-ddc-probe.md`（切走后是否自动切回待用户确认）

### 命令行交棒

- [x] `baton-core`：补 `channel.rs`（`ChannelId`）、`participant.rs`（`HandoffParticipant`）、`event.rs`（`Event`），`PeerLink` 改为事件驱动
- [x] `Coordinator` 交棒流程（设计 6.2 第 1–10 步），用假实现单测正常交棒、各类超时、掉线、唤醒失败、并发热键
- [x] `baton-net`：帧格式 v2、`mux` 控制帧优先的发送调度、transfer 分块与重组（sha256 校验）
- [x] `baton-net`：TCP + TLS 连接、预共享令牌、2 秒心跳与离线判定
- [x] `peer_offline` 保持唤醒策略：对端离线时释放 `AwakeGuard`
- [x] `baton-agent`：组装各平台实现、全局热键、写死对端地址（`config.example.toml`）
- [x] 本机回环地址上两个 agent 跑通握手、心跳、双向交棒与随身数据（`crates/baton-agent/tests/loopback.rs`）

### 桌面应用与双端联调

- [x] `baton-clipboard`：`ClipboardAccess`（clipboard-rs）+ `ClipboardSync`，防回传、超限跳过、敏感标记跳过；本机开关写入 `state.toml`（[设计](docs/superpowers/specs/2026-10-17-clipboard-design.md)）
- [x] 剪贴板实时同步（[设计](docs/superpowers/specs/2026-10-18-clipboard-realtime-design.md)）：按对端发件箱、上线冲刷；面板只在设备行显示待发条数，不展示内容
- [x] 修复防回传误过滤，依次复制 A、B、A 时对端收到最后一次 A。区分主动重复制与程序回写并补回归测试（[复现记录](docs/research/2026-12-19-clipboard-file-interaction.md)）。
- [x] 剪贴板每个对端只保留最新有效内容，离线待发固定 10 分钟自动丢弃，无配置项。重连不覆盖本机新复制。覆盖过期边界、睡眠、首次重连读到新值、双方离线复制和慢图晚到的回归测试（[同步策略](docs/superpowers/specs/2026-12-19-clipboard-file-interaction-design.md) · [复现记录](docs/research/2026-12-19-clipboard-file-interaction.md)）。
- 配对与设备档案（[设计](docs/superpowers/specs/2026-10-17-pairing-design.md)）：
  - [x] 持久化 TLS 身份、`peers.toml` 设备档案、握手 v3（承诺式配对码、信任判定、令牌自动配对），`PROTOCOL_VERSION` 升到 3
  - [x] 档案驱动唤醒：启动时把档案设备交给协调器，`wol_mac` 档案优先，`WakeTarget.last_ip`；`hello.wol_mac` 上报承载连接的网卡当前 MAC；`WolWaker` 同时发往 `255.255.255.255`、子网广播和最后已知 IP
  - [x] mDNS 广播与浏览，拨号地址依次取 mDNS、档案、配置
  - [x] `baton-agent` 抽成库 `Agent::start`，面板进程内运行 agent 与热键，保留无界面 `deskbaton`
  - [x] 面板「设备」卡片：配对请求（6 位码、同意 / 拒绝）、已配对设备、可配对设备与发起配对、取消配对
- 零配置（[设计](docs/superpowers/specs/2026-10-17-zero-config-design.md)）：
  - [x] 本机输入源编码自动学习：`InputActivity` 端口与 macOS / Windows 实现、`InputCodeLearner`、`state.toml`、协议 v5 `input_code` 消息、协调器本机编码可变
  - [x] 自动拨号未配对设备，配对请求去掉配对码，「可配对」按钮改为「连接」
  - [x] 面板「电脑」卡片：按电脑列出、点对端交棒（`Event::HandoffTo`）、「重新识别本机接口」
  - [x] 面板随交棒刷新：本机或对端持棒状态落定时通知面板重读显示器，状态变化立即补发心跳；本机不持棒时按对端心跳高亮持棒的电脑（零配置设计 5.4）
- [x] 离线 Windows 直接切输入源、超时不切回；Windows `stay_awake` 用 PowerRequest 拦住系统睡眠（[设计](docs/superpowers/specs/2026-10-18-offline-switch-design.md)）
- [x] Windows 自验第 1 层：`scripts/check-windows.sh` 在 Mac 上用 cargo-xwin 跑 Windows 目标 clippy，`ship.sh` 在 Mac 上接入
- [x] 按需 CI：`scripts/verify-ci.sh` 默认只跑 Windows，`--full` 检查 Windows 和 macOS，`--pack [windows|macos|all]` 单独打包。复用可用的同范围验证，Windows 验证包执行安装冒烟
- [x] 最小 CI：本地 `scripts/windows-dev.sh verify` 一键回归，普通 main 推送只检查 Windows，文档跳过，PR 和正式发布检查 Windows 和 macOS，取消普通提交的重复打包
- [x] [日常版双端更新与回滚](docs/superpowers/specs/2026-12-19-local-iteration-design.md)：本地并行构建、原位更新、失败恢复和在线校验
- [x] 前端热更新：显式开发会话内自动刷新面板，发布版继续内嵌资源
- [x] Windows 远程调试脚本（[设计](docs/superpowers/specs/2026-12-18-windows-debug-design.md)）：经 SSH 构建部署独立开发版、在登录会话里启动面板、取日志和截图、回归与回退
  - [x] 运行中的 agent 提供本地控制入口（查询持棒 / 对端状态、触发交棒），供远程脚本断言
- [x] 托盘通知、开机自启（面板「本机」卡片，见 `docs/superpowers/specs/2026-10-17-panel-settings-design.md`）
- 安装器（[设计](docs/superpowers/specs/2026-10-18-installer-design.md)）：
  - [x] `tauri.conf.json` 打开 bundle：`productName` 改为 DeskBaton，`targets` 为 dmg + nsis，Windows `currentUser`
  - [x] NSIS 钩子写入 / 删除 HKCU Run 键
  - [x] macOS 安装版首次启动用 `SMAppService` 登记登录项；开发版维持 LaunchAgent
  - [x] `baton-sleep-helper` + 安装版经助手执行 pmset；开发版维持 sudoers
  - [x] `pack.yml` 在 main / 手动触发时打 `.dmg` 与 NSIS，上传后改名为设计第 3 节文件名；删除 `windows-build.yml`
  - [x] CI：非 macOS clippy 不再因 `SleepPrivileges` 死代码失败；`beforeBundleCommand` 按仓库根找脚本，Windows 打包装时去掉该钩子
  - [x] CI：Linux 链路测试不再抢已释放端口；Pack 在 workspace `target/` 下找安装包
  - [x] Windows 安装目录实为 `%LOCALAPPDATA%\DeskBaton\`、主程序 `deskbaton-gui.exe`（冒烟测试实测）：Run 键与安装版判定改按实际路径，原先自启指向不存在的文件、安装版被判为非安装版而跳过更新
- 程序内自动更新（[设计](docs/superpowers/specs/2026-10-18-in-app-update-design.md)）：
  - [x] 安装版判定、UpdateSlot、面板检查/升级命令
  - [x] `tauri-plugin-updater` + `latest.json` endpoint + minisign 公钥
  - [x] `pack.yml`：tag `vX.Y.Z` 发 GitHub Release，安装包文件名随 workspace 版本
  - [x] 把 `TAURI_SIGNING_PRIVATE_KEY` 写入仓库 Secrets 后，打 tag 发可升级版本
  - [x] Mac tag 打 `dmg,app`：产出 `.app.tar.gz.sig`，`latest.json` 含 `darwin-aarch64`；缺签名则失败
  - [x] 统一动作按钮 `.btn`：版本行不再套热键凹槽；设备页同意 / 连接 / 移除共用
  - [x] 检查更新 15s 超时、「正在检查」提示、刷新不清更新底栏、日志写入 `logs/deskbaton.log`
  - [x] 清单拉取失败重试一次，底栏「检查失败，请稍后再试。」
  - [x] 「已是最新版本」等结果底栏约 3 秒后消失
  - [x] Windows 检查请求避开 `Accept: application/json` 并给清单 URL 加时间戳；旧 tag 的 `latest.json` 与 latest 对齐
  - [x] Windows 安装版路径忽略大小写 / `\\?\`；`.pref[hidden]` 真正隐藏；未安装版不得宣称已是最新
  - [x] 检查更新不区分安装版：本机卡片始终显示，任意路径都查
  - [x] tag 构建两个 job 同时创建 Release 会撞 `already_exists`（v0.0.9 Mac job 因此失败，重跑后通过）：先由单独 job 建好 Release，打包 job 只上传
- [x] 🔧 从 Windows 单击切回合盖睡眠的 Mac，不必开盖，外屏及键鼠恢复（2026-12-19 用户确认，[26 秒和 62 秒真睡记录](docs/research/2026-12-18-sleep-wake.md)）

### 显示器面板

- [x] `display.inputs` 配置项 + `baton-display` 屏幕模式（macOS CoreGraphics、Windows EnumDisplaySettings）
- [x] `baton-gui`：Tauri 托盘面板，显示器信息 + 输入源切换
- [x] 🔧 面板硬件验收清单第 1–3 项（Mac mini + 两台 HP D27k，2026-10-16 用户确认）
- [x] Windows 面板与 `deskbaton-cli displays` 显示物理分辨率与系统缩放比例（原先按 DPI 换算成逻辑分辨率，且 CLI 读不到真实 DPI）
- [x] 输入源按钮标出占用的设备（本机 / 已配对设备的名称与系统）；`hello` 增 `platform`，`PROTOCOL_VERSION` 升到 4
- [x] 设备上线、下线或档案变化时刷新输入源按钮上的设备（随零配置「电脑」卡片一起完成：`devices-changed` 后合并刷新）
- 亮度与声音（[设计](docs/superpowers/specs/2026-10-27-display-levels-design.md)，[调研](docs/research/2026-10-27-brightness-volume-landscape.md)）：
  - [x] `baton-display`：通用 Get / Set VCP 与「不支持」判定；`levels.rs` 路径选择、换算、假后端单测
  - [x] 软件调光：macOS `native/gamma.m`、Windows `SetDeviceGammaRamp`；`state.toml` 的 `dimmed_displays`，退出与启动时复原
  - [x] macOS / Windows 跟随系统默认输出调音量和静音，Mac 写亮度后回读确认，亮度和音量独立报错
  - [x] 🔧 Mac + P275MV：显示器菜单亮度置灰时，日常版面板使用「系统亮度」。独立读到 100% → 55% → 100%，用户确认画面明显变暗并恢复。
  - [x] 面板：`read_levels` / `set_level` 与写入合并；「显示器」分页「亮度与声音」卡片
- [x] Windows 任务栏浮层 + 共享主题 token（[设计](docs/superpowers/specs/2026-10-18-panel-platform-chrome-design.md)）

### 文件快传

- [x] 设计文档与 LocalSend 协议调研（[记录](docs/research/2026-10-19-localsend-protocol.md)）
- [x] 核心：`files` 会话状态机、请求摘要、路径清洗（全角替换、保留名、结尾空格和点）、顶层同名改名、空间判定；`file_*` 消息、协议 v6；`Event::WakeFor`；`state.toml` 的 `file_auto_accept` / `file_receive_dir`
- [x] 链路：文件连接（`file_hello`、一次性令牌、已配对校验、不登记为对端连接）、通道 2 帧、流式收发与逐文件 SHA-256；`file_*` 消息分流到文件会话
- [x] `baton-files` + agent 组装：`.part` 与改名、系统「下载」文件夹、剩余空间、传输期 `AwakeGuard`、离线先唤醒等 30 秒、长连接断开即结束；回环测试
- [x] 面板：两处右键菜单与选择框（暂停失焦收起）、发送 / 接收卡片与进度、按本机是否可见弹出、接棒时提示刚收到、设置项、多设备选择器；收完的系统通知点击后定位文件
- [x] Windows「发送到」快捷方式（NSIS 装卸，冒烟测试检查装卸）+ `tauri-plugin-single-instance` 转发 `--send`
- [x] macOS 服务菜单：`Info.plist` 的 `NSServices` + `baton-macos-sys/native/send_service.m` 提供者 + FFI 回调
- [x] 传输状态：失败留到收起，原路径都在可重试；部分送达不自动收起；剪贴板待发条数写在设备行
- [x] [单页面板](docs/superpowers/specs/2026-12-19-clipboard-file-interaction-design.md#35-单页面板)移除分页，设置收进齿轮，保留首次连接和配对请求，兼容无共享显示器和调试入口。隔离面板覆盖首页、设置、设备管理和快捷发送连点。
- [x] [复制文件后打开面板一键发送](docs/superpowers/specs/2026-12-19-clipboard-file-interaction-design.md)：复用现有传输区，核对当前文件选择和目标，点击才发，保留交棒操作与普通剪贴板行为。
- [x] 修复快捷发送卡片被长文件名撑宽的问题。360 px 面板下摘要单行省略，展开后完整换行，发送和关闭按钮无需横滑即可操作。
- [x] 系统右键和终端沿用已选文件，单目标后台发送不抢焦点，多目标只选一次。移除面板内先选设备再挑文件的入口。
- [x] [正式发送命令与 Yazi 接入](docs/superpowers/specs/2026-12-19-clipboard-file-interaction-design.md#33-终端与-yazi直接传入本地路径)：在双平台打包流程中加入 CLI 和安装冒烟检查，支持指定已配对目标、列出设备与等待送达，区分请求受理与传输完成。
- [x] 将会话日志初始化移入主实例，重复转发 `--send` 不截断日志。Mac 回归见 `scripts/check-macos-send.py`。
- [x] 文件连接沿用控制连接的拨号方向，覆盖只有一端可入站时的双向传输、令牌校验和落盘。
- [x] [Mac / Windows 隔离联调](docs/superpowers/specs/2026-12-19-clipboard-file-interaction-design.md#7-实现与联调记录)通过，跨机 TLS 双向文本和分块图片通道、目录落盘与内容一致、两端面板快捷发送、CLI 和 Yazi。Windows 另测非交互会话系统剪贴板。

</details>
