//! v7 剪贴板元数据位于 Begin.format，只有 Data 带正文。
use baton_core::participant::Payload;
use baton_core::ports::ClipboardContent;
use baton_core::{Error, Result};
use serde::{Deserialize, Serialize};

pub const MAX_CLIPBOARD_BYTES: usize = 32 * 1024 * 1024;

#[derive(Clone, Copy, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
pub(crate) struct Version {
    pub epoch: u64,
    pub seq: u64,
}

#[derive(Debug, Serialize, Deserialize, PartialEq)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub(crate) enum Header {
    State {
        version: Version,
        offer: bool,
        base: Option<Version>,
    },
    Pull {
        version: Version,
        base: Version,
    },
    Data {
        version: Version,
        base: Version,
        mime: String,
    },
    Ack {
        version: Version,
        base: Version,
    },
}

impl Header {
    pub fn encode(&self, data: Vec<u8>) -> Result<Payload> {
        let format = serde_json::to_string(self).map_err(|e| Error::Clipboard(e.to_string()))?;
        Ok(Payload { format, data })
    }
    pub fn parse(p: &Payload) -> Result<Self> {
        if p.format.len() > 512 || p.data.len() > MAX_CLIPBOARD_BYTES {
            return Err(Error::Clipboard("剪贴板数据过大".into()));
        }
        let header: Self = serde_json::from_str(&p.format)
            .map_err(|_| Error::Clipboard("剪贴板标头无效".into()))?;
        if matches!(header, Self::Data { .. }) == p.data.is_empty() {
            return Err(Error::Clipboard("剪贴板正文无效".into()));
        }
        Ok(header)
    }
}
pub(crate) fn decode(mime: &str, data: Vec<u8>) -> Result<ClipboardContent> {
    match mime {
        "text/plain" => String::from_utf8(data)
            .map(ClipboardContent::Text)
            .map_err(|_| Error::Clipboard("无效的文本".into())),
        "image/png" => Ok(ClipboardContent::ImagePng(data)),
        _ => Err(Error::Clipboard("未知剪贴板格式".into())),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn v7_stable_metadata() {
        assert_eq!(baton_core::protocol::PROTOCOL_VERSION, 10);
        let v = Version { epoch: 1, seq: 2 };
        let h = Header::State {
            version: v,
            offer: true,
            base: None,
        };
        let p = h.encode(vec![]).unwrap();
        assert_eq!(
            p.format,
            r#"{"op":"state","version":{"epoch":1,"seq":2},"offer":true,"base":null}"#
        );
        assert_eq!(Header::parse(&p).unwrap(), h);
        for h in [
            Header::Pull {
                version: v,
                base: v,
            },
            Header::Ack {
                version: v,
                base: v,
            },
            Header::Data {
                version: v,
                base: v,
                mime: "text/plain".into(),
            },
        ] {
            let p = h
                .encode(if matches!(h, Header::Data { .. }) {
                    vec![1]
                } else {
                    vec![]
                })
                .unwrap();
            assert_eq!(Header::parse(&p).unwrap(), h);
        }
    }
}
