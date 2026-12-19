# DeskBaton 剪贴板与文件传输交互调研

2026-12-19 · 改造前的调研与复现记录，基于 `5d5c338`。实现和验收以新版设计文档为准。

## 讨论结论

优先保证日常复制粘贴无感。文字、链接和图片内容只走剪贴板。文件跨机传输频率低，用户明确发送后才启动。交互中心沿用现有面板，只补充必要的文件操作。具体边界见[已确认的核心操作链路](../superpowers/specs/2026-12-19-clipboard-file-interaction-design.md)。

## 改造前的行为

| 动作 | 调研时的行为 | 还要用户操心的事 |
| --- | --- | --- |
| 复制文字、链接、截图 | 默认约每 500 ms 读取一次，向已配对设备实时分发，不依赖交棒。支持纯文本和 PNG，图文同时存在时选图。跳过两种已知敏感标记和超过 32 MiB 的内容。 | 复制后立刻粘贴可能太早。富文本格式会丢失。敏感标记依赖源应用提供。 |
| 对端休眠或重连 | 每台单独排队，默认最多 10 条，进程退出丢弃。恢复在线后按队列顺序提交，提交成功就出箱。设备行只显示待发数。 | 待发数归零只代表本机已提交。对端是否真正写入没有回执，旧内容还可能覆盖新内容。 |
| 选文件或文件夹发走 | 面板右键设备再选文件，或从访达「服务」和 Windows「发送到」沿用已有选择。只有一台配对设备时直发，多台时上次目标排首位。离线先尝试唤醒，最多等 30 秒。 | 系统菜单入口较深。单目标直发也会主动打开面板。 |
| 接收与继续使用 | 默认自动存入下载目录，可改目录或要求确认。有进度、取消、校验、同名改名与定位。接棒时有待确认或近期未看的接收结果会弹面板。 | 想放进项目或作为附件时还要再操作。接棒弹面板可能打断下一次粘贴。整次失败可按原路径重发，部分成功只显示数量，无法只补失败项。 |

依据为[实时同步设计](../superpowers/specs/2026-10-18-clipboard-realtime-design.md)、[文件快传设计](../superpowers/specs/2026-10-19-file-transfer-design.md)、[轮询与目标选择](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-agent/src/lib.rs)、[系统剪贴板](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-clipboard/src/access.rs)、[系统发送入口](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-gui/src/files.rs)、[面板弹出条件](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-gui/src/agent.rs)、[卡片动作](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-gui/ui/main.js)和[文件会话](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-files/src/lib.rs)。[待办](../../TODO.md)中两项真机验收仍未勾选，另有一次文件传输收尾偶发失败待查。

### 复现了三种会影响粘贴结果的情况

前两项使用内存中的 `ClipboardAccess`，每次复制后执行一次真实 `ClipboardBridge::tick`，用同步回调将发送内容交给另一端 `ClipboardSync::unpack`。第三项只验证实际分帧与重组顺序。没有读写系统剪贴板，也没有模拟网络延时或真实切屏。

| 操作 | 本地验证结果 | 原因与建议 |
| --- | --- | --- |
| 双方在线，依次复制 A、B、A | 只发送 A、B，接收端最后是 B | [最近 32 项内容哈希](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-clipboard/src/echo.rs)还记得 A。[采集逻辑](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-clipboard/src/bridge.rs)把主动重复制和程序回写都过滤了。应识别复制动作和写入来源。 |
| 离线时复制旧值，首次在线轮询恰好读到新值 | 先发新值，再发旧值，接收端最后是旧值。对照组在离线时已采集两项，上线后顺序正确。 | [分发](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-clipboard/src/bridge.rs)发生在[清空积压](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-core/src/outbox.rs)之前。同一来源的新旧内容应统一排序。 |
| 一起入队，先放 65,537 字节模拟图片负载，再放短文本 | `SendQueue` → `Reassembler` 先完成文本，后完成图片。这里只验证完成顺序，没有解码图片。 | [各次传输按块轮转](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-net/src/mux.rs)，[重组完成](https://github.com/Rossettaylm/deskbaton/blob/5d5c33810d52727c5cd81a18374ed73d9c5a18ec/crates/baton-net/src/transfer.rs)后缺少复制先后信息。保留控制帧优先，让接收端能拒绝旧内容覆盖较新的复制。 |

因此要分别判断「内容是否送到」和「现在是否还应该写入剪贴板」。新版方向为每个对端只保留最新有效内容，离线期间双方都复制过时建议各自保留，避免仅凭两台机器的时钟判断。继续防转发和过滤敏感标记。具体场景见[同步策略第 2 节](../superpowers/specs/2026-12-19-clipboard-file-interaction-design.md)。

## 开源产品怎么处理「复制后去另一台继续用」

下表依据官方文档和仓库源码。源码反映调研时的主线实现，未逐款做双机实测。最后一列记录调研时考虑过的方案。是否采用见下方取舍。

| 产品 | 用户动作与实现边界 | 值得借鉴的做法 |
| --- | --- | --- |
| CrossPaste | 同一套跨设备剪贴板覆盖文本、图片、文件、HTML、RTF，还提供历史搜索和自动清理。[项目说明](https://github.com/CrossPaste/crosspaste-desktop#crosspaste-universal-pasteboard-across-devices) | 借鉴跨类型的复制粘贴体验。历史检索需要另行决定保存内容和期限，目前 DeskBaton 没有留存正文的产品授权。 |
| PowerToys Mouse Without Borders | 共用键鼠时，复制文件、切到另一台 Windows 电脑、粘贴。官方注明仅支持单文件，复制上限 100 MB，多选和文件夹要先压缩。[使用说明与已知限制](https://learn.microsoft.com/zh-cn/windows/powertoys/mouse-without-borders) | 用系统复制、粘贴承接日常操作。多选或文件夹超出能力时，保留整批选择，允许直接转为快传，避免重新选文件。 |
| KDE Connect | 桌面端先检查接收能力和大小，再把文件传到临时目录，成功后写入本地文件 URL。多选时监听器只取第一个 URL。重连时另有规则，忽略时间未知或早于本机更新的剪贴板快照。[剪贴板插件](https://github.com/KDE/kdeconnect-kde/blob/master/plugins/clipboard/clipboardplugin.cpp#L77-L188) · [监听器](https://github.com/KDE/kdeconnect-kde/blob/master/plugins/clipboard/clipboardlistener.cpp#L79-L135) | 小文件可以先传好再粘贴。需要处理传输期间用户又复制了新内容的情况。离线补送和更新当前剪贴板也应分开考虑。 |
| RustDesk | 先通知对端并提供文件清单，应用读取文件时再按偏移请求内容。Windows 使用文件流，macOS 源码中有临时文件和粘贴观察逻辑。[交互时序](https://github.com/rustdesk/rustdesk/blob/master/libs/clipboard/README.md#how-it-works) · [macOS 实现](https://github.com/rustdesk/rustdesk/blob/master/libs/clipboard/src/platform/unix/macos/pasteboard_context.rs) | 大文件按需读取能减少无用传输，但读取时源机必须仍能提供内容。分别验证 Finder、资源管理器、聊天附件框和外接盘，不能把应用读取等同于用户明确按下粘贴。 |
| LocalSend | macOS 支持拖文件或文字到菜单栏图标，Windows 有系统分享入口。可让收藏设备自动接收，桌面端「在文件夹中显示」会选中收到的文件。[1.16.0–1.16.1 更新记录](https://github.com/localsend/localsend/blob/main/app/assets/CHANGELOG.md#1161-2024-11-05) · [1.18.0 更新记录](https://github.com/localsend/localsend/blob/main/app/assets/CHANGELOG.md#1180-2026-08-10) | 主动发送时，尽量沿用用户已经选中的内容。接收后直接定位到实际文件，尤其要能找到因重名而改名的那一份。 |

## 方案取舍

- 采用实时同步文本与图片的操作方式，优先解决首次粘贴错误。中心不额外保留历史或暂存内容。
- 文件沿用现有快传。保留已选内容，单目标直发，多目标只选一次。优先让后台发送和接收成功都不抢焦点，在需要时能直接定位实际文件。
- 暂不采用 KDE Connect 的文件预传或 RustDesk 的按需读取。低频文件传输已有明确的发送入口，普通复制不应让其他电脑获得文件名或读取权限。Windows 的[虚拟文件流](https://learn.microsoft.com/en-us/windows/win32/shell/clipboard#cfstr_filecontents)和 macOS 的[拖放文件承诺](https://developer.apple.com/documentation/appkit/supporting-drag-and-drop-through-file-promises)不列入本轮验证。
