//! 局域网互联：mDNS 发现、配对、TLS 传输、带通道号的分帧与发送调度。

pub mod auth;
pub mod discovery;
pub mod file;
pub mod frame;
pub mod identity;
pub mod iface;
pub mod mux;
pub mod pairing;
pub mod store;
pub mod transfer;

mod link;

pub use auth::Fingerprint;
pub use discovery::Discovered;
pub use identity::TlsIdentity;
pub use link::controller::{Approval, ControllerEvents, Permissions, PhoneView};
pub use link::{
    Candidate, LinkConfig, LinkObserver, LinkSnapshot, PairedStatus, PairingSession, PeerAddr,
    TcpPeerLink,
};
pub use store::{PairedPeer, PeerStore};
