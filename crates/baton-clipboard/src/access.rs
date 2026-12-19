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

// Snow Shot Mini 给截图附带文件列表。只认这组图片格式，不放行普通文件预览。
#[cfg(any(target_os = "windows", test))]
fn is_snow_shot(formats: &[String]) -> bool {
    const REQUIRED: &[&str] = &[
        "PNG",
        "CF_HDROP",
        "SnowShotScreenshotPlacement",
        "SnowShotScreenshotAppearance",
    ];
    REQUIRED
        .iter()
        .all(|name| formats.iter().any(|f| f == name))
        && formats.iter().all(|f| {
            REQUIRED.contains(&f.as_str())
                || matches!(f.as_str(), "CF_BITMAP" | "CF_DIB" | "CF_DIBV5")
        })
}

fn read_image(ctx: &ClipboardContext) -> Result<ClipboardRead> {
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
    Ok(ClipboardRead::Empty)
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
    if is_snow_shot(&formats) {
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
        if is_sensitive(&formats) {
            return Ok(ClipboardRead::Sensitive);
        }
        #[cfg(target_os = "windows")]
        if is_snow_shot(&formats) {
            return read_image(&ctx);
        }
        if has_files(&ctx, &formats) {
            return Ok(ClipboardRead::Sensitive);
        }
        if ctx.has(ContentFormat::Image)
            && let image @ ClipboardRead::Content(_) = read_image(&ctx)?
        {
            return Ok(image);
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

    #[test]
    fn snow_shot_requires_both_markers_and_only_image_companions() {
        let formats = [
            "PNG",
            "CF_DIB",
            "SnowShotScreenshotPlacement",
            "SnowShotScreenshotAppearance",
            "CF_HDROP",
            "CF_BITMAP",
            "CF_DIBV5",
        ]
        .map(str::to_owned);
        assert!(is_snow_shot(&formats));
        for missing in [
            "PNG",
            "SnowShotScreenshotPlacement",
            "SnowShotScreenshotAppearance",
        ] {
            let mut partial = formats.to_vec();
            partial.retain(|f| f != missing);
            assert!(!is_snow_shot(&partial));
        }
        for extra in [
            "Preferred DropEffect",
            "Shell IDList Array",
            "CF_UNICODETEXT",
            "ExcludeClipboardContentFromMonitorProcessing",
            "unknown",
        ] {
            let mut mixed = formats.to_vec();
            mixed.push(extra.into());
            assert!(!is_snow_shot(&mixed));
        }
    }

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
        use clipboard_rs::ClipboardContent as Item;
        // 单像素 PNG，与附带的文件内容无关。
        let png = vec![
            137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0, 0, 1, 0, 0, 0, 1,
            8, 2, 0, 0, 0, 144, 119, 83, 222, 0, 0, 0, 12, 73, 68, 65, 84, 120, 156, 99, 248, 207,
            192, 0, 0, 3, 1, 1, 0, 201, 254, 146, 239, 0, 0, 0, 0, 73, 69, 78, 68, 174, 66, 96,
            130,
        ];
        let mixed = || {
            vec![
                Item::Other("PNG".into(), png.clone()),
                Item::Files(vec![files[0].display().to_string()]),
            ]
        };
        reset.0.set(mixed()).unwrap();
        assert_eq!(access.read().unwrap(), ClipboardRead::Sensitive);
        assert!(file_selection().unwrap().is_some());
        let mut screenshot = mixed();
        screenshot.push(Item::Other("SnowShotScreenshotPlacement".into(), vec![1]));
        screenshot.push(Item::Other("SnowShotScreenshotAppearance".into(), vec![1]));
        reset.0.set(screenshot).unwrap();
        assert!(matches!(
            access.read().unwrap(),
            ClipboardRead::Content(ClipboardContent::ImagePng(_))
        ));
        assert!(file_selection().unwrap().is_none());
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
