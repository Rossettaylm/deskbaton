//! 面板进程内的 agent：热键、长连接与配对都在这里启动，退出时等协调器结束再退出进程。

use std::cell::RefCell;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, PoisonError};

use crate::debug::default_config_path;
use baton_agent::{Agent, Options, data_dir_of, hotkey, load_config};
use baton_core::config::DisplayMode;
use baton_core::coordinator::{HandoffProgress, Phase};
use baton_core::ids::{DeviceId, InputCode};
use baton_core::ports::Notifier;
use baton_core::state::AgentState;
use baton_core::state_file::LocalState;
use baton_core::{Error, Result};
use baton_files::{FileObserver, FileService};
use baton_net::{LinkObserver, TcpPeerLink};
use tauri::{AppHandle, Emitter, Manager};

use crate::notify;
use crate::{PANEL, show_panel};

thread_local! {
    /// 热键注册须留在主线程（Windows 上它持有本线程创建的窗口）。
    static HOTKEY: RefCell<Option<hotkey::Registration>> = const { RefCell::new(None) };
}

pub struct AgentSlot {
    agent: Mutex<Option<Agent>>,
    /// 与 `agent` 分开持有：链路回调观察者时不能再去拿 `agent` 的锁。
    pub link: Option<Arc<TcpPeerLink>>,
    /// 同上，文件会话的回调也不能拿 `agent` 的锁。
    pub files: Option<Arc<FileService>>,
    /// `display.mode = "none"`：本机有自己的显示器，始终可见。
    own_display: bool,
    pub name: Option<String>,
    pub hotkey: Option<String>,
    /// agent 启动失败的原因；面板照常可用。
    pub error: Option<String>,
    exiting: Arc<AtomicBool>,
    notify: Arc<AtomicBool>,
}

impl AgentSlot {
    /// 在主线程调用。
    pub fn start(app: &AppHandle) -> Self {
        let exiting = Arc::new(AtomicBool::new(false));
        let notify = Arc::new(AtomicBool::new(true));
        match try_start(app, &exiting, Arc::clone(&notify)) {
            Ok(agent) => Self {
                link: Some(Arc::clone(agent.link())),
                files: Some(Arc::clone(agent.files())),
                own_display: agent.display_mode() == DisplayMode::None,
                name: Some(agent.me().0.clone()),
                hotkey: Some(agent.hotkey().to_owned()),
                agent: Mutex::new(Some(agent)),
                error: None,
                exiting,
                notify,
            },
            Err(e) => {
                log::error!("agent 启动失败：{e}");
                Self {
                    agent: Mutex::new(None),
                    link: None,
                    files: None,
                    own_display: false,
                    name: None,
                    hotkey: None,
                    error: Some(format!("未能启动：{e}")),
                    exiting,
                    notify,
                }
            }
        }
    }

    pub(crate) fn with_agent<T>(&self, f: impl FnOnce(&Agent) -> T) -> Option<T> {
        self.agent
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .as_ref()
            .map(f)
    }

    pub(crate) fn with_agent_mut<T>(&self, f: impl FnOnce(&mut Agent) -> T) -> Option<T> {
        self.agent
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .as_mut()
            .map(f)
    }

    pub(crate) fn notify(&self) -> bool {
        self.notify.load(Ordering::SeqCst)
    }

    /// 本机此刻在显示：持棒，或有自己的显示器。不拿 `agent` 的锁。
    pub(crate) fn visible(&self) -> bool {
        self.own_display
            || self
                .link
                .as_ref()
                .is_some_and(|l| l.local_state() == AgentState::Holding)
    }

    pub(crate) fn set_notify(&self, on: bool) {
        self.notify.store(on, Ordering::SeqCst);
    }

    pub(crate) fn set_clipboard_sync(&self, on: bool) {
        self.with_agent(|a| a.set_clipboard_sync(on));
    }

    pub(crate) fn clipboard_pending(&self) -> Vec<(String, usize)> {
        self.with_agent(Agent::clipboard_pending)
            .unwrap_or_default()
    }

    pub(crate) fn register_hotkey(&self, text: &str) -> Result<hotkey::Registration> {
        if crate::debug::lab_mode() {
            return Err(Error::Unsupported("测试实例不注册系统热键"));
        }
        let parsed = hotkey::parse(text)?;
        let handoffs = self
            .with_agent(Agent::handoffs)
            .ok_or_else(|| Error::Config("未能启动".into()))?;
        hotkey::register(parsed, handoffs)
    }

    pub(crate) fn resume_hotkey(&self) -> Result<()> {
        let Some(text) = self.with_agent(|a| a.hotkey().to_owned()) else {
            return Ok(());
        };
        let registration = self.register_hotkey(&text)?;
        HOTKEY.with(|h| *h.borrow_mut() = Some(registration));
        Ok(())
    }

    pub fn local_input_code(&self) -> Option<InputCode> {
        self.with_agent(Agent::local_input_code).flatten()
    }

    pub fn input_code_configured(&self) -> bool {
        self.with_agent(Agent::input_code_configured)
            .unwrap_or(false)
    }

    pub fn relearn_input(&self) -> Result<()> {
        self.with_agent(Agent::relearn_input)
            .unwrap_or_else(|| Err(Error::Config("未能启动".into())))
    }

    /// 进程退出前调用：等协调器结束，保证保持唤醒已释放。
    pub fn shutdown(&self) {
        self.exiting.store(true, Ordering::SeqCst);
        HOTKEY.with(|h| h.borrow_mut().take());
        let agent = self
            .agent
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .take();
        if let Some(mut agent) = agent {
            agent.shutdown();
        }
    }
}

pub(crate) fn drop_hotkey() {
    HOTKEY.with(|h| h.borrow_mut().take());
}

pub(crate) fn take_hotkey(registration: hotkey::Registration) {
    HOTKEY.with(|h| *h.borrow_mut() = Some(registration));
}

fn try_start(app: &AppHandle, exiting: &Arc<AtomicBool>, notify: Arc<AtomicBool>) -> Result<Agent> {
    let path = default_config_path()?;
    let config = load_config(&path, true)?;
    let local = LocalState::load(&data_dir_of(&path).join("state.toml")).unwrap_or_default();
    notify.store(!crate::debug::lab_mode() && local.notify, Ordering::SeqCst);
    let combo = local.hotkey(&config.hotkey);
    let hotkey = hotkey::parse(combo)?;
    let on_stopped = {
        let app = app.clone();
        let exiting = Arc::clone(exiting);
        Box::new(move || {
            if !exiting.load(Ordering::SeqCst) {
                app.exit(0);
            }
        })
    };
    let options = Options {
        config,
        data_dir: data_dir_of(&path),
        notifier: Box::new(PanelNotifier {
            app: app.clone(),
            os: Arc::clone(&notify),
        }),
        observer: Some(Arc::new(PanelObserver {
            app: app.clone(),
            shown_session: AtomicU64::new(0),
        })),
        file_observer: Some(Arc::new(PanelFiles {
            app: app.clone(),
            os: notify,
        })),
        on_stopped,
    };
    if let Some(monitor) = crate::debug::monitor() {
        return baton_agent::lab::start(options, monitor);
    }
    let agent = Agent::start(options)?;
    match hotkey::register(hotkey, agent.handoffs()) {
        Ok(registration) => HOTKEY.with(|h| *h.borrow_mut() = Some(registration)),
        Err(e) => {
            log::warn!("{e}");
            notice(app, &e.to_string());
        }
    }
    Ok(agent)
}

fn notice(app: &AppHandle, message: &str) {
    let _ = app.emit_to(PANEL, "notice", message);
}

struct PanelNotifier {
    app: AppHandle,
    os: Arc<AtomicBool>,
}

impl Notifier for PanelNotifier {
    fn handoff_changed(&self, progress: &HandoffProgress) {
        let _ = self.app.emit_to(PANEL, "handoff-changed", progress);
        if progress.phase == Phase::Completed {
            let app = self.app.clone();
            let _ = self.app.run_on_main_thread(move || crate::hide_panel(&app));
        } else if let Some(message) = &progress.message
            && self.os.load(Ordering::SeqCst)
            && !self
                .app
                .get_webview_window(PANEL)
                .is_some_and(|w| w.is_visible().unwrap_or(false))
        {
            notify::show(message);
        }
    }

    fn notify(&self, message: &str) {
        log::info!("{message}");
        notice(&self.app, message);
        if self.os.load(Ordering::SeqCst) {
            notify::show(message);
        }
    }
}

struct PanelObserver {
    app: AppHandle,
    /// 已为之弹出过面板的最新配对会话；会话编号递增。
    shown_session: AtomicU64,
}

impl LinkObserver for PanelObserver {
    fn installing_update(&self) -> bool {
        self.app
            .try_state::<crate::update::UpdateSlot>()
            .is_some_and(|slot| slot.status().kind == crate::update::UpdateKind::Installing)
    }

    fn phone_changed(&self) {
        let _ = self.app.emit_to(PANEL, "phone-changed", ());
        let Some(slot) = self.app.try_state::<AgentSlot>() else {
            return;
        };
        if let Some(request) = slot.link.as_ref().and_then(|link| link.phone().pending)
            && self.shown_session.fetch_max(request.id, Ordering::SeqCst) < request.id
        {
            let app = self.app.clone();
            let _ = self.app.run_on_main_thread(move || show_panel(&app));
        }
    }

    fn status_changed(&self) {
        let _ = self.app.emit_to(PANEL, "peer-status-changed", ());
    }

    fn changed(&self) {
        let _ = self.app.emit_to(PANEL, "devices-changed", ());
        let Some(slot) = self.app.try_state::<AgentSlot>() else {
            return;
        };
        let newest = slot.link.as_ref().and_then(|link| {
            link.snapshot()
                .sessions
                .iter()
                .filter(|s| s.awaiting_me)
                .map(|s| s.id)
                .max()
        });
        if let Some(id) = newest
            && self.shown_session.fetch_max(id, Ordering::SeqCst) < id
        {
            let app = self.app.clone();
            let _ = self.app.run_on_main_thread(move || show_panel(&app));
        }
    }

    fn notice(&self, message: &str) {
        notice(&self.app, message);
    }
}

/// 弹出面板并定位到文件卡片。
pub(crate) fn focus_files(app: &AppHandle) {
    let _ = app.emit_to(PANEL, "files-focus", ());
    let handle = app.clone();
    let _ = app.run_on_main_thread(move || show_panel(&handle));
}

struct PanelFiles {
    app: AppHandle,
    os: Arc<AtomicBool>,
}

impl PanelFiles {
    fn should_notify(&self) -> bool {
        self.os.load(Ordering::SeqCst)
            && !self
                .app
                .get_webview_window(PANEL)
                .is_some_and(|window| window.is_visible().unwrap_or(false))
    }
    fn visible(&self) -> bool {
        self.app
            .try_state::<AgentSlot>()
            .is_some_and(|slot| slot.visible())
    }
}

impl FileObserver for PanelFiles {
    fn changed(&self) {
        let app = self.app.clone();
        let _ = self.app.run_on_main_thread(move || {
            let Some(slot) = app.try_state::<AgentSlot>() else {
                return;
            };
            let Some(files) = &slot.files else { return };
            let active = files
                .snapshot()
                .iter()
                .filter(|s| s.phase.is_active())
                .count();
            let title = if crate::debug::lab_mode() {
                "DeskBaton 测试"
            } else {
                "DeskBaton"
            };
            if let Some(tray) = app.tray_by_id("main") {
                let tip = if active == 0 {
                    title.to_owned()
                } else {
                    format!("{title} · {active} 项文件传输")
                };
                let _ = tray.set_tooltip(Some(tip));
            }
        });
        let _ = self.app.emit_to(PANEL, "files-changed", ());
    }

    fn offered(&self, from: &DeviceId) {
        if self.should_notify() {
            let action = if self.visible() {
                "请在面板中确认"
            } else {
                "切过去后在面板中确认"
            };
            notify::show(&format!("{} 想发给你一些文件，{action}", from.0));
        }
    }

    fn delivered(&self, to: &DeviceId, files: u32) {
        if self.should_notify() {
            notify::show(&format!("已送达 {} · {files} 个文件", to.0));
        }
    }

    fn received(&self, from: &DeviceId, files: u32, location: Option<&Path>) {
        let message = format!("已收到来自 {} 的 {files} 个文件", from.0);
        log::info!("{message}");
        if self.should_notify() {
            match location {
                Some(path) => notify::show_reveal(&message, path),
                None => notify::show(&message),
            }
        }
        let _ = self.app.emit_to(PANEL, "files-changed", ());
    }
}
