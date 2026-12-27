# Android 与 Mac、Windows 双向无感剪贴板

2026-12-27 · 一加 15T 自用调研。证据包括真机离线试验、Android 15 隔离模拟器、桌面同步器测试及公开资料。没有在公司设备上安装或测试。

## 结论

[方案 A](../superpowers/specs/2026-12-27-phone-desktop-flow-discussion.md)已定。手机、Mac、Windows 共享剪贴板，手机主动发文件时默认选当前持棒电脑。先验证纯文本和链接。

**现阶段保留微信输入法负责手机及公司设备的跨端粘贴，保留 DeskBaton 原有双电脑同步。** 公司设备不安装、不配对 DeskBaton。暂不依赖 Shizuku，不在手机增加第二套自动写入。只在电脑打开「同步空间」取回，需要独立于输入法的副本。当前一加未能在原有防护下取得这份副本。微信输入法完全漏传时，电脑端没有内容可以补取。先做可独立落地的手机主动分享，不增加电脑互联服务。这个入口需要动手机，单独验收。

### 今天只操作电脑怎样补救

若内容曾进入这台电脑的系统剪贴板，随后被覆盖，且系统历史当时已启用并收录，可直接从接收电脑找回。先用允许跨端的短句试一次。重新复制可能触发已有同步。系统历史可能保存敏感内容，和 DeskBaton 的待发队列无关。本次没有开启、查看或更改任何历史记录，也无需开启 Windows 云同步。

- [Mac 聚焦](https://support.apple.com/zh-hans/guide/mac-help/mchl40d5b86b/mac)按 ⌘空格，再按 ⌘4。选中后按 ⌘C，回原应用按 ⌘V。
- [Windows 剪贴板](https://support.microsoft.com/zh-cn/windows/apps/using-the-clipboard)在目标输入框按 Win+V，选择对应项。

能找到同一条测试短句说明它到达过这台电脑。找不到不能证明从未到达，也可能未收录、已过期或只出现在输入法候选栏。若两台电脑都没有收到过，任何本机历史都无法补取。

## 离线实测

按[试验设计](../superpowers/specs/2026-12-27-android-clipboard-probe-design.md)和[复现步骤](../../android/clipboard-probe/README.md)运行。两个不同 UID 的应用分别负责观察和前台复制，均无网络权限。只使用合成短句。每次复制观察 450 毫秒，分别统计系统通知和窗口末的主动读取。原输入法不变。没有验证真实微信输入法的行为、局域网送达或首次粘贴时延。

| 环境 | 操作 | 实际结果 |
|---|---|---|
| 一加 15T，Android 17 / API 37，ColorOS 17.0.0，普通权限 | 一轮。先在观察端有焦点时复制，随后让另一个应用连续写入普通文本、同文无标记回写、带远端提示的文本和敏感文本 | 有焦点时能读回，能排除敏感和远端样本。失去焦点后 4 次均为 0 回调，4 次均读不到描述。样本端全程有焦点 |
| 同一台一加，普通权限 | 观察端无焦点时写入一次。再让前台复制新内容，模拟旧内容晚到 | 前台读回成功，未丢焦点。观察端不能核验版本，试验因已知冲突而取消迟到写入。无法据此保证日常自动覆盖安全 |
| 同一台一加，官方 Shizuku 13.6.0，非 root | 启动服务后在官方界面请求授权 | 服务启动成功，授权时显示「Shizuku：adb 权限受限」。试验应用未获授权，未在真机运行辅助读取。已停止本轮临时服务，未更改系统保护 |
| Android 15 / API 35 隔离模拟器，同一轮并行观察普通与已授权路径 | 连续 8 轮，每轮各 2 条无标记同文、1 条远端、1 条敏感 | 普通路径 32 次均无回调且读不到描述。辅助路径 16/16 条无标记样本均在回调中匹配文字和写入应用，8/8 条远端与 8/8 条敏感均跳过。8 轮都能核对到冲突并保住新内容 |
| 同一模拟器，复制后立即按休眠键，每种状态各一轮 | 分开对照无凭据熄屏、启用凭据后实际锁定。锁后只检查描述 | 无凭据时 5 毫秒捕获，2.206 秒后未锁，描述可见。有凭据时 21 毫秒捕获，2.214 秒后确认已锁，两条路径均读不到描述。只证明这次锁前已捕获，不能保证赶得及发到电脑 |

模拟器 16 次匹配共收到 32 个通知。以写入调用前到同一回调完成正文与写入应用核对计，耗时 5–27 毫秒，中位数 11 毫秒。通知次数不能当成复制次数。未授权对照会在开始监听前退出。辅助路径依赖[非 SDK 方法](../superpowers/specs/2026-12-27-android-clipboard-probe-design.md#辅助服务的身份)，不能把模拟器结果推断到一加。

### 一加拦在了哪一步

[Shizuku 13.6.0 授权逻辑](https://github.com/RikkaApps/Shizuku/blob/v13.6.0/manager/src/main/java/moe/shizuku/manager/authorization/RequestPermissionActivity.kt#L42-L63)先检查服务是否有 `GRANT_RUNTIME_PERMISSIONS` 的实际能力。检查失败就显示这条提示，[返回本次未授权](https://github.com/RikkaApps/Shizuku/blob/v13.6.0/manager/src/main/java/moe/shizuku/manager/authorization/RequestPermissionActivity.kt#L103-L106)。真机列出的调试用户权限包括后台读和来源查询，静态记录不能替代运行时检查。提示本身没有验证剪贴板接口。[官方手册](https://shizuku.rikka.app/zh-hans/guide/setup/)单独列出 ColorOS 的限制。本方案维持现有保护，不把改变系统全局防护作为日常使用条件。

### 为什么不能两套同时写

[桌面三节点实验](2026-12-27-clipboard-coexistence.md)中，B 正常接收 A 的内容后转发 0 份。模拟第三方把同文重新写到 B，或面板自行写入，A 和 C 各收到 1 份。旧文被第三方重写还可能覆盖新复制。只排除已知取用的那次写入序号，才保留了用户主动再次复制同文的能力。这是对同步器的隔离验证，未证明微信输入法实际这样写。即使知道 Android 最后的写入应用，也无法由此断定最初复制的设备。

## 四台设备怎样分工

| 使用场景 | 日常路径 | 失败时 |
|---|---|---|
| 公司设备与现有微信输入法关联设备互传允许同步的文字 | 保持现有微信输入法关联 | 只靠原有通道。若公司设备发出的文字没到任何自用端，DeskBaton 取不到。也不能把内容直接送到公司设备 |
| 一加 15T 与自用 Mac、Windows | 保留微信输入法跨设备粘贴 | 当前没有独立的手机副本。未来若能事先送达，才可在接收端打开「同步空间」手动复制 |
| 自用 Mac 与 Windows | 原有 DeskBaton 实时同步不动 | 先核对与微信输入法共同运行时的实际写入，尤其关注同文重复、延迟覆盖和公司来源 |
| 手机发送原文件 | 主动发送，默认选已授权的当前持棒电脑 | 无法确认时手选。公司设备不在列表 |

## 为什么调整替代目标

[手机端隐私政策第 1.4.5、4.1.2 节](https://wxkeyboardcms-1258476243.file.myqcloud.com/page/article/index/4.html)与[电脑端说明](https://wxkeyboardcms-1258476243.file.myqcloud.com/page/article/index/11.html)分别说明微信输入法的跨设备复制粘贴会通过腾讯服务器同步，支持关闭该功能或移除关联设备。未确认能否只保留每台自用设备与公司设备之间的同步，同时关闭自用设备相互之间的同步。不能依赖这种设置，也不能根据漏传推断故障原因。

公司设备继续使用这一功能时，仅在家中做出同等功能无法完整替代原通道。若将来能明确隔离重叠路径，可再评估让 DeskBaton 接管自用三端的局域网剪贴板。词库、输入法本身和跨公网同步不在替代范围。

| 路线 | 手机复制后不再操作 | 判断 |
|---|---|---|
| 微信输入法加普通 APK，在电脑上点「取回」 | 无可靠的独立取回能力 | 手机后台没有拿到内容，电脑打开页面也无从补救 |
| 微信输入法加 Shizuku 辅助的同步空间 | 手机已送达时可直接在电脑取回 | 一加授权受限，暂停接入。未来仅在通过后台读取与来源验证后再试，新增通道只在手动取用时写系统剪贴板 |
| 微信输入法和 DeskBaton 同时在手机自动写入 | 技术上可能，尚未验证 | 暂缓。两边都可能再次观察到对方写入，出现重复、回传或较旧文字覆盖新复制 |
| 仅 DeskBaton 加 Shizuku 自动同步 | 一加尚未通过授权 | 即使家中三端可用，公司设备没有 DeskBaton，仍需保留原通道 |

### 公司设备不安装程序，仍需验证内容边界

[当前电脑实现](../../crates/baton-clipboard/src/access.rs#L141)读取变更序号、类型与敏感标记。[剪贴板线程](../../crates/baton-clipboard/src/bridge.rs#L243)能识别自己写入的版本，但[本机观察逻辑](../../crates/baton-clipboard/src/bridge.rs#L312)无法从一段普通文字判断它最初在哪台电脑复制。Android 查询[写入应用](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/clipboard/ClipboardService.java#822)也有独立权限检查，知道最后的写入应用仍不等于知道原始设备。

因此即使公司电脑没有安装 DeskBaton，微信输入法写入自用设备的文字也可能被当成本机复制。反过来，手动取用写入系统剪贴板后也可能被输入法再次同步。仅比较文本或设置几秒去重会误伤真实的重复复制，无法提供设备隔离。

**建议先只用无敏感信息的测试短句确认边界。** 在公司允许的范围内，分别从四端复制不同测试句。只记事件来源类别、次数和时延，不记正文。验证是否有可信的外部写入标记，能否排除微信输入法回写，验证手动取用有无回传。新通道对确认外来、敏感或无法安全判定的复制跳过自动分发。若无法可靠区分，明确报告限制，不承诺隔离，也不扩大自动同步范围。原有 Mac 与 Windows 自动同步的同类风险要单独记录。

### 为什么先把最新一条送到电脑

若等人打开电脑面板才向手机取，手机可能已锁屏。[Android 16 系统服务](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/clipboard/ClipboardService.java#655)在读取正文和描述时都会检查设备锁定状态。建议在手机解锁、复制发生时就向两台已授权电脑发送。**已送达的那条**可以在放下手机、锁屏后从电脑取用。复制后立刻锁屏仍可能赶不上，要单独计成功率。

代价是用户即使最后没点取用，两台电脑也可能已收到正文。建议单独授权，避免电脑主动任意读取手机。只保留内存中的最新一条，限定提取有效期。先不做历史、预览、磁盘缓存。若用户不接受提前传正文，按需取回只能承诺来源在线、解锁且内容仍在时可尝试。

| 故障发生在哪 | 同步空间能否帮忙 |
|---|---|
| 微信输入法漏传，DeskBaton 收到同一条 | 可以，电脑本地手动复制，不需要再拿起手机 |
| DeskBaton 已收到，因本机刚复制了别的内容而放弃自动写入 | 可以，明确点按后使用指定的远端版本 |
| 公司设备独有的内容、Shizuku 停止、手机没读到、网络断开且未送达、来源从未成功复制 | 没有新内容可取。显示实际连接和可用状态，不能用旧内容冒充刚复制的那条 |

手动取回只能补救已送达的内容。自动写入与同步空间共享采集和传输，无法互相修复这两步的故障。

## 退一步允许操作手机，能省下什么

以内容已进入来源设备的系统剪贴板为前提。DeskBaton 无需判断微信输入法同步是否成功，也不依赖它的内部记录。原文已被覆盖、自动清空或从未复制成功时，无法事后取回。

| 复制方向 | 操作 | 是否依赖手机后台读取 |
|---|---|---|
| 电脑 → 手机 | 在手机「同步空间」点「复制到手机」，向在线且已单独授权的源电脑请求这一条，成功后写入手机剪贴板 | 无需。手机在前台，只写入用户指定内容 |
| 手机 → 电脑 | 在手机「同步空间」点「发送当前剪贴板」，或者从原应用分享给 DeskBaton | 无需。点击时手机有输入焦点，分享时由来源提供内容 |
| 手机 → 电脑 | 手机一直停在原应用，只在电脑上点「从手机复制」 | 需要。即使网络随时可用，手机仍要有权取得内容。若从未发送过，电脑端无数据可取 |

[ClipboardManager](https://developer.android.com/reference/android/content/ClipboardManager#getPrimaryClip()) 允许有输入焦点的应用读取当前项。[Android 系统分享](https://developer.android.com/training/sharing/receive)可直接提供选中的文本。[Android 13 起写入有系统反馈](https://developer.android.com/about/versions/13/features)，测试时要区分系统提示和需要确认的弹窗。现有 [Android 应用](../../android/src/MainActivity.java#L112) 在前台建立连接，适合按需操作。

[桌面剪贴板](../../crates/baton-clipboard/src/bridge.rs)现有待发记录按对端维护，确认送达就清除，不能拿来当共享历史。若支持按需取用，建议只保留当前本机复制的版本、类型和有效期，点击时回到来源核对并读取。若改为手动存入，空间中才会存在独立副本。两者的授权和隐私范围不同。沿用[现有不转发规则](../superpowers/specs/2026-12-19-clipboard-file-interaction-design.md)，从对端接收的内容不得再自动提供给第三台。

## 后台读取是两种模式的共同前提

Shizuku 辅助读取允许保留原输入法。代价是手机多装一个有较高权限的应用，首次设置需要调试连接和单独授权。即使一加授权问题解决，仍需验证长期后台读写、网络恢复和系统提示。

## 为什么只在手机里加个后台服务不够

| 动作 | 公开证据 | 对 DeskBaton 的影响 |
|---|---|---|
| 手机在浏览器复制，电脑粘贴 | [Android 10 起的限制](https://developer.android.com/about/versions/10/privacy/changes#clipboard-data)要求普通应用有输入焦点或是当前默认输入法。[系统分发变化通知前](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/clipboard/ClipboardService.java#1053)也检查读取权限 | 保持连接、前台服务通知、注册监听器都不能单独解决。可能连「刚复制过」都不知道 |
| 电脑复制，手机在聊天框粘贴 | [Android 16 的读写检查](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/clipboard/ClipboardService.java#1337)允许无焦点写入，仍需通过系统操作权限检查 | 一加受控样本写入成功，真实聊天输入和提示待测。写入前还要知道手机有没有更新的内容 |
| 只给 APK 加一项权限 | [Android 17 系统清单](https://android.googlesource.com/platform/frameworks/base/+/android17-release/core/res/AndroidManifest.xml#9059)把后台读取权限限定为系统签名或特定角色。[OPPO 剪贴板读取权限说明](https://www.oppo.com/cn/how-to/list/video-53/)只说明设置入口 | 没有证据证明点「允许」即可让普通应用持续后台读。也未找到可供 DeskBaton 直接使用的[一加互联](https://connect.oneplus.com/)公开剪贴板接口 |

例子是 Mac 发出 A，手机随即复制 B，随后 A 才到达。只会写入的手机可能把 B 冲掉。因此验证时既要看收发，也要看迟到的数据有没有覆盖刚复制的内容。读权限丢失、处于锁屏或无法判断本地变化时，建议暂停手机自动读写。Mac 和 Windows 继续正常同步。

## 同类项目怎样处理后台复制

判断标准为手机停留在其他应用，复制后在另一端第一次粘贴就能用。能收进应用列表、点快捷按钮再同步、打开应用后补收，均不满足这个标准。

两条系统互联路线也有额外前提。[一加 15T 产品页注 17](https://www.oneplus.com/cn/15t)明确要求 OPPO 互联至少 16.0.35，连接电脑端并开启剪贴板同步。它可以作为接受安装客户端时的现成选项，未找到能直接让 DeskBaton 复用这一能力的公开接口。[微软列出部分地区的一加系列可用连接至 Windows](https://support.microsoft.com/en-gb/windows/apps/phonelink/connect-on-a-new-level-with-link-to-windows-on-your-surface-duo-or-samsung-or-honor-or-oppo-or-asus)，但[跨设备复制粘贴有单独的机型范围](https://support.microsoft.com/en-gb/windows/apps/phonelink/seamlessly-transfer-content-between-your-devices)。未确认这台一加支持该项，也无法覆盖 Mac 直连。两条路线都不能靠在一台电脑接收后由 DeskBaton 再发给另一台来保证三端覆盖。

| 项目 | 电脑 → 手机 | 手机 → 电脑 | 使用成本与证据边界 |
|---|---|---|---|
| KDE Connect Android | 收到文字可[写入系统剪贴板](https://github.com/KDE/kdeconnect-android/blob/d2328269a929bf9177d90c104b29bc66d4d36a80/src/main/java/org/kde/kdeconnect/plugins/clipboard/ClipboardListener.kt#L99-L111) | [自动发送条件](https://github.com/KDE/kdeconnect-android/blob/d2328269a929bf9177d90c104b29bc66d4d36a80/src/main/java/org/kde/kdeconnect/plugins/clipboard/ClipboardPlugin.kt#L178-L187)在 Android 10 起要求读取系统日志，否则提供手动发送 | 自动路径依赖[系统日志信号](https://github.com/KDE/kdeconnect-android/blob/d2328269a929bf9177d90c104b29bc66d4d36a80/src/main/java/org/kde/kdeconnect/plugins/clipboard/ClipboardListener.kt#L53-L68)与[临时界面取得焦点](https://github.com/KDE/kdeconnect-android/blob/d2328269a929bf9177d90c104b29bc66d4d36a80/src/main/java/org/kde/kdeconnect/plugins/clipboard/ClipboardFloatingActivity.kt#L38-L54)，需关注打字中断 |
| ClipCascade | 有[写入系统剪贴板](https://github.com/Sathvik-Rao/ClipCascade/blob/2f027d88b2a6b4f77d2b100840072df17343d3d8/ClipCascade_Mobile/src/android/app/src/main/java/com/clipcascade/NativeBridgeModule.kt#L590)路径 | [监听模块](https://github.com/Sathvik-Rao/ClipCascade/blob/2f027d88b2a6b4f77d2b100840072df17343d3d8/ClipCascade_Mobile/src/android/app/src/main/java/com/clipcascade/ClipboardListenerModule.kt#L75-L104)采用与 KDE 类似的日志和悬浮界面方案 | [项目说明](https://github.com/Sathvik-Rao/ClipCascade/blob/2f027d88b2a6b4f77d2b100840072df17343d3d8/README.md#L377-L405)要求日志与悬浮窗权限，每次启动前台服务仍可能需选择是否监听日志。Shizuku 在此可用于授权 |
| SyncClipboard Mobile | [项目说明](https://github.com/Jeric-X/syncclipboard-mobile/blob/b8f5bd0c56944628556d75b6f403d476f026d198/README.md)列出 Android 后台自动同步 | [Shizuku 独立服务](https://github.com/Jeric-X/syncclipboard-mobile/blob/b8f5bd0c56944628556d75b6f403d476f026d198/modules/shizuku-clipboard/android/src/main/java/expo/modules/shizukuclipboard/ClipboardUserService.kt#L276-L300)注册系统变化监听，转给应用处理 | 保留输入法，手机多一个高权限组件。依赖非公开接口，代码还要[适配不同系统签名](https://github.com/Jeric-X/syncclipboard-mobile/blob/b8f5bd0c56944628556d75b6f403d476f026d198/modules/shizuku-clipboard/android/src/main/java/expo/modules/shizukuclipboard/ClipboardUserService.kt#L375) |
| CrossPaste | [平台说明](https://crosspaste.com/mobile-tutorial/platform-comparison)分别列出接收进列表、主动拷贝到系统剪贴板 | 同一文档称 Android 可在授权无障碍服务后自动捕获 | [设置说明](https://crosspaste.com/mobile-tutorial/android-settings)另列电池优化、通知和悬浮窗等权限。仅据产品说明无法确认其捕获机制、对当前输入的影响或一加 15T 能否双向直接粘贴 |

[Android 日志访问规则](https://source.android.com/docs/core/tests/debug/understanding-logging#device-logs)对后台应用读取设备日志有额外限制，前台申请也可能要求用户确认。仅检测到权限已授予不足以判断后台链路可用。KDE 与 ClipCascade 依赖相同的前提，不能算两条相互独立的备选路径。

## 额外安装和日常维护成本

- **Shizuku 的恢复成本。** [官方手册](https://shizuku.rikka.app/zh-hans/guide/setup/)说明 Android 11 起可直接在手机上通过无线调试启动，无需 root 或连接电脑。手册提到重启后要再启动，也列出 ColorOS 的调试权限限制。较新的 [v13.6.0 发布说明](https://github.com/RikkaApps/Shizuku/releases/tag/v13.6.0)增加 Android 13 及以上连接受信任 Wi-Fi 时免 root 自动启动。要分别检查重启后辅助服务是否恢复、DeskBaton 是否恢复监听、两台电脑是否重连。仅第一项成功仍不能算通过。
- **权限的代价。** [Shizuku API](https://github.com/RikkaApps/Shizuku-API)允许获授权的代码以调试用户身份运行，权限范围远超剪贴板。建议单独授权，特权部分只处理本地变化通知和必要读取，不联网、不暴露命令执行接口。撤权后停止监听和读写，丢弃待发内容。[同品牌其他机型的启动问题](https://github.com/RikkaApps/Shizuku/issues/2149)只作为版本兼容风险，不能推断 15T 的结果。先保持系统保护原状，若必须长期降低保护才可运行，暂停这条路线。
- **若还想省掉手机上的额外应用。** [ClipVault](https://github.com/xhellogit/ClipVault#readme)展示了应用内无线调试配对与重连。仍依赖高权限调试，DeskBaton 还要负责密钥保管、授权失效和系统兼容性。自用第一轮不值得承担这部分维护。
- **若不接受调试权限。** 默认输入法具有读取资格，但要让用户换掉日常键盘。普通 APK 加无障碍授权也未在上述系统检查中获得通用豁免。保留原输入法又只用公开常规权限时，未找到可靠的全局双向方案。系统分享可以独立做，不能当作无感同步验收通过。

## 接入现有工程要改什么

1. **让手机在其他应用里也能收件。** [MainActivity](../../android/src/MainActivity.java#L122) 在暂停时停止电脑连接，[Link](../../android/src/Link.java#L195) 目前用短周期轮询处理前台控制。[清单](../../android/AndroidManifest.xml) 的目标 SDK 为 35，未声明后台传输服务。同步单独管理连接和事件，避免把前台轮询和红外发射一起搬到后台。若符合[外接设备服务类型及其权限条件](https://developer.android.com/develop/background-work/services/fgs/service-types#connected-device)，可评估用户主动开启、有持续通知的连接。Android 15 对目标 35 的 [dataSync 后台运行时长](https://developer.android.com/develop/background-work/services/fgs/timeout)有 24 小时内累计 6 小时的限制。[Doze](https://developer.android.com/training/monitoring-device-state/doze-standby) 下网络可能暂停，需测试恢复。
2. **两台电脑复用现有连接基础。** [协议 v11](../superpowers/specs/2026-12-26-android-desktop-scenes-design.md#联动首版的实现边界)仅给手机控制能力。后续复用局域网双向 TLS 和证书固定，增加独立授权的手机剪贴板能力。改变线上格式时同步升版并更新跨端格式测试。手机不加入持棒、热键或保活名单。
3. **同一台机器只有一个地方决定能否覆盖。** 复用[桌面剪贴板的版本检查和串行写入](../../crates/baton-clipboard/src/bridge.rs)。每次本机复制由来源直发两个已授权对端。接收写入也要让其他连接知道本机版本已变化，但不再转发正文。结合来源、版本和本机写入标记判断回声，仅按文本去重会漏掉用户再次复制相同文本。离线只在内存保留最新有效项，最长 10 分钟。重连后不能证明接收端仍未变化就丢弃。
4. **从短文本开始。** 首次开启与恢复时只建立本机基线，不上传旧内容。跳过敏感标记、文件和超过 32 MiB 的内容，手机另测可承受的单条上限。按版本检查 [ClipDescription](https://developer.android.com/reference/android/content/ClipDescription) 的敏感标记及 37.2 起的禁止远端同步、远端来源标记。未标记的内容也可能含秘密。不开历史、不记录正文。图片与文件单独验证。

## 一加 15T 与现有输入法的验证顺序

| 阶段 | 测法 | 决定是否继续的证据 |
|---|---|---|
| 0 · 共存基线 | 保留微信输入法关联和自用电脑现有设置，只测允许跨端的无敏感短句。公司设备不改设置、不装测试程序 | 记录现有漏传、重复写入、来源能否判别。来源不可靠时不扩大自动分发 |
| 1 · 本机，不联网 | 记下 Android、ColorOS 和辅助组件版本。先测普通应用，再在单独同意后测 Shizuku。手机留在浏览器或聊天输入框，切换中英文输入，复制预置短句，并接收延时写入的测试短句 | 仅记事件计数、匹配结果和耗时。原输入法保持焦点，第一次粘贴正确，无需点提示或回到应用。系统提示的频率单列。写入前复制新句时保住新句 |
| 2 · 恢复与撤权 | 长时间后台、锁屏再解锁、切换 Wi-Fi、重启后回到受信任网络、撤销授权。全程先不打开 DeskBaton | 区分自动恢复、需手动恢复、仍失败。恢复不补发旧正文，撤权后无读写。若每次使用都需干预，先停在此处 |
| 3 · 局域网送达 | 先手机与 Mac，再加 Windows。先让测试消息仅出现在同步空间，复制后立即锁屏或放下手机。模拟接收方剪贴板忙、本机有新复制、断线、撤权和过期 | 只在电脑取回并粘贴。分别记下手机捕获、两端送达和手动取用结果。没有捕获时不得展示为新内容 |
| 4 · 后续可选，全自动对照 | 仅在能隔离重复路径的测试环境中比较，日常公司关联保持原状。三个来源各复制，另两端直接粘贴。重试同文、快速 A→B→A、并发复制、敏感标记、单端断开与重连 | 统计六个方向的首次粘贴成功次数、复制到可粘贴耗时和额外动作。无回传、无重复写、无旧内容覆盖。关掉手机能力不影响双电脑 |

目前只完成阶段 0 的桌面模拟和阶段 1 的部分本机对照。若前置条件通过，建议连续日用一周，覆盖过夜、重启和离开后回到同一 Wi-Fi。若日常需要频繁恢复手机服务、首次粘贴不及现有方案，或发生误传和旧内容覆盖，不能判定可接管自用三端。即使通过，公司设备仍依赖微信输入法。图片需在各应用独立验收。
