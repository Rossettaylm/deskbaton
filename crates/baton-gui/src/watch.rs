//! 仅供显式启动的隔离开发面板使用。资源仍由 Tauri 原协议提供。
use std::borrow::Cow;
use std::sync::{Mutex, PoisonError, mpsc};
use std::time::Duration;

use baton_core::{Error, Result};
use serde::Deserialize;
use serde_json::{Value, json};
use tauri::utils::assets::{AssetKey, AssetsIter, CspHash};
use tauri::{Assets, WebviewWindow, Wry};

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Ui {
    #[serde(rename = "index.html")]
    html: String,
    #[serde(rename = "main.js")]
    js: String,
    #[serde(rename = "style.css")]
    style: String,
    #[serde(rename = "panel.css")]
    panel: String,
    #[serde(rename = "theme.css")]
    theme: String,
}

struct Preview {
    ui: Ui,
    revision: u64,
    script: u64,
}

static PREVIEW: Mutex<Option<Preview>> = Mutex::new(None);

impl Preview {
    fn asset(&self, name: &str) -> Option<String> {
        let v = self.revision;
        Some(match name {
            "/index.html" => self
                .ui
                .html
                .replace("style.css\"", &format!("style.css?v={v}\""))
                .replace("panel.css\"", &format!("panel.css?v={v}\""))
                .replace("main.js\"", &format!("main.js?v={}\"", self.script)),
            "/main.js" => format!(
                "{}\n;document.documentElement.dataset.preview='{}';",
                self.ui.js, self.script
            ),
            "/style.css" => self
                .ui
                .style
                .replace("theme.css", &format!("theme.css?v={v}")),
            "/theme.css" => self.ui.theme.clone(),
            "/panel.css" => format!("{}\n:root{{--preview:{v}}}", self.ui.panel),
            _ => return None,
        })
    }
}

pub struct LiveAssets(Box<dyn Assets<Wry>>);

impl LiveAssets {
    pub fn new(base: Box<dyn Assets<Wry>>) -> Self {
        Self(base)
    }
}

impl Assets<Wry> for LiveAssets {
    fn get(&self, key: &AssetKey) -> Option<Cow<'_, [u8]>> {
        let preview = PREVIEW.lock().unwrap_or_else(PoisonError::into_inner);
        if let Some(body) = preview.as_ref().and_then(|p| p.asset(key.as_ref())) {
            return Some(Cow::Owned(body.into_bytes()));
        }
        self.0.get(key)
    }

    fn iter(&self) -> Box<AssetsIter<'_>> {
        self.0.iter()
    }

    fn csp_hashes(&self, path: &AssetKey) -> Box<dyn Iterator<Item = CspHash<'_>> + '_> {
        self.0.csp_hashes(path)
    }
}

fn failure(e: impl std::fmt::Display) -> Error {
    Error::Config(format!("热更新失败：{e}"))
}

pub fn reload(window: &WebviewWindow) -> Result<Value> {
    let path = std::env::current_exe()
        .map_err(failure)?
        .with_file_name(format!("watch-{}.json", std::process::id()));
    let bytes = std::fs::read(&path).map_err(failure)?;
    std::fs::remove_file(path).map_err(failure)?;
    let ui: Ui = serde_json::from_slice(&bytes).map_err(failure)?;
    let (revision, script) = {
        let mut store = PREVIEW.lock().unwrap_or_else(PoisonError::into_inner);
        let revision = store.as_ref().map_or(1, |p| p.revision + 1);
        let script = store
            .as_ref()
            .filter(|p| p.ui.html == ui.html && p.ui.js == ui.js)
            .map_or(revision, |p| p.script);
        *store = Some(Preview {
            ui,
            revision,
            script,
        });
        (revision, script)
    };
    let css = revision != script;
    if css {
        window
            .eval(format!(
                r#"
            for (const link of document.querySelectorAll('link[rel="stylesheet"]')) {{
                const url = new URL(link.href);
                url.searchParams.set('v', '{revision}');
                link.href = url.href;
            }}
        "#
            ))
            .map_err(failure)?;
    } else {
        window.reload().map_err(failure)?;
    }
    let probe = format!(
        r#"
        document.documentElement.dataset.preview === '{script}' &&
        getComputedStyle(document.documentElement).getPropertyValue('--preview').trim() === '{revision}'
    "#
    );
    for _ in 0..40 {
        std::thread::sleep(Duration::from_millis(60));
        let (tx, rx) = mpsc::channel();
        window
            .eval_with_callback(&probe, move |value| {
                let _ = tx.send(value);
            })
            .map_err(failure)?;
        if rx
            .recv_timeout(Duration::from_millis(150))
            .is_ok_and(|s| s == "true")
        {
            return Ok(json!({"pid":std::process::id(), "revision":revision, "css":css}));
        }
    }
    Err(failure("页面未确认新资源，请检查 JS、HTML 和样式表"))
}
