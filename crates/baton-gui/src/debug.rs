use std::path::PathBuf;
use std::sync::{Mutex, OnceLock, mpsc};
use std::time::{Duration, Instant};

use baton_agent::control::{self, Action, Server, Tab};
use baton_agent::lab::Monitor;
use baton_core::{Error, Result};
use serde_json::{Value, json};
use tauri::{AppHandle, Manager, WebviewWindow};

use crate::{AgentSlot, PANEL};

pub fn lab_mode() -> bool {
    static LAB: OnceLock<bool> = OnceLock::new();
    *LAB.get_or_init(|| std::env::args_os().nth(1).is_some_and(|arg| arg == "--lab"))
}

pub fn watch_ui() -> bool {
    cfg!(debug_assertions)
        && lab_mode()
        && std::env::args_os()
            .nth(2)
            .is_some_and(|arg| arg == "--watch-ui")
}

pub fn monitor() -> Option<Monitor> {
    static MONITOR: OnceLock<Monitor> = OnceLock::new();
    lab_mode().then(|| MONITOR.get_or_init(Monitor::default).clone())
}

pub fn data_dir() -> Result<PathBuf> {
    if lab_mode() {
        control::directory(true)
    } else {
        baton_core::config::data_dir()
    }
}

pub fn default_config_path() -> Result<PathBuf> {
    Ok(data_dir()?.join("config.toml"))
}

pub fn start(app: &AppHandle) -> Result<()> {
    if !lab_mode()
        && std::env::args_os()
            .nth(1)
            .is_none_or(|arg| arg != "--debug-control")
    {
        return Ok(());
    }
    let handle = app.clone();
    let server = Server::start(
        &control::directory(lab_mode())?,
        move |action| match action {
            Action::Show { tab } => {
                let window = panel(&handle)?;
                show(&handle, &window, tab)?;
                Ok(json!({"tab":tab, "visible":true}))
            }
            Action::Hide => {
                crate::hide_panel(&handle);
                Ok(json!({"visible":panel(&handle)?.is_visible().map_err(ui_error)?}))
            }
            Action::Test if lab_mode() => {
                let mut result = handle
                    .state::<AgentSlot>()
                    .with_agent(|a| a.debug(Action::Test))
                    .ok_or_else(|| ui_error("agent 不可用"))??;
                let test = quick_send(&handle);
                handle
                    .state::<crate::files::FilesUi>()
                    .lab_selection
                    .lock()
                    .unwrap_or_else(std::sync::PoisonError::into_inner)
                    .take();
                crate::hide_panel(&handle);
                test?;
                result["quick_send"] = json!(true);
                Ok(result)
            }
            #[cfg(debug_assertions)]
            Action::Reload { pid } if watch_ui() && pid == std::process::id() => {
                crate::watch::reload(&panel(&handle)?)
            }
            Action::Screenshot if lab_mode() => capture(&panel(&handle)?),
            Action::Quit if lab_mode() => {
                handle.exit(0);
                Ok(json!({"quitting": true}))
            }
            other => handle
                .state::<AgentSlot>()
                .with_agent(|agent| agent.debug(other))
                .ok_or(Error::Unsupported("agent 未启动"))?,
        },
    )?;
    app.manage(Mutex::new(Some(server)));
    Ok(())
}

pub fn stop(app: &AppHandle) {
    if let Some(server) = app.try_state::<Mutex<Option<Server>>>() {
        server
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .take();
    }
}

/// 使用隔离文件选择走实际 WebView 和命令，检查连续点击只送达一批。
fn quick_send(app: &AppHandle) -> Result<()> {
    static REVISION: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);
    let revision = REVISION.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let dir = tempfile::tempdir().map_err(ui_error)?;
    let name = format!("面板 联调-{revision}.bin");
    let path = dir.path().join(&name);
    std::fs::write(&path, b"DeskBaton").map_err(ui_error)?;
    *app.state::<crate::files::FilesUi>()
        .lab_selection
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner) = Some((revision, vec![path]));
    let window = panel(app)?;
    crate::hide_panel(app);
    show(app, &window, Tab::Handoff)?;
    let slot = app.state::<AgentSlot>();
    let files = slot
        .files
        .as_ref()
        .ok_or_else(|| ui_error("文件服务不可用"))?;
    let deadline = Instant::now() + Duration::from_secs(8);
    let mut clicked = false;
    while Instant::now() < deadline {
        if !clicked {
            let (tx, rx) = mpsc::channel();
            window
                .eval_with_callback(
                    r#"(() => {
              const btn = document.querySelector('#transfers .quick .primary');
              if (!btn || !btn.offsetWidth || !btn.textContent.includes('Lab-Peer')) return false;
              btn.click(); btn.click(); return true;
            })()"#,
                    move |v| {
                        let _ = tx.send(v);
                    },
                )
                .map_err(ui_error)?;
            clicked = rx
                .recv_timeout(Duration::from_secs(1))
                .is_ok_and(|v| v == "true");
        } else {
            let sessions = files.snapshot();
            let mut matching = sessions.iter().filter(|s| s.summary.names.contains(&name));
            if let Some(s) = matching.next()
                && matches!(
                    s.phase,
                    baton_core::files::Phase::Done {
                        received: 1,
                        failed: 0
                    }
                )
            {
                if matching.next().is_some() {
                    return Err(ui_error("重复发送"));
                }
                return Ok(());
            }
        }
        std::thread::sleep(Duration::from_millis(80));
    }
    let (tx, rx) = mpsc::channel();
    window
        .eval_with_callback(
            "['status','transfers'].map(id=>document.getElementById(id)?.innerText)",
            move |v| {
                let _ = tx.send(v);
            },
        )
        .map_err(ui_error)?;
    let detail = rx.recv_timeout(Duration::from_secs(1)).unwrap_or_default();
    Err(ui_error(format!(
        "快捷发送超时，点击 {clicked}，界面 {detail}，任务 {:?}",
        files.snapshot()
    )))
}

fn panel(app: &AppHandle) -> Result<WebviewWindow> {
    app.get_webview_window(PANEL)
        .ok_or(Error::Unsupported("面板未就绪"))
}

fn ui_error(err: impl std::fmt::Display) -> Error {
    Error::Config(format!("面板调试失败：{err}"))
}

fn show(app: &AppHandle, window: &WebviewWindow, tab: Tab) -> Result<()> {
    let id = match tab {
        Tab::Handoff => "handoff",
        Tab::Devices => "devices",
        Tab::Local => "local",
    };
    let script = format!(
        r#"(() => {{
        const panel = document.getElementById('panel');
        if (!panel?.classList.contains('reveal')) return false;
        const home = document.getElementById('home');
        const manage = document.getElementById('manage');
        const settings = '{id}' !== 'handoff';
        if (home.hidden !== settings) document.getElementById(settings ? 'gear' : 'back').click();
        if (settings && manage.open !== ('{id}' === 'devices')) manage.querySelector('summary').click();
        return home.hidden === settings
            && (!settings || manage.open === ('{id}' === 'devices'))
            && panel.getBoundingClientRect().width > 0
            && document.fonts.status === 'loaded'
            && !panel.getAnimations({{subtree:true}}).some(animation =>
                animation.animationName === 'rise' && animation.playState !== 'finished');
    }})()"#
    );
    let deadline = Instant::now() + Duration::from_secs(5);
    let mut stable = false;
    while Instant::now() < deadline {
        crate::show_panel(app);
        let (sender, result) = mpsc::channel();
        window
            .eval_with_callback(&script, move |value| {
                let _ = sender.send(value);
            })
            .map_err(ui_error)?;
        let ready = result
            .recv_timeout(Duration::from_secs(1))
            .is_ok_and(|value| value == "true")
            && window.is_visible().map_err(ui_error)?;
        if ready && stable {
            return Ok(());
        }
        stable = ready;
        std::thread::sleep(Duration::from_millis(100));
    }
    Err(Error::Timeout)
}

#[cfg(not(target_os = "windows"))]
fn capture(_: &WebviewWindow) -> Result<Value> {
    Err(Error::Unsupported("面板截图仅支持 Windows"))
}

#[cfg(target_os = "windows")]
fn capture(window: &WebviewWindow) -> Result<Value> {
    use webview2_com::CapturePreviewCompletedHandler;
    use webview2_com::Microsoft::Web::WebView2::Win32::COREWEBVIEW2_CAPTURE_PREVIEW_IMAGE_FORMAT_PNG;
    use windows::Win32::System::Com::{STGM_CREATE, STGM_SHARE_EXCLUSIVE, STGM_WRITE};
    use windows::Win32::UI::Shell::SHCreateStreamOnFileEx;
    use windows::core::HSTRING;

    if !window.is_visible().map_err(ui_error)? {
        return Err(Error::Unsupported("请先打开测试面板"));
    }
    let file = data_dir()?.join("panel.png");
    let path = HSTRING::from(file.as_os_str());
    let (sender, done) = mpsc::channel();
    window
        .with_webview(move |view| {
            let completed = sender.clone();
            let callback = CapturePreviewCompletedHandler::create(Box::new(move |result| {
                let _ = completed.send(result);
                Ok(())
            }));
            // SAFETY: 在 WebView 所在线程调用，路径在创建流时有效，WebView2 持有异步回调和输出流。
            let started = (|| unsafe {
                let stream = SHCreateStreamOnFileEx(
                    &path,
                    (STGM_CREATE | STGM_WRITE | STGM_SHARE_EXCLUSIVE).0,
                    0,
                    true,
                    None,
                )?;
                view.controller().CoreWebView2()?.CapturePreview(
                    COREWEBVIEW2_CAPTURE_PREVIEW_IMAGE_FORMAT_PNG,
                    &stream,
                    &callback,
                )
            })();
            if let Err(error) = started {
                let _ = sender.send(Err(error));
            }
        })
        .map_err(ui_error)?;
    done.recv_timeout(Duration::from_secs(6))
        .map_err(|_| Error::Timeout)?
        .map_err(ui_error)?;
    Ok(json!({"png":file}))
}
