//! 全局热键。macOS / Windows 需要在主线程运行系统事件循环，热键事件才会被分发：
//! 无界面程序用 [`run_main_loop`]，面板由 Tauri 的事件循环分发，只需 [`register`]。

use baton_core::Result;
use baton_core::coordinator::HandoffControl;

pub use imp::{Hotkey, Registration, parse};

/// 在主线程注册热键，按下时请求交棒；返回值被丢弃时注销。
pub fn register(hotkey: Hotkey, handoffs: HandoffControl) -> Result<Registration> {
    imp::register(hotkey, handoffs)
}

/// 注册热键并在当前（主）线程运行事件循环。
pub fn run_main_loop(hotkey: Hotkey, handoffs: HandoffControl) -> Result<()> {
    let _registration = register(hotkey, handoffs)?;
    imp::platform_loop();
    Ok(())
}

#[cfg(any(target_os = "macos", target_os = "windows"))]
mod imp {
    use std::sync::{Arc, Mutex, Once, PoisonError, Weak};

    use baton_core::coordinator::HandoffControl;
    use baton_core::{Error, Result};
    use global_hotkey::hotkey::HotKey;
    use global_hotkey::{GlobalHotKeyEvent, GlobalHotKeyManager, HotKeyState};

    pub type Hotkey = HotKey;

    pub struct Registration {
        _binding: Arc<Binding>,
        _manager: GlobalHotKeyManager,
    }

    struct Binding {
        id: u32,
        request: Box<dyn Fn() + Send + Sync>,
    }

    // global-hotkey 只接受首次安装的回调。弱引用让注册释放后到达的事件失效。
    static ACTIVE: Mutex<Weak<Binding>> = Mutex::new(Weak::new());

    fn bind(id: u32, request: impl Fn() + Send + Sync + 'static) -> Arc<Binding> {
        let binding = Arc::new(Binding {
            id,
            request: Box::new(request),
        });
        *ACTIVE.lock().unwrap_or_else(PoisonError::into_inner) = Arc::downgrade(&binding);
        binding
    }

    fn dispatch(event: GlobalHotKeyEvent) {
        if event.state != HotKeyState::Pressed {
            return;
        }
        let active = ACTIVE
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .upgrade();
        if let Some(binding) = active.filter(|binding| binding.id == event.id) {
            (binding.request)();
        }
    }

    pub fn parse(text: &str) -> Result<Hotkey> {
        text.parse()
            .map_err(|e| Error::Config(format!("无法解析热键「{text}」：{e}")))
    }

    pub fn register(hotkey: Hotkey, handoffs: HandoffControl) -> Result<Registration> {
        static INSTALL: Once = Once::new();
        INSTALL.call_once(|| GlobalHotKeyEvent::set_event_handler(Some(dispatch)));
        let manager = GlobalHotKeyManager::new()
            .map_err(|e| Error::Input(format!("无法初始化全局热键：{e}")))?;
        manager
            .register(hotkey)
            .map_err(|e| Error::Input(format!("注册热键失败（可能已被其他程序占用）：{e}")))?;
        let binding = bind(hotkey.id(), move || {
            let _ = handoffs.request(None);
        });
        Ok(Registration {
            _binding: binding,
            _manager: manager,
        })
    }

    #[test]
    fn hotkey_tracks_cancel_rebind_and_restart() {
        use baton_core::state_file::LocalState;
        use std::sync::mpsc;

        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("state.toml");
        let original = "Ctrl+Alt+Space";
        let replacement = "Ctrl+Alt+B";
        let (tx, rx) = mpsc::channel();
        let listen = |text: &str, name: &'static str| {
            let tx = tx.clone();
            bind(parse(text).unwrap().id(), move || tx.send(name).unwrap())
        };
        let press = |text: &str| {
            dispatch(GlobalHotKeyEvent {
                id: parse(text).unwrap().id(),
                state: HotKeyState::Pressed,
            })
        };

        let first = listen(original, "first");
        press(original);
        drop(first);
        press(original);
        let resumed = listen(original, "cancel");
        press(original);
        drop(resumed);

        let saved = listen(replacement, "saved");
        LocalState::update(&path, |s| s.hotkey = Some(replacement.into())).unwrap();
        press(original);
        press(replacement);
        dispatch(GlobalHotKeyEvent {
            id: parse(replacement).unwrap().id(),
            state: HotKeyState::Released,
        });
        drop(saved);
        press(replacement);

        let state = LocalState::load(&path).unwrap();
        let _restarted = listen(state.hotkey(original), "restart");
        press(original);
        press(replacement);
        assert_eq!(
            rx.try_iter().collect::<Vec<_>>(),
            ["first", "cancel", "saved", "restart"]
        );
    }

    #[cfg(target_os = "macos")]
    pub fn platform_loop() {
        // SAFETY: 无参数；main 在主线程调用，满足 NSApplication 的线程要求。
        unsafe { baton_macos_sys::deskbaton_run_app_loop() };
    }

    #[cfg(target_os = "windows")]
    pub fn platform_loop() {
        use windows::Win32::UI::WindowsAndMessaging::{
            DispatchMessageW, GetMessageW, MSG, TranslateMessage,
        };
        let mut msg = MSG::default();
        // SAFETY: 标准消息循环，`msg` 是局部变量；热键窗口由 GlobalHotKeyManager 在本线程创建。
        unsafe {
            while GetMessageW(&mut msg, None, 0, 0).as_bool() {
                let _ = TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
        }
    }
}

#[cfg(not(any(target_os = "macos", target_os = "windows")))]
mod imp {
    use baton_core::Result;
    use baton_core::coordinator::HandoffControl;

    pub struct Hotkey;

    pub struct Registration;

    pub fn parse(_: &str) -> Result<Hotkey> {
        Ok(Hotkey)
    }

    pub fn register(_: Hotkey, _: HandoffControl) -> Result<Registration> {
        log::warn!("当前平台不支持全局热键，请使用 --stdin 触发交棒");
        Ok(Registration)
    }

    pub fn platform_loop() {
        loop {
            std::thread::park();
        }
    }
}
