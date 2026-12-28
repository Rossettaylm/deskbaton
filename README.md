# DeskBaton（交棒）

一台显示器、一套键鼠，在 Mac 和 Windows 之间按热键或点一次「切换到」就能切换。两台电脑通过局域网配对，支持实时同步文字和图片、主动发送文件。

当前重点是单屏双电脑交棒，尤其是接电合盖 MacBook 的唤醒、等待反馈和失败恢复。[Android 联动版](android/README.md)支持手机查看两台电脑的状态、单独让已授权电脑睡眠或唤醒、请求交棒、前台跟随音箱选源、独立红外遥控和单独授权的「玩 Switch」。从游戏返回时，手机等待显示器搜到电脑，再按所选目标完成交棒。手机分享文件仍在规划中。

## 工作方式

- **切画面**：通过 DDC/CI 切换显示器输入源。
- **切键鼠**：键鼠接到显示器的 USB 口，需显示器内置 KVM 支持跟随输入源切换。
- **唤醒**：通过 Wake-on-LAN 尝试唤醒。合盖 Mac 等待重连并准备好再切屏。离线 Windows 在已识别接口时直接切入，方便查看开机或登录画面。

## 代码结构

| crate | 职责 |
|---|---|
| `baton-core` | 领域类型、协议、配置、端口接口、交棒协调器（与平台无关） |
| `baton-display` | DDC/CI 输入源控制（Windows / macOS） |
| `baton-power` | 本机睡眠控制、唤醒对端 |
| `baton-input` | 显示器 KVM 键鼠路由，预留软件模式 |
| `baton-net` | 局域网发现、配对、加密传输 |
| `baton-clipboard` | 实时剪贴板同步 |
| `baton-files` | 文件与文件夹收发 |
| `baton-gui` | 托盘面板，内置 agent |
| `baton-sleep-helper` | macOS 安装版睡眠助手 |
| `baton-macos-sys` | macOS 原生胶水（ObjC） |
| `baton-agent` | 常驻程序 `deskbaton` |
| `baton-cli` | 调试工具 `deskbaton-cli` |

## 对端状态

两端都更新到协议 v12 后，在「设置 → 设备管理」为指定电脑开启「共享本机状态」。默认关闭，双方分别设置。双电脑首页将供电、电量和锁屏状态放在对端名称下。点击信息区展开详情，只有点击下方「切换到」按钮才会交棒。读不到的项目会省略，断线后仅显示本次运行期间的最近在线时间。

命令行用 `deskbaton devices --json` 查看状态和配对指纹，用 `deskbaton share-status --to <完整配对指纹> on` 开启共享，换成 `off` 即可关闭。详见[对端基础状态](docs/superpowers/specs/2026-12-19-peer-status-design.md)。

## 剪贴板和文件快传

配对后，文字和图片内容实时同步，直接在另一台电脑粘贴。离线只保留最新一次有效复制，10 分钟后丢弃。断线期间两边都复制过时，各自保留本机内容。

复制文件或文件夹后打开面板，点「发送到」才会传输。也可以使用访达的「服务」或资源管理器的「发送到」。设备管理在齿轮设置中。文件默认保存在对端下载目录。

终端使用安装目录里的 `deskbaton`。Mac 在 `/Applications/DeskBaton.app/Contents/MacOS/`，Windows 在面板程序同目录。将该目录加入 PATH 或直接用完整路径。保持面板或无界面 agent 运行。

```sh
deskbaton devices --json
deskbaton send -- "./报告 1.pdf" ./附件
deskbaton send --to Windows --wait -- ./附件
```

默认返回本机任务号，`--wait` 等到对端全部保存才成功。多台电脑时建议脚本传入 `--to`，支持唯一名称和完整指纹。详见[同步规则、单页面板和 Yazi 按键配置](docs/superpowers/specs/2026-12-19-clipboard-file-interaction-design.md)。

## 文档

- [产品与架构设计](docs/superpowers/specs/2026-10-16-deskbaton-design.md)
- [单屏双电脑交棒体验与验收](docs/superpowers/specs/2026-12-19-dual-computer-handoff-design.md) · [工作清单](TODO.md)
- [开源生态调研](docs/research/2026-10-16-kvm-input-switch-landscape.md)

## 开发

```bash
cargo test --workspace
cargo run -p baton-cli -- --help
```

### 本地快速迭代

从 Mac 仓库根目录运行。只预览界面用 `watch`，想让两台电脑日常使用当前代码就运行 `all`。支持未提交改动，不触发 Git、CI 或发布。

| 命令 | 行为 |
| --- | --- |
| `scripts/dev.sh watch` | 打开 Mac 隔离预览。加 `win` 只预览 Windows，加 `all` 同时预览两端 |
| `scripts/dev.sh status` | 查看两端日常版程序摘要、进程和在线设备数 |
| `scripts/dev.sh all` | 并行构建，备份并更新两端正在运行的日常版。单端用 `mac` 或 `win` |
| `scripts/dev.sh rollback` | 恢复上次实际变动的端和程序版本。再次回滚可切回。同一构建重复部署保留原回退点 |

**预览** 使用独立的模拟设备。保存 `crates/baton-gui/ui/` 中的 `panel.css`、`style.css`、`theme.css` 会保留页面并替换样式。修改 `index.html` 或 `main.js` 会重载页面。终端等 WebView 确认才显示生效。按 Ctrl+C 只退出本次预览。Rust、字体等其他资源改动要重启预览。预览不会覆盖日常版。

**更新** 需要 Python 3、Rust 工具链和当前用户可写的安装版。Mac 使用 `/Applications/DeskBaton.app`，保留原睡眠助手和注册信息，重新做本地签名。Windows 需要下文的 SSH、交叉编译环境及已登录桌面，根据当前用户的安装记录定位。更新使用 debug 构建，替换 GUI 和配套 CLI，保留原配置与配对。安装器、助手和系统菜单注册改动仍要验证安装包。

更新会短暂断连，请避开文件传输、切屏和程序内升级。脚本校验程序摘要、启动情况、配对指纹和原在线设备重连。失败自动恢复。如果断电或 SSH 中断导致恢复未完成，恢复连接后运行 `scripts/dev.sh rollback`。回滚只还原程序，不还原用户数据。详见[日常版本地迭代](docs/superpowers/specs/2026-12-19-local-iteration-design.md)。

### 验证与发布

日常开发只跑本地测试和需要的真机回归。提交用 `scripts/ship.sh "fix: 中文标题"`，脚本会检查、提交并推送当前工作区。普通 main 推送只跑 Windows CI，PR 跑双平台；仅改根目录 Markdown 和 `docs/` 时跳过。推送匹配工作区版本的 `vX.Y.Z` tag 才会在双平台检查通过后创建 Release、签名并发布。

以下命令按需使用。每次只选一项，会把工作区（含未提交改动）同步到远端 `agent/verify-<分支>`。

| 命令 | 云端执行内容 |
| --- | --- |
| `scripts/verify-ci.sh` | Windows 原生检查、测试和开发版 exe |
| `scripts/verify-ci.sh --full` | Windows、macOS 检查和测试，附 Windows 开发版 exe |
| `scripts/verify-ci.sh --pack windows` | Windows 安装包及安装冒烟 |
| `scripts/verify-ci.sh --pack macos` | Mac DMG、签名和睡眠助手检查 |
| `scripts/verify-ci.sh --pack` | 分别执行上面两项打包验证，等同于 `--pack all` |

同一验证分支上，仅文档变化可沿用原快照。相同范围的运行仍在进行时直接等待；已成功且产物有效时返回原链接。末尾加 `--force` 可重新运行。开发版保留 3 天，安装包保留 7 天。手动打包不创建 Release。

### 免切屏回归

本机用 `cargo run -p baton-agent -- --lab` 启动两个隔离的 agent，在另一终端运行 `cargo run -p baton-cli -- debug --lab test`。可用 `status` 查询状态、`quit` 退出。测试会走真实 TLS、双向交棒和文件传输，显示器、电源、剪贴板使用模拟实现。

Mac 开发版运行 `cargo build -p baton-gui -p baton-cli -p baton-agent` 后，用 `python3 scripts/check-macos-send.py` 验证隔离面板快捷发送、重复转发、日志和实际落盘。

Windows 需已登录桌面，Mac 通过已验证主机密钥的 SSH 别名连接（默认 `deskbaton-win`，可设 `DESKBATON_SSH_HOST`）。安装 `cargo-xwin`、LLVM 和 Rust 的 `x86_64-pc-windows-msvc` 目标后，在 Mac 运行

```bash
scripts/windows-dev.sh status
scripts/windows-dev.sh verify
```

`verify` 一次完成交叉编译、部署、回环、CLI 送达和单页面板测试，也可用 `verify --native` 在 Windows 编译。初始没有测试实例时会自动退出临时面板。已有测试实例时，成功保留新版本运行，失败尝试恢复原版本。若要截图或逐步排查，可分步执行

```bash
scripts/windows-dev.sh deploy
scripts/windows-dev.sh test
scripts/windows-dev.sh screenshot handoff
scripts/windows-dev.sh stop
```

- `deploy` 交叉编译并上传到 Windows 当前用户的 `DeskBatonDev` 目录。也可传入验证 CI 的 `DeskBaton-windows-dev` 解压目录，或用 `deploy --native` 上传构建输入并用 Windows 的 rustup stable MSVC 编译。单独编译用 `build` 或 `build --native`。
- `status`、`logs`、`restart`、`rollback` 分别检查状态、读取测试日志、重启和切回另一开发槽。停止后用 `restart` 再次启动。只操作独立的测试版。
- `show` 和 `screenshot` 可选 `handoff`、`devices`、`local`，截图放在 `target/windows-dev/`。测试和截图会在 Windows 桌面短暂显示面板，截图仅含 WebView。
- 真实硬件验证见[调试设计](docs/superpowers/specs/2026-12-18-windows-debug-design.md)。测试实例模拟的往返无法证明 KVM 和画面实际切换。

## 许可证

[GPL-3.0-or-later](LICENSE)
