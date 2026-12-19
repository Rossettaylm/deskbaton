# TODO

按优先级从上到下推进，规则见 `AGENTS.md`「推进」。标 🔧 的需要特定硬件或环境，由用户实测确认后才打勾。

## P0 · M0 原型：验证设计前提

- [x] Mac 端 DDC 读写
- [x] 🔧 实测 P275MV：USB-C / DP 的输入源编码，KVM 是否跟随输入源（[记录](docs/research/2026-10-16-p275mv-ddc-probe.md)：KVM 跟随已证实；USB-C `0x0F`、DP `0x10`，不撞码，2026-10-17 用户在 Windows 上实测）
- [x] Mac DDC 请求连发两次：P275MV 只收到一次请求时回 Null Message
- [ ] 🔧 用新 DDC 实现在 HP D27k 上复测 `get-input` / `set-input`
- [x] 合盖 Mac 切回时外接屏短暂消失触发合盖睡眠，IOKit `kPMSetClamshellSleepState` 会被 powerd 覆盖而失效：设计文档改为以 `pmset -a disablesleep 1` 为 `stay_awake` 主路径
- [x] 🔧 手动 `sudo pmset -a disablesleep 1` 后合盖切走再切回，Mac 不睡、切回后不开盖画面恢复（2026-10-16 用户确认）
- [x] Mac `stay_awake` 主路径：经 sudoers 规则执行 `sudo -n pmset -a disablesleep 1/0`，去掉 IOKit 合盖控制；规则缺失时只记警告；标记文件挪到 `~/Library/Application Support/DeskBaton/`；`deskbaton-cli sleep-helper install / uninstall / status`
- [x] 🔧 装好 sudoers 规则后用 `deskbaton-cli stay-awake` 复测合盖切走再切回：Mac 不睡，不开盖画面恢复（2026-10-16 用户确认）
- [x] 收到 SIGTERM / SIGHUP / Ctrl+C 时释放 `AwakeGuard`：agent 的 `ctrlc` 开 `termination` 特性；CLI `stay-awake` 等待信号或到期后再释放。否则 `SleepDisabled` 残留到下次启动
- [ ] 🔧 在 Windows 上停留超过 Mac 的 `displaysleep` 后切回：`stay_awake` 已在对端在线期间持 `PreventUserIdleDisplaySleep`，待合盖实测 USB-C 仍有视频、KVM 交键鼠
- [x] Mac `stay_awake`：IOKit 合盖睡眠控制 + 防空闲睡眠断言
- [x] Mac 启动时检查并清理残留的睡眠设置
- [x] 🔧 验收清单第 1 项：合盖 Mac 切到 Windows，5 分钟内切回不用开盖（2026-12-19 用户确认）
- [x] Windows 端 DDC 读写（Dxva2，型号和序列号取自注册表 EDID）+ `wake_display`
- [x] CI 手动触发的 Windows 构建（`windows-build.yml`），产出 `deskbaton-cli.exe`、`deskbaton.exe`、`deskbaton-gui.exe` 供实测
- [ ] 🔧 到 Windows 机器上跑 `deskbaton-cli displays / get-input / set-input` 验证
- [x] 🔧 实测免配件唤醒：Windows 发 Wi-Fi 魔术包可唤醒合盖睡眠的 Mac，睡 45 秒、约 30 分钟均通过，不需要睡眠代理和 Bonjour 服务（2026-10-17 用户实测，[记录](docs/research/2026-10-17-mac-wifi-wol-probe.md)）；KVM 键盘、蓝牙路径不再必测
- [x] 把 HP D27k 实测记录到 `docs/research/2026-10-16-hp-d27k-ddc-probe.md`（切走后是否自动切回待用户确认）

## P1 · M1 命令行交棒

- [x] `baton-core`：补 `channel.rs`（`ChannelId`）、`participant.rs`（`HandoffParticipant`）、`event.rs`（`Event`），`PeerLink` 改为事件驱动
- [x] `Coordinator` 交棒流程（设计 6.2 第 1–10 步），用假实现单测正常交棒、各类超时、掉线、唤醒失败、并发热键
- [x] `baton-net`：帧格式 v2、`mux` 控制帧优先的发送调度、transfer 分块与重组（sha256 校验）
- [x] `baton-net`：TCP + TLS 连接、预共享令牌、2 秒心跳与离线判定
- [x] `peer_offline` 保持唤醒策略：对端离线时释放 `AwakeGuard`
- [x] `baton-agent`：组装各平台实现、全局热键、写死对端地址（`config.example.toml`）
- [x] 本机回环地址上两个 agent 跑通握手、心跳、双向交棒与随身数据（`crates/baton-agent/tests/loopback.rs`）
- [ ] 🔧 验收清单第 1、3、4 项

## P2 · M2 可用版本

- [x] `baton-clipboard`：`ClipboardAccess`（clipboard-rs）+ `ClipboardSync`，防回传、超限跳过、敏感标记跳过；本机开关写入 `state.toml`（[设计](docs/superpowers/specs/2026-10-17-clipboard-design.md)）
- [ ] 🔧 剪贴板设计验收清单第 1–5 项（交棒时同步；已被实时设计取代，该项随实时验收一起勾）
- [x] 剪贴板实时同步（[设计](docs/superpowers/specs/2026-10-18-clipboard-realtime-design.md)）：按对端发件箱、上线冲刷；面板只在设备行显示待发条数，不展示内容
- [ ] 🔧 剪贴板实时同步真机验收（[新版设计第 2 节](docs/superpowers/specs/2026-12-19-clipboard-file-interaction-design.md)）：首次粘贴、离线仅补最新一项、本机新复制保护、冲突恢复、开关与敏感过滤，交棒不受影响。
- [x] 修复防回传误过滤，依次复制 A、B、A 时对端收到最后一次 A。区分主动重复制与程序回写并补回归测试（[复现记录](docs/research/2026-12-19-clipboard-file-interaction.md)）。
- [x] 剪贴板每个对端只保留最新有效内容，离线待发固定 10 分钟自动丢弃，无配置项。重连不覆盖本机新复制。覆盖过期边界、睡眠、首次重连读到新值、双方离线复制和慢图晚到的回归测试（[同步策略](docs/superpowers/specs/2026-12-19-clipboard-file-interaction-design.md) · [复现记录](docs/research/2026-12-19-clipboard-file-interaction.md)）。
- 配对与设备档案（[设计](docs/superpowers/specs/2026-10-17-pairing-design.md)），按顺序推进：
  - [x] 持久化 TLS 身份、`peers.toml` 设备档案、握手 v3（承诺式配对码、信任判定、令牌自动配对），`PROTOCOL_VERSION` 升到 3
  - [x] 档案驱动唤醒：启动时把档案设备交给协调器，`wol_mac` 档案优先，`WakeTarget.last_ip`；`hello.wol_mac` 上报承载连接的网卡当前 MAC；`WolWaker` 同时发往 `255.255.255.255`、子网广播和最后已知 IP
  - [x] mDNS 广播与浏览，拨号地址依次取 mDNS、档案、配置
  - [x] `baton-agent` 抽成库 `Agent::start`，面板进程内运行 agent 与热键，保留无界面 `deskbaton`
  - [x] 面板「设备」卡片：配对请求（6 位码、同意 / 拒绝）、已配对设备、可配对设备与发起配对、取消配对
  - [ ] 🔧 配对设计验收清单第 1–5 项
- 零配置（[设计](docs/superpowers/specs/2026-10-17-zero-config-design.md)），按顺序推进：
  - [x] 本机输入源编码自动学习：`InputActivity` 端口与 macOS / Windows 实现、`InputCodeLearner`、`state.toml`、协议 v5 `input_code` 消息、协调器本机编码可变
  - [x] 自动拨号未配对设备，配对请求去掉配对码，「可配对」按钮改为「连接」
  - [x] 面板「电脑」卡片：按电脑列出、点对端交棒（`Event::HandoffTo`）、「重新识别本机接口」
  - [x] 面板随交棒刷新：本机或对端持棒状态落定时通知面板重读显示器，状态变化立即补发心跳；本机不持棒时按对端心跳高亮持棒的电脑（零配置设计 5.4）
  - [ ] 🔧 零配置设计验收清单第 1–5 项
- [x] 离线 Windows 直接切输入源、超时不切回；Windows `stay_awake` 用 PowerRequest 拦住系统睡眠（[设计](docs/superpowers/specs/2026-10-18-offline-switch-design.md)）
  - [ ] 🔧 关机后按电源、未进桌面时从 Mac 点 Windows，立刻看到开机或登录画面
  - [ ] 🔧 人在 Mac 上超过 Windows 空闲睡眠时间，Windows 不睡，能切回去
- [x] Windows 自验第 1 层：`scripts/check-windows.sh` 在 Mac 上用 cargo-xwin 跑 Windows 目标 clippy，`ship.sh` 在 Mac 上接入
- [x] 按需 CI：`scripts/verify-ci.sh` 默认只跑 Windows，`--full` 检查 Windows 和 macOS，`--pack [windows|macos|all]` 单独打包。复用可用的同范围验证，Windows 验证包执行安装冒烟
- [x] 最小 CI：本地 `scripts/windows-dev.sh verify` 一键回归，普通 main 推送只检查 Windows，文档跳过，PR 和正式发布检查 Windows 和 macOS，取消普通提交的重复打包
- [x] [日常版双端更新与回滚](docs/superpowers/specs/2026-12-19-local-iteration-design.md)：本地并行构建、原位更新、失败恢复和在线校验
- [x] 前端热更新：显式开发会话内自动刷新面板，发布版继续内嵌资源
- [x] Windows 远程调试脚本（[设计](docs/superpowers/specs/2026-12-18-windows-debug-design.md)）：经 SSH 构建部署独立开发版、在登录会话里启动面板、取日志和截图、回归与回退
  - [ ] 🔧 在已配对的 Windows 真机上验收测试实例，确认不影响日常面板
  - [ ] 🔧 单独验收真实显示器的自动交棒往返与故障恢复
  - [x] 运行中的 agent 提供本地控制入口（查询持棒 / 对端状态、触发交棒），供远程脚本断言
  - [ ] Mac 命令行 agent 在 `--debug-control` 下收到 SIGTERM 后清理本次会话目录与 active 标记
- [x] 托盘通知、开机自启（面板「本机」卡片，见 `docs/superpowers/specs/2026-10-17-panel-settings-design.md`）
- 安装器（[设计](docs/superpowers/specs/2026-10-18-installer-design.md)），按顺序推进：
  - [x] `tauri.conf.json` 打开 bundle：`productName` 改为 DeskBaton，`targets` 为 dmg + nsis，Windows `currentUser`
  - [x] NSIS 钩子写入 / 删除 HKCU Run 键
  - [x] macOS 安装版首次启动用 `SMAppService` 登记登录项；开发版维持 LaunchAgent
  - [x] `baton-sleep-helper` + 安装版经助手执行 pmset；开发版维持 sudoers
  - [ ] 加固睡眠助手 XPC，检查调用方身份并拒绝缺失或类型错误的 disablesleep 字段
  - [x] `pack.yml` 在 main / 手动触发时打 `.dmg` 与 NSIS，上传后改名为设计第 3 节文件名；删除 `windows-build.yml`
  - [x] CI：非 macOS clippy 不再因 `SleepPrivileges` 死代码失败；`beforeBundleCommand` 按仓库根找脚本，Windows 打包装时去掉该钩子
  - [x] CI：Linux 链路测试不再抢已释放端口；Pack 在 workspace `target/` 下找安装包
  - [x] Windows 安装目录实为 `%LOCALAPPDATA%\DeskBaton\`、主程序 `deskbaton-gui.exe`（冒烟测试实测）：Run 键与安装版判定改按实际路径，原先自启指向不存在的文件、安装版被判为非安装版而跳过更新
  - [ ] 🔧 安装器设计验收清单第 1–5 项
- 程序内自动更新（[设计](docs/superpowers/specs/2026-10-18-in-app-update-design.md)），按顺序推进：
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
  - [ ] 🔧 更新设计验收清单第 1–6 项
  - [x] tag 构建两个 job 同时创建 Release 会撞 `already_exists`（v0.0.9 Mac job 因此失败，重跑后通过）：先由单独 job 建好 Release，打包 job 只上传
- [ ] Mac 首次运行检查 `womp` 已开、当前网络的私有 Wi-Fi 地址为「固定」，不满足时提示
- [ ] 双向睡眠唤醒：三轮 WoL、合盖 Mac 暗唤醒检测、重连前保持唤醒、安装包内睡眠助手完整性检查
- [ ] 修复合盖 Mac 醒来时旧连接未超时、新连接短暂掉线导致 Windows 取消交棒的问题（已实现，双端真机通过，历史 Linux 文件回环失败单独跟踪）
- [ ] 🔧 Windows S3 和合盖接电的 Mac 双向唤醒，核对系统日志、配对重连和睡眠设置恢复（[免切屏联调记录](docs/research/2026-12-18-sleep-wake.md)，待用户确认）
- [x] 🔧 从 Windows 单击切回合盖睡眠的 Mac，不必开盖，外屏及键鼠恢复（2026-12-19 用户确认，[26 秒和 62 秒真睡记录](docs/research/2026-12-18-sleep-wake.md)）
- [ ] 🔧 Wi-Fi 魔术包唤醒：睡眠超过 1 小时（验收清单第 2 项）、电池供电
- [ ] 🔧 验收清单第 1–5 项
- [ ] 多台显示器适配：整机交棒，本机接的所有显示器一起切给对端（2026-10-19 用户确认）。先写设计文档，定各显示器的输入源编码学习、持棒判定、部分显示器切换失败的处理和面板展示；同型号区分依赖「待定」里的 `DisplayInfo::select` 按 id / 序列号匹配

## 显示器面板（`docs/superpowers/specs/2026-10-16-display-panel-design.md`）

- [x] `display.inputs` 配置项 + `baton-display` 屏幕模式（macOS CoreGraphics、Windows EnumDisplaySettings）
- [x] `baton-gui`：Tauri 托盘面板，显示器信息 + 输入源切换
- [x] 🔧 面板硬件验收清单第 1–3 项（Mac mini + 两台 HP D27k，2026-10-16 用户确认）
- [x] Windows 面板与 `deskbaton-cli displays` 显示物理分辨率与系统缩放比例（原先按 DPI 换算成逻辑分辨率，且 CLI 读不到真实 DPI）
- [ ] 🔧 面板硬件验收清单第 4 项（Windows）
- [x] 输入源按钮标出占用的设备（本机 / 已配对设备的名称与系统）；`hello` 增 `platform`，`PROTOCOL_VERSION` 升到 4
- [ ] 🔧 P275MV + 本机配置（USB-C `0x0F`）下面板显示「USB-C · 本机」；与 Windows 配对后，其输入口标出设备名和 Windows
- [x] 设备上线、下线或档案变化时刷新输入源按钮上的设备（随零配置「电脑」卡片一起完成：`devices-changed` 后合并刷新）
- [ ] 读取 capabilities 字符串自动识别输入口
- 亮度与声音（[设计](docs/superpowers/specs/2026-10-27-display-levels-design.md)，[调研](docs/research/2026-10-27-brightness-volume-landscape.md)），按顺序推进：
  - [x] `baton-display`：通用 Get / Set VCP 与「不支持」判定；`levels.rs` 路径选择、换算、假后端单测
  - [x] 软件调光：macOS `native/gamma.m`、Windows `SetDeviceGammaRamp`；`state.toml` 的 `dimmed_displays`，退出与启动时复原
  - [x] macOS / Windows 跟随系统默认输出调音量和静音，Mac 写亮度后回读确认，亮度和音量独立报错
  - [x] 🔧 Mac + P275MV：显示器菜单亮度置灰时，日常版面板使用「系统亮度」。独立读到 100% → 55% → 100%，用户确认画面明显变暗并恢复。
  - [x] 面板：`read_levels` / `set_level` 与写入合并；「显示器」分页「亮度与声音」卡片
  - [ ] 🔧 设计验收清单第 1–6 项
- [x] Windows 任务栏浮层 + 共享主题 token（[设计](docs/superpowers/specs/2026-10-18-panel-platform-chrome-design.md)）
  - [ ] 🔧 Windows：面板对准托盘图标、任务栏上方，打开无 480 高闪帧
  - [ ] 🔧 切分页高度不变，内容超出则滚动

## 文件快传（[设计](docs/superpowers/specs/2026-10-19-file-transfer-design.md)），按顺序推进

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
- [ ] 🔧 Mac / Windows 日常桌面验收。双方升级后确认应用首次粘贴、系统右键、真实剪切、托盘上下锚点、焦点与任务变化时的误触。
- [ ] 验证新版 macOS 和 Windows 安装包内的 CLI 与系统菜单入口，检查安装、升级和卸载。
- [ ] 🔧 文件快传设计验收清单第 1–6 项
- [ ] 回环测试 `sends_a_folder_and_files_with_rename_on_conflict` 在原 Linux CI 上偶发失败：接收端读到 `Connection reset by peer`，结果成了 `Canceled { by_peer: true }` 而不是 `Done`；已改为双向等待 TLS 关闭，Mac / Windows 回归通过，原 Linux 环境仍待复核

## P3 · M3 扩展（另立设计文档）

- [ ] HID 唤醒配件（Wi-Fi 魔术包不可用时的备选）
- [ ] 软件键鼠模式、不切屏模式、多机器

## 待定

- [ ] `DisplayInfo::select` 支持按完整 id / 序列号匹配，解决同型号多显示器无法区分（改核心匹配逻辑，需确认）
