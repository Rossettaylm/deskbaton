//! 文件独立 TLS 连接沿控制连接的拨号方向建立，首帧区分上传和下载。
//! 这条连接不登记为对端连接，不参与上线、离线判定。

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use baton_core::files::SessionId;
use baton_core::protocol::{Message, PROTOCOL_VERSION};
use baton_core::{Error, Result};
use rustls::pki_types::ServerName;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::sync::mpsc;
use tokio::time::timeout;
use tokio_rustls::TlsConnector;

use super::{
    CONNECT_TIMEOUT, HANDSHAKE_TIMEOUT, Shared, io, peer_fingerprint, read_frame, write_frame,
};
use crate::auth::{self, Fingerprint};
use crate::file::{FileDownload, FileFrame, FileUpload};

/// 读写任意一帧的最长等待；对端停住超过这么久即判为失败。
const FILE_IDLE: Duration = Duration::from_secs(30);
/// 两端之间缓冲的帧数，约 4 MiB。
const IN_FLIGHT: usize = 16;

pub(super) struct PendingPull {
    pub fingerprint: Fingerprint,
    pub token: String,
    pub tx: std::sync::mpsc::Sender<FileUpload>,
}
pub(super) async fn serve_incoming<S>(
    shared: Arc<Shared>,
    stream: S,
    buf: Vec<u8>,
    peer_fp: Fingerprint,
    hello: Message,
) -> Result<()>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    if let Message::FilePullHello {
        protocol_version: PROTOCOL_VERSION,
        session_id,
        token,
    } = hello
    {
        let peer = shared
            .store
            .find(&peer_fp)
            .ok_or_else(|| Error::Net("文件回拨设备未配对".into()))?
            .device_id();
        let key = (peer.clone(), session_id);
        let mut pulls = super::lock(&shared.pulls);
        if shared.is_connected(&peer)
            && pulls
                .get(&key)
                .is_some_and(|p| p.fingerprint == peer_fp && p.token == token)
            && let Some(p) = pulls.remove(&key)
        {
            let _ = p.tx.send(writer(stream));
            return Ok(());
        }
        return Err(Error::Net("文件回拨令牌无效".into()));
    }
    let Message::FileHello {
        protocol_version,
        session_id,
        token,
    } = hello
    else {
        return Err(Error::Net("文件连接没有先发送 file_hello".into()));
    };
    if protocol_version != PROTOCOL_VERSION {
        return Err(Error::Net(format!(
            "文件连接的协议版本为 {protocol_version}，本机为 {PROTOCOL_VERSION}"
        )));
    }
    let peer = shared
        .store
        .find(&peer_fp)
        .ok_or_else(|| Error::Net("未配对的设备发来文件连接".into()))?;
    let handler = shared
        .files
        .get()
        .ok_or_else(|| Error::Net("本机不接收文件".into()))?;
    let (tx, rx) = mpsc::channel(IN_FLIGHT);
    handler.incoming(peer.device_id(), session_id, token, FileDownload { rx });
    reader(stream, buf, tx).await
}

async fn reader<S: AsyncRead + AsyncWrite + Unpin>(
    mut stream: S,
    mut buf: Vec<u8>,
    tx: mpsc::Sender<Result<FileFrame>>,
) -> Result<()> {
    loop {
        let read = timeout(FILE_IDLE, read_frame(&mut stream, &mut buf)).await;
        let item = match read {
            Ok(Ok(frame)) => FileFrame::from_frame(frame),
            Ok(Err(e)) => Err(e),
            Err(_) => Err(Error::Net("文件连接超时".into())),
        };
        let end = !matches!(
            item,
            Ok(FileFrame::Manifest(_)
                | FileFrame::Begin(_)
                | FileFrame::Chunk(_)
                | FileFrame::End { .. })
        );
        let complete = matches!(item, Ok(FileFrame::Done));
        if tx.send(item).await.is_err() || end {
            // 读完发送方紧跟 Done 的 close_notify，避免 Windows 将未读数据视为连接中止。
            if complete {
                let _ = timeout(FILE_IDLE, stream.read(&mut [0])).await;
            }
            let _ = timeout(FILE_IDLE, stream.shutdown()).await;
            return Ok(());
        }
    }
}

/// 拨号方：连到 `addr`，核对证书指纹，发 `file_hello`，之后由写任务把排队的帧写出。
pub(super) async fn dial(
    shared: Arc<Shared>,
    addr: SocketAddr,
    expect_fp: Fingerprint,
    session_id: SessionId,
    token: &str,
) -> Result<FileUpload> {
    let mut tls = connect(shared, addr, expect_fp).await?;
    write_frame(
        &mut tls,
        &Message::FileHello {
            protocol_version: PROTOCOL_VERSION,
            session_id,
            token: token.to_owned(),
        },
    )
    .await?;
    Ok(writer(tls))
}

fn writer<S: AsyncRead + AsyncWrite + Unpin + Send + 'static>(mut tls: S) -> FileUpload {
    let (tx, mut rx) = mpsc::channel::<Vec<crate::frame::Frame>>(IN_FLIGHT);
    let (done_tx, done) = std::sync::mpsc::channel();
    tokio::spawn(async move {
        let result = async {
            while let Some(frames) = rx.recv().await {
                for frame in frames {
                    timeout(FILE_IDLE, tls.write_all(&frame.encode()?))
                        .await
                        .map_err(|_| Error::Net("文件连接写入超时".into()))?
                        .map_err(io)?;
                }
            }
            // Windows 在仍有未读 TLS 数据时关闭套接字，可能丢掉尚未送达的尾部。
            // 半关闭写端后等对端读完并关闭，最终保存结果仍走控制连接。
            timeout(FILE_IDLE, async {
                tls.flush().await.map_err(io)?;
                tls.shutdown().await.map_err(io)?;
                match tls.read(&mut [0]).await.map_err(io)? {
                    0 => Ok(()),
                    _ => Err(Error::Net("上传连接收到意外数据".into())),
                }
            })
            .await
            .map_err(|_| Error::Net("等待文件连接关闭超时".into()))?
        }
        .await;
        rx.close();
        let _ = done_tx.send(result);
    });
    FileUpload { tx, done }
}

async fn connect(
    shared: Arc<Shared>,
    addr: SocketAddr,
    expect_fp: Fingerprint,
) -> Result<tokio_rustls::client::TlsStream<TcpStream>> {
    let tcp = timeout(CONNECT_TIMEOUT, TcpStream::connect(addr))
        .await
        .map_err(|_| Error::Net(format!("连接 {addr} 超时")))?
        .map_err(io)?;
    let _ = tcp.set_nodelay(true);
    let connector = TlsConnector::from(Arc::clone(&shared.identity.client));
    let name = ServerName::try_from(auth::SERVER_NAME).map_err(|e| Error::Net(e.to_string()))?;
    let tls = timeout(HANDSHAKE_TIMEOUT, connector.connect(name, tcp))
        .await
        .map_err(|_| Error::Net("TLS 握手超时".into()))?
        .map_err(io)?;
    if peer_fingerprint(tls.get_ref().1.peer_certificates())? != expect_fp {
        return Err(Error::Net("文件连接的对端与已配对设备不符".into()));
    }

    Ok(tls)
}

pub(super) async fn pull(
    shared: Arc<Shared>,
    addr: SocketAddr,
    fp: Fingerprint,
    session_id: SessionId,
    token: String,
) -> Result<FileDownload> {
    let mut tls = connect(shared, addr, fp).await?;
    write_frame(
        &mut tls,
        &Message::FilePullHello {
            protocol_version: PROTOCOL_VERSION,
            session_id,
            token,
        },
    )
    .await?;
    let (tx, rx) = mpsc::channel(IN_FLIGHT);
    tokio::spawn(reader(tls, Vec::new(), tx));
    Ok(FileDownload { rx })
}
