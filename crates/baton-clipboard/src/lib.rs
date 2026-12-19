//! 系统剪贴板访问与实时同步。

mod access;
mod bridge;
mod sync;

pub use access::{SystemClipboard, file_selection};
pub use bridge::ClipboardBridge;
pub use sync::MAX_CLIPBOARD_BYTES;
