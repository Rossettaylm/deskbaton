//! 锁住安装器规格要求的 Tauri bundle 字段。

#[cfg(test)]
mod tests {
    #[test]
    fn bundle_matches_installer_spec() {
        let raw = include_str!("../tauri.conf.json");
        let v: serde_json::Value = serde_json::from_str(raw).unwrap();
        assert_eq!(v["productName"], "DeskBaton");
        assert_eq!(v["identifier"], "io.github.rossettaylm.deskbaton.panel");
        assert_eq!(v["bundle"]["active"], true);
        let targets = v["bundle"]["targets"].as_array().unwrap();
        assert!(targets.iter().any(|t| t == "dmg"));
        assert!(targets.iter().any(|t| t == "nsis"));
        assert_eq!(targets.len(), 2);
        assert_eq!(v["bundle"]["windows"]["nsis"]["installMode"], "currentUser");
        assert_eq!(
            v["bundle"]["windows"]["nsis"]["installerHooks"],
            "windows/hooks.nsh"
        );
        let bins = v["bundle"]["externalBin"].as_array().unwrap();
        assert!(bins.iter().any(|b| b == "binaries/deskbaton-sleep-helper"));
        let plist = "io.github.rossettaylm.deskbaton.sleep.plist";
        let dest = format!("Library/LaunchDaemons/{plist}");
        let source = format!("macos/LaunchDaemons/{plist}");
        assert_eq!(v["bundle"]["macOS"]["files"][dest], source);
        assert!(
            std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
                .join(source)
                .is_file()
        );
        assert_eq!(
            v["bundle"]["macOS"]["signingIdentity"], "-",
            "Apple Silicon 上 linker-signed 半截签名会被 Gatekeeper 报已损坏"
        );
        assert_eq!(v["bundle"]["createUpdaterArtifacts"], false);
        let endpoints = v["plugins"]["updater"]["endpoints"].as_array().unwrap();
        assert!(
            endpoints.iter().any(|e| e.as_str()
                == Some(
                    "https://github.com/Rossettaylm/deskbaton/releases/latest/download/latest.json"
                )),
            "更新清单走 GitHub latest.json"
        );
        let pubkey = v["plugins"]["updater"]["pubkey"].as_str().unwrap_or("");
        assert!(!pubkey.is_empty(), "更新器公钥必须写入 tauri.conf.json");
    }

    #[test]
    fn nsis_hooks_write_current_user_run_key() {
        let hooks = include_str!("../windows/hooks.nsh");
        assert!(hooks.contains("NSIS_HOOK_POSTINSTALL"));
        assert!(hooks.contains("NSIS_HOOK_PREUNINSTALL"));
        assert!(hooks.contains("Software\\Microsoft\\Windows\\CurrentVersion\\Run"));
        assert!(hooks.contains("DeskBaton"));
        assert!(
            hooks.contains("$INSTDIR\\deskbaton-gui.exe"),
            "Tauri 按 Cargo 二进制名命名安装后的 exe，不随 productName"
        );
        assert!(hooks.contains("WriteRegStr HKCU"));
        assert!(hooks.contains("DeleteRegValue HKCU"));
    }

    #[test]
    fn nsis_hooks_add_and_remove_send_to_shortcut() {
        let hooks = include_str!("../windows/hooks.nsh");
        let lnk = "$APPDATA\\Microsoft\\Windows\\SendTo\\DeskBaton.lnk";
        let (install, uninstall) = hooks.split_once("NSIS_HOOK_PREUNINSTALL").unwrap();
        assert!(install.contains(&format!("CreateShortCut \"{lnk}\"")));
        assert!(
            install.contains(&format!("\"{}\"", crate::files::SEND_FLAG)),
            "「发送到」把选中的路径追加在 --send 之后"
        );
        assert!(uninstall.contains(&format!("Delete \"{lnk}\"")));
    }

    #[test]
    fn macos_info_plist_declares_send_service() {
        let plist = include_str!("../Info.plist");
        assert!(plist.contains("<key>NSServices</key>"));
        assert!(
            plist.contains("<string>sendFiles</string>"),
            "NSMessage 须与 send_service.m 的选择器 sendFiles:userData:error: 一致"
        );
        assert!(plist.contains("public.item"));
        let native = include_str!("../../baton-macos-sys/native/send_service.m");
        assert!(native.contains("- (void)sendFiles:(NSPasteboard *)pboard"));
    }

    #[test]
    fn only_release_tags_require_checks_before_packaging() {
        let ci = include_str!("../../../.github/workflows/ci.yml");
        let pack = include_str!("../../../.github/workflows/pack.yml");
        assert!(ci.contains("branches: [main]"));
        assert!(ci.contains("workflow_call:"));
        assert!(ci.contains("github.ref_type == 'tag'"));
        assert!(ci.contains("github.event_name == 'pull_request'"));
        assert!(ci.contains("inputs.scope == 'full'"));
        assert!(ci.contains(r#"|| '["windows-latest"]'"#));
        assert!(!pack.contains("branches:"));
        assert!(pack.contains("uses: ./.github/workflows/ci.yml"));
        assert!(pack.contains("needs: check"));
        assert!(pack.contains("github.event_name == 'push' && needs.check.result == 'success'"));
        assert!(pack.contains(
            "github.event_name == 'workflow_dispatch' && needs.release.result == 'skipped'"
        ));
        assert!(pack.contains("inputs.platform == 'windows'"));
        assert!(pack.contains("inputs.platform == 'macos'"));
    }

    #[test]
    fn pack_workflow_builds_named_installers() {
        let yml = include_str!("../../../.github/workflows/pack.yml");
        assert!(yml.contains("workflow_dispatch"));
        assert!(yml.contains("macos-latest"));
        assert!(yml.contains("windows-latest"));
        assert!(!yml.contains("\n  pull_request:"), "PR 不打安装包");
        assert!(yml.contains("tags:"));
        assert!(yml.contains("TAURI_SIGNING_PRIVATE_KEY"));
        assert!(yml.contains("createUpdaterArtifacts"));
        assert!(yml.contains("includeUpdaterJson"));
        assert!(yml.contains("updaterJsonPreferNsis"));
        assert!(yml.contains("contents: write"));
        assert!(
            yml.contains("steps.ver.outputs.version") && yml.contains("macos-aarch64.dmg"),
            "安装包文件名随 workspace 版本"
        );
        assert!(yml.contains("windows-x64-setup.exe"));
        assert!(
            !yml.contains("DeskBaton-0.0.1-macos-aarch64.dmg"),
            "不得写死 0.0.1 文件名"
        );
        assert!(yml.contains("tauri-apps/tauri-action"));
        assert!(yml.contains("binaries/deskbaton-aarch64-apple-darwin"));
        assert!(yml.contains("binaries/deskbaton-x86_64-pc-windows-msvc.exe"));
        assert!(yml.contains("crates/baton-gui"));
        assert!(yml.contains("scripts/check-sleep-helper.sh"));
        assert!(
            yml.contains("target/release/bundle/dmg") && yml.contains("|| true"),
            "产物在 workspace target 下；find 缺目录时不能让 pipefail 失败"
        );
        assert!(
            yml.contains("UPDATER_BUNDLES:") && yml.contains("dmg,app"),
            "tag 时 Mac 必须打 app，否则没有 .app.tar.gz，latest.json 缺 darwin-aarch64"
        );
        assert!(yml.contains("env.UPDATER_BUNDLES"));
        assert!(
            yml.contains(".app.tar.gz.sig") && yml.contains("tag 构建缺少更新器签名"),
            "缺签名时 tag job 必须失败，不能静默跳过 latest.json"
        );
        assert!(
            yml.contains("needs: release") && yml.contains("releaseId:"),
            "tag 的两个打包 job 不得各自创建 Release，须先建好再只上传"
        );
        assert!(
            yml.contains("scripts/smoke-windows.ps1")
                && yml
                    .contains("runner.os == 'Windows' && github.event_name == 'workflow_dispatch'"),
            "手动 Windows 构建必须跑安装冒烟测试"
        );
        let smoke = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../scripts/smoke-windows.ps1");
        assert!(smoke.is_file(), "{}", smoke.display());
    }

    fn pref_container_tag(html: &str, id: &str) -> &'static str {
        let pos = html
            .find(&format!("id=\"{id}\""))
            .unwrap_or_else(|| panic!("missing #{id}"));
        let before = &html[..pos];
        let pref = before
            .rfind("class=\"pref\"")
            .unwrap_or_else(|| panic!("#{id} not in .pref"));
        let tag_start = before[..pref]
            .rfind('<')
            .unwrap_or_else(|| panic!("#{id} .pref has no tag"));
        let tag = before[tag_start + 1..]
            .split(|c: char| c.is_whitespace() || c == '>')
            .next()
            .unwrap_or("");
        match tag {
            "label" => "label",
            "div" => "div",
            other => panic!("#{id} .pref is <{other}>"),
        }
    }

    #[test]
    fn pref_update_uses_action_button_not_hotkey() {
        let html = include_str!("../ui/index.html");
        let css = include_str!("../ui/style.css");
        let js = include_str!("../ui/main.js");
        assert!(
            html.contains("class=\"btn\" id=\"pref-update\""),
            "版本行用动作按钮 .btn"
        );
        assert!(
            !html.contains("class=\"hotkey\" id=\"pref-update\""),
            "检查更新不得套热键凹槽"
        );
        assert!(
            css.contains(".pref .btn")
                && !css.contains(".pref .hotkey,")
                && !css.contains(", .pref .btn"),
            ".btn 不得与名称输入、热键共用凹槽选择器"
        );
        assert!(
            js.contains("class: \"btn primary\"") && js.contains("class: \"btn ghost\""),
            "设备页同意 / 移除走同一套 .btn"
        );
    }

    #[test]
    fn check_update_shows_progress_and_keeps_notice() {
        let js = include_str!("../ui/main.js");
        assert!(
            js.contains("正在检查更新…"),
            "手动检查必须立刻出「正在检查更新…」，不能干等网络"
        );
        assert!(
            js.contains("keep: true"),
            "更新底栏要带 keep，避免 refresh 清掉"
        );
        assert!(
            js.contains("检查失败"),
            "检查失败底栏也要 keep，不能被 refresh 清掉"
        );
        assert!(
            js.contains("!state.notice.keep"),
            "refresh 成功读显示器时不得清掉 keep 的更新提示"
        );
        assert!(
            js.contains("if (state.update.checking) return"),
            "正在检查时再点忽略"
        );
        assert!(
            js.contains("e.message") && js.contains("check_update"),
            "invoke 失败不能把 [object Object] 写到 底栏"
        );
        assert!(
            js.contains("NOTICE_TTL_MS = 3000") && js.contains("updateNoticeTtl"),
            "已是最新 / 检查失败约 3 秒后消失，不能一直占着底栏"
        );
        assert!(
            js.contains("state.update.kind === \"idle\"") && !js.contains("u.supported"),
            "检查更新不按安装版隐藏，已是最新只看槽位"
        );
        let html = include_str!("../ui/index.html");
        assert!(
            html.contains("id=\"pref-update-row\"")
                && !html.contains("id=\"pref-update-row\" hidden"),
            "版本行默认就显示"
        );
    }

    #[test]
    fn pref_buttons_are_not_wrapped_in_labels() {
        let html = include_str!("../ui/index.html");
        assert_eq!(pref_container_tag(html, "pref-hotkey"), "div");
        assert_eq!(pref_container_tag(html, "pref-update"), "div");
        assert_eq!(pref_container_tag(html, "pref-name"), "label");
        assert_eq!(pref_container_tag(html, "pref-autostart"), "label");
        assert_eq!(pref_container_tag(html, "pref-notify"), "label");
        assert_eq!(pref_container_tag(html, "pref-clipboard"), "label");
        assert_eq!(pref_container_tag(html, "pref-auto-accept"), "label");
        assert_eq!(pref_container_tag(html, "pref-receive-dir"), "div");
    }
}
