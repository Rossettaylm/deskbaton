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
        const button = document.getElementById('tab-{id}');
        if (button.getAttribute('aria-selected') !== 'true') button.click();
        return !document.getElementById('pane-{id}').hidden
            && button.getAttribute('aria-selected') === 'true'
            && button.getBoundingClientRect().width > 0
            && getComputedStyle(button.parentElement).opacity === '1'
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
