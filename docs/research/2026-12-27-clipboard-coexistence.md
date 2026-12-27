# DeskBaton 与微信输入法共用剪贴板时的转发边界

2026-12-27 · [手机与电脑取用方案](../superpowers/specs/2026-12-27-phone-desktop-flow-discussion.md)的桌面隔离实验。未读取或改写系统剪贴板，未启动输入法、连接手机或操作公司电脑。以下结果只覆盖 DeskBaton 同步器。

**建议保留现有粘贴路径。** [一加离线实测](2026-12-27-android-clipboard.md#离线实测)尚未通过后台采集，暂缓手机独立投递。将来若能取得可信副本，电脑收到时不碰系统剪贴板。用户点「复制到本机」时必须由现有剪贴板线程处理。实验里，面板若自行写入，另外两个已连接的对端各收到了 1 份正文。只排除这次取用对应的系统序号，就能避免这次转发，同时保留下次用户主动复制同文的能力。

公司电脑保持原有微信输入法关联，不安装、不配对 DeskBaton。[微信输入法隐私政策第 1.4.5、4.1.2 节](https://wxkeyboardcms-1258476243.file.myqcloud.com/page/article/index/4.html)说明跨设备复制粘贴使用腾讯服务器，可关闭功能或移除关联设备。未找到它向第三方保证保留来源、识别 DeskBaton 标记或跳过手动取用内容的约定。只要有应用把外来内容重写成普通文本，自用端就可能把它再次传出去。这个风险也存在于原有双电脑同步。

## 如何复现

在仓库根目录运行，离线模式需要本地已有依赖。

```sh
cargo test --offline --locked -p baton-clipboard
cargo clippy --offline --locked -p baton-clipboard --all-targets -- -D warnings
cargo fmt -p baton-clipboard -- --check
```

本次在 Mac 上运行，11 个原有单测、4 个新增实验通过，失败 0。Clippy 和格式检查通过。单跑新增用例可在测试命令末尾加 `--test coexistence`。

[实验代码](../../crates/baton-clipboard/tests/coexistence.rs)把三个真实 `ClipboardBridge` 连成 A ↔ B ↔ C，A 与 C 不直连。三者是内存节点，均模拟已配对的桌面端，均不代表公司电脑。每端从假 `ClipboardAccess` 读取变更序号和内容，按真实 `tick`、`unpack` 流程交换消息。每次单独统计各端发出的非空正文、每次写入的顺序和最终待发数。版本通告、请求与回执都不计为正文。

| 操作 | 观察结果 |
|---|---|
| A 复制，B 经协议接收 | A 发 1 份，B 写 1 次，未回传 A，也未转发 C |
| B 将收到的同文无标记重写两次，每次都先让同步完成 | 每次 B 都向 A、C 各发 1 份。与用户主动再次复制同文的可见输入相同 |
| 用面板直接调用 `write_at` 模拟手动取用，写前检查本机序号 | B 向 A、C 各发 1 份。版本检查只能防止覆盖已变更的本机内容 |
| 正向对照，B 已有 2 个待发，假适配器仅把随后取用的确切序号报告为不可分发 | A、C 都没写入，旧待发清零。B 再次复制同文，A、C 各收 1 份 |
| A 的旧正文已排入 B，B 在处理前复制新文 | B 没写入旧文，A、C 各收到 B 的新文 |
| 上一轮完成后，另一个程序把旧文重新写到 B，产生新序号 | A、C 又各收到 1 份旧文，覆盖了新文。协议只能识别自身版本的迟到 |

正向对照在模拟层将已知序号映射为 `ClipboardRead::Sensitive`，用于验证现有「不分发」分支。它预先知道哪次写入属于取用，未证明能从任意第三方写入推断来源，也没有验证微信输入法实际会重写。测试通过表示这些行为可复现，包含表中的风险。

原有[冲突单测](../../crates/baton-clipboard/src/bridge.rs#L493)还验证了双方离线各自复制后保留各自内容，重连不补旧文，下一次复制同文可以发送。[假时钟测试](../../crates/baton-clipboard/src/bridge.rs#L510)中，发送方待发在 599 秒仍保留，600、601 秒均清除，跨睡眠和重试不续期。[现有正文标头](../../crates/baton-clipboard/src/sync.rs#L15)没有源端有效期，以上结果只验证待发队列。已发在途正文和未来同步空间的副本要另验过期。

## 哪些信号可以用

[现有桌面适配器](../../crates/baton-clipboard/src/access.rs#L141)读取变更序号和格式，明确排除的[敏感格式](../../crates/baton-clipboard/src/access.rs#L8)是 `org.nspasteboard.ConcealedType` 和 `ExcludeClipboardContentFromMonitorProcessing`。[本地观察逻辑](../../crates/baton-clipboard/src/bridge.rs#L312)没有写入应用或原始设备信息。下表列出可进一步验证的系统能力。

| 平台 | 可以据此做什么 | 不能据此推断什么 |
|---|---|---|
| macOS | [changeCount](https://developer.apple.com/documentation/appkit/nspasteboard/changecount)可核对本次写入后的所有权变化。macOS 10.12 起写入可用 [currentHostOnly](https://developer.apple.com/documentation/appkit/nspasteboard/contentsoptions/currenthostonly) 限制系统跨设备共享。[程序化读取权限](https://developer.apple.com/documentation/appkit/nspasteboard/accessbehavior-swift.enum)应按系统与 SDK 可用性判断，拒绝或需要提示时不假定后台可读 | [AppKit 公开接口](https://developer.apple.com/documentation/appkit/nspasteboard)中未找到可验证任意写入原始设备的能力。前台应用可能与写入方不同。[社区约定](https://nspasteboard.org/)的 `org.nspasteboard.source` 由应用填写，可为空，远端和自动生成标记可辅助排除 |
| Windows | [序号](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-getclipboardsequencenumber)可检测变化，窗口站无访问权会返回 0，延迟渲染也会影响时机。[所有者窗口](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-getclipboardowner)存在时可查[所属进程](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-getwindowthreadprocessid)。Windows 10 1809 起可另查 [IsFromRoamingClipboard](https://learn.microsoft.com/en-us/uwp/api/windows.applicationmodel.datatransfer.datapackagepropertysetview.isfromroamingclipboard?view=winrt-26100) | 有数据时所有者仍可为空。进程只描述本机窗口，系统漫游标记不能证明第三方写入的路径。[排除历史和云同步的格式](https://learn.microsoft.com/en-us/windows/win32/dataxchg/clipboard-formats#cloud-clipboard-and-clipboard-history-formats)只说明 Windows 的处理方式 |
| Android | [ClipDescription](https://developer.android.com/reference/android/content/ClipDescription) 在 API 33、34 分别提供敏感和远端提示。37.2 另有 `isRemoteClipboard`、`isExcludedFromRemoteClipboard` 和可为空的设备名。可见远端、敏感或禁止同步标记时排除 | 标记缺失不能证明本地来源。设备名不能替代已配对身份。不能假设一加当前系统支持 37.2，也不能假设输入法设置这些字段 |

**手机有一项值得优先实测的能力。** AOSP Android 16 的 [getPrimaryClipSource](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/clipboard/ClipboardService.java#822) 要求 [SET_CLIP_SOURCE](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/res/AndroidManifest.xml#8437)，还要通过读取和锁屏检查。普通应用不能靠授权读正文获得这一权限。AOSP 的 Shell 清单同时请求[后台读取](https://android.googlesource.com/platform/frameworks/base/+/android16-release/packages/Shell/AndroidManifest.xml#345)与[来源权限](https://android.googlesource.com/platform/frameworks/base/+/android16-release/packages/Shell/AndroidManifest.xml#665)，[Shizuku UserService](https://github.com/RikkaApps/Shizuku-API) 经 ADB 启动时以 shell 身份运行。可在用户单独授权后，先离线测试两项能力。清单声明不保证 ColorOS 放行。即使成功，也只得到登记的来源包名，[有权限的系统组件可以指定来源包](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/clipboard/ClipboardService.java#514)。

## 建议的安全边界

1. **先验证来源，再增加自动投递。** 手机只考虑用户授权且实测能区分的本机来源。排除输入法回写、DeskBaton 接收、敏感、外来和来源不明的变化。先核对来源与描述，读前后变更、权限失效或锁屏时放弃，不上传包名。无可靠判据就暂停新通道，不把一次同文匹配、时间窗口或前台应用当作放行依据。
2. **取用与接收共用写入流程。** 绑定已配对来源、用户选择的版本、有效期和点击时的本机序号。在[剪贴板线程](../../crates/baton-agent/src/lib.rs#L374)重新核对后，复用[接收写入](../../crates/baton-clipboard/src/bridge.rs#L243)的串行处理，记录确切写入序号，使旧待发和在途拉取失效，只通告版本变化。系统序号检查与实际写入之间仍有竞争窗口，要在真机验证。不能暂停监听几秒或让界面自己复制。
3. **控制副本和系统剪贴板各自的范围。** 同步空间单独授权，内存仅留最新有效项，从源端复制起最多 10 分钟，无法核验剩余寿命时拒收。到期、停用和撤权清理副本，不清空系统剪贴板。取用时可加系统支持的本机限定或排除云同步标记，仍需说明其他应用可能读到并再次同步。不能承诺与公司内容隔离。
4. **真机只用允许同步的无敏感短句。** 维持原有关联，先查输入法收到的内容是否进入系统剪贴板，区分候选栏、系统粘贴和手动取用。再测同文重复制、旧文晚到、复制后立即锁屏和撤权。只记录分类、写入次数、结果和耗时。若任一路径来源无法辨别、旧文覆盖或发生意外回传，保留原路径，停止扩大自动分发。更多步骤见[一加 15T 验证计划](2026-12-27-android-clipboard.md#一加-15t-与现有输入法的验证顺序)。
