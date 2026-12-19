use baton_core::ports::{ClipboardAccess, ClipboardContent, ClipboardRead};
use baton_core::{Error, Result};
use clipboard_rs::ContentFormat;
use clipboard_rs::common::RustImage;
use clipboard_rs::{Clipboard, ClipboardContext, RustImageData};
use std::path::PathBuf;

const SENSITIVE_FORMATS: &[&str] = &[
    "org.nspasteboard.ConcealedType",
    "ExcludeClipboardContentFromMonitorProcessing",
];

/// 本机系统剪贴板。每次读写新建上下文，不跨线程长期持有。
pub struct SystemClipboard;

impl SystemClipboard {
    pub fn new() -> Self {
        Self
    }
}

impl Default for SystemClipboard {
    fn default() -> Self {
        Self::new()
    }
}

fn open() -> Result<ClipboardContext> {
    ClipboardContext::new().map_err(|e| Error::Clipboard(e.to_string()))
}

fn is_sensitive(formats: &[String]) -> bool {
    formats.iter().any(|found| {
        SENSITIVE_FORMATS
            .iter()
            .any(|known| found.eq_ignore_ascii_case(known))
    })
}

fn has_files(ctx: &ClipboardContext, formats: &[String]) -> bool {
    ctx.has(ContentFormat::Files)
        || formats.iter().any(|s| {
            matches!(
                s.as_str(),
                "public.file-url"
                    | "NSFilenamesPboardType"
                    | "CF_HDROP"
                    | "FileGroupDescriptorW"
                    | "FileGroupDescriptor"
                    | "Shell IDList Array"
                    | "com.apple.filepromise"
            )
        })
}

/// 只在面板主动打开和用户提交时获取路径，不用文本或图片推断文件。
pub fn file_selection() -> Result<Option<(u64, Vec<PathBuf>)>> {
    let access = SystemClipboard;
    let Some(id) = access.revision() else {
        return Ok(None);
    };
    let ctx = open()?;
    let formats = ctx
        .available_formats()
        .map_err(|e| Error::Clipboard(e.to_string()))?;
    if formats.is_empty() || is_sensitive(&formats) || !ctx.has(ContentFormat::Files) {
        return Ok(None);
    }
    #[cfg(target_os = "windows")]
    if formats
        .iter()
        .any(|s| s.eq_ignore_ascii_case("Preferred DropEffect"))
    {
        let bytes = ctx
            .get_buffer("Preferred DropEffect")
            .map_err(|e| Error::Clipboard(e.to_string()))?;
        if bytes.first().is_none_or(|bits| bits & 3 != 1) {
            return Ok(None);
        }
    }
    let paths: Vec<_> = ctx
        .get_files()
        .map_err(|e| Error::Clipboard(e.to_string()))?
        .into_iter()
        .map(PathBuf::from)
        .collect();
    if paths.is_empty()
        || paths.iter().any(|p| {
            !p.is_absolute()
                || p.file_name().is_none()
                || p.to_string_lossy().starts_with(r"\")
                || p.is_symlink()
                || !(p.is_file() || p.is_dir())
        })
        || access.revision() != Some(id)
    {
        return Ok(None);
    }
    Ok(Some((id, paths)))
}

impl ClipboardAccess for SystemClipboard {
    #[cfg(target_os = "macos")]
    fn revision(&self) -> Option<u64> {
        // SAFETY: 只读取系统粘贴板的变更计数。
        Some(unsafe { baton_macos_sys::deskbaton_clipboard_revision() })
    }
    #[cfg(target_os = "windows")]
    fn revision(&self) -> Option<u64> {
        // SAFETY: 读取当前窗口站的剪贴板序号，不持有指针。
        Some(unsafe { windows::Win32::System::DataExchange::GetClipboardSequenceNumber() }.into())
    }

    fn read(&self) -> Result<ClipboardRead> {
        let ctx = open()?;
        let formats = ctx
            .available_formats()
            .map_err(|e| Error::Clipboard(e.to_string()))?;
        #[cfg(target_os = "windows")]
        if formats.is_empty()
            && [
                ContentFormat::Text,
                ContentFormat::Files,
                ContentFormat::Image,
            ]
            .into_iter()
            .any(|format| ctx.has(format))
        {
            return Err(Error::Clipboard("暂时无法枚举剪贴板格式".into()));
        }
        if is_sensitive(&formats) || has_files(&ctx, &formats) {
            return Ok(ClipboardRead::Sensitive);
        }
        if ctx.has(ContentFormat::Image) {
            let image = ctx
                .get_image()
                .map_err(|e| Error::Clipboard(e.to_string()))?;
            if image.is_empty() {
                return Err(Error::Clipboard("剪贴板图片尚不可读".into()));
            }
            let png = image
                .to_png()
                .map_err(|e| Error::Clipboard(e.to_string()))?;
            let bytes = png.get_bytes().to_vec();
            if !bytes.is_empty() {
                return Ok(ClipboardRead::Content(ClipboardContent::ImagePng(bytes)));
            }
        }
        if ctx.has(ContentFormat::Text) {
            let text = ctx
                .get_text()
                .map_err(|e| Error::Clipboard(e.to_string()))?;
            let text = text.trim_end_matches('\0').to_owned();
            if !text.is_empty() {
                return Ok(ClipboardRead::Content(ClipboardContent::Text(text)));
            }
        }
        Ok(ClipboardRead::Empty)
    }

    fn write(&self, content: &ClipboardContent) -> Result<()> {
        self.write_at(content, self.revision())
    }

    fn write_at(&self, content: &ClipboardContent, expected: Option<u64>) -> Result<()> {
        let unchanged = || {
            if self.revision() == expected {
                Ok(())
            } else {
                Err(Error::Clipboard("本机已有新复制".into()))
            }
        };
        let ctx = open()?;
        match content {
            ClipboardContent::Text(text) => {
                let text = text.clone();
                unchanged()?;
                ctx.set_text(text)
                    .map_err(|e| Error::Clipboard(e.to_string()))
            }
            ClipboardContent::ImagePng(bytes) => {
                let image = RustImageData::from_bytes(bytes)
                    .map_err(|e| Error::Clipboard(e.to_string()))?;
                unchanged()?;
                ctx.set_image(image)
                    .map_err(|e| Error::Clipboard(e.to_string()))
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(target_os = "windows")]
    #[test]
    #[ignore = "仅限 Windows 非交互 Session 0 的空剪贴板"]
    fn isolated_windows_clipboard() {
        let mut session = u32::MAX;
        // SAFETY: 第二个参数是可写的会话编号，进程为本测试自身。
        unsafe {
            windows::Win32::System::RemoteDesktop::ProcessIdToSessionId(
                std::process::id(),
                &mut session,
            )
        }
        .unwrap();
        assert_eq!(session, 0, "拒绝改动用户桌面的剪贴板");
        let ctx = open().unwrap();
        assert!(ctx.available_formats().unwrap().is_empty());
        struct Reset(ClipboardContext);
        impl Drop for Reset {
            fn drop(&mut self) {
                let _ = self.0.clear();
            }
        }
        let reset = Reset(ctx);
        let access = SystemClipboard;
        for text in ["中文 A", "中文 B", "中文 A", "中文 A"] {
            let before = access.revision();
            let content = ClipboardContent::Text(text.into());
            access.write(&content).unwrap();
            assert_ne!(access.revision(), before);
            assert_eq!(access.read().unwrap(), ClipboardRead::Content(content));
            assert!(file_selection().unwrap().is_none());
        }
        reset
            .0
            .set_files(vec![std::env::current_exe().unwrap().display().to_string()])
            .unwrap();
        assert_eq!(access.read().unwrap(), ClipboardRead::Sensitive);
        let (id, files) = file_selection().unwrap().unwrap();
        assert_eq!(Some(id), access.revision());
        assert_eq!(files, [std::env::current_exe().unwrap()]);
        reset
            .0
            .set_buffer(
                "ExcludeClipboardContentFromMonitorProcessing",
                vec![1, 0, 0, 0],
            )
            .unwrap();
        assert_eq!(access.read().unwrap(), ClipboardRead::Sensitive);
        assert!(file_selection().unwrap().is_none());
    }

    #[test]
    fn recognizes_sensitive_type_names() {
        assert!(is_sensitive(&["org.nspasteboard.ConcealedType".into()]));
        assert!(is_sensitive(&[
            "ExcludeClipboardContentFromMonitorProcessing".into()
        ]));
        assert!(is_sensitive(&[
            "public.utf8-plain-text".into(),
            "excludeclipboardcontentfrommonitorprocessing".into(),
        ]));
        assert!(!is_sensitive(&["public.utf8-plain-text".into()]));
    }
}
