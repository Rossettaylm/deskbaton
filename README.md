# DeskBaton（交棒）

一台显示器、多台电脑，按一个热键，把画面和键鼠一起交给另一台电脑——包括唤醒合盖睡眠中的 MacBook。

> 状态：早期开发，仅有工程骨架，尚不可用。

## 工作方式

- **切画面**：通过 DDC/CI 切换显示器输入源。
- **切键鼠**：键鼠插在显示器 USB 口上时由显示器内置 KVM 跟随；也预留了纯软件转发模式。
- **唤醒**：对端睡眠时按配置依次尝试 Wake-on-LAN、HID 唤醒配件、提示用户。

## 代码结构

| crate | 职责 |
|---|---|
| `baton-core` | 领域类型、协议、配置、端口接口、交棒协调器（与平台无关） |
| `baton-display` | DDC/CI 输入源控制（Windows / macOS） |
| `baton-power` | 本机睡眠控制、唤醒对端 |
| `baton-input` | 键鼠路由：显示器 KVM 模式 / 软件模式 |
| `baton-net` | 局域网发现、配对、加密传输 |
| `baton-macos-sys` | macOS 原生胶水（ObjC） |
| `baton-agent` | 常驻程序 `deskbaton` |
| `baton-cli` | 调试工具 `deskbaton-cli` |

## 文档

- [开源生态调研](docs/research/2026-10-16-kvm-input-switch-landscape.md)
- [首版设计](docs/superpowers/specs/2026-10-16-deskbaton-design.md)

## 开发

```bash
cargo test --workspace
cargo run -p baton-cli -- --help
```

### 免切屏回归

本机用 `cargo run -p baton-agent -- --lab` 启动两个隔离的 agent，在另一终端运行 `cargo run -p baton-cli -- debug --lab test`。可用 `status` 查询状态、`quit` 退出。测试会走真实 TLS、双向交棒和文件传输，显示器、电源、剪贴板使用模拟实现。

Windows 需已登录桌面，Mac 通过已验证主机密钥的 SSH 别名连接（默认 `deskbaton-win`，可设 `DESKBATON_SSH_HOST`）。安装 `cargo-xwin`、LLVM 和 Rust 的 `x86_64-pc-windows-msvc` 目标后，在 Mac 运行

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
