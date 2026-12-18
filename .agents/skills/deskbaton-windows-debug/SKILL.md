---
name: deskbaton-windows-debug
description: 从 Mac 远程联调 DeskBaton 的 Windows 开发版，执行免切屏回归、排查面板问题或验证交棒往返。仅做交叉编译或 CI 检查时无需使用。
---

在仓库根目录运行 `scripts/windows-dev.sh`，下文列出其子命令。默认使用隔离的 `--lab` 实例。

1. 先用 `status` 记录 `slot`、`lab` 和 `other_panels`。`other_panels` 列出开发槽之外的面板，不能据此判断测试实例已启动。SSH 可用也不代表 Windows 已登录桌面。
2. 验证当前工作区用 `deploy`。复查已部署版本时，若 `lab` 为空才用 `restart`。仅排查现场时先取 `logs`，重启会覆盖会话日志。
3. 用 `test` 验证双 agent 回环。涉及界面时用 `screenshot handoff`、`screenshot devices` 或 `screenshot local`，打开 `target/windows-dev/` 下对应 PNG 核对改动。分页成功只说明页面能打开。
4. 仅对本次临时启动的实例执行 `stop`，再用 `status` 核对日常面板。报告时区分 Windows 实机上的回环结果和跨机硬件结果。

仅在用户明确要求真实切屏时，按[硬件模式](../../../docs/superpowers/specs/2026-12-18-windows-debug-design.md#显式硬件模式)核对两端调试开关和恢复手段，再运行 `roundtrip --hardware`。超时先确认持棒方和实际输入源，避免盲目重试。
