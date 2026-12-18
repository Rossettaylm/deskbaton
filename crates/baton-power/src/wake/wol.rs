use std::io;
use std::net::{IpAddr, Ipv4Addr, SocketAddrV4, UdpSocket};
use std::thread;
use std::time::Duration;

use baton_core::config::WakeMethod;
use baton_core::ids::MacAddr;
use baton_core::ports::{WakeOutcome, WakeTarget, Waker};
use baton_core::{Error, Result};
use netdev::ipnet::Ipv4Net;

pub const WOL_PORT: u16 = 9;
const RETRY_INTERVAL: Duration = Duration::from_millis(500);

/// 6 字节 `0xFF` 后接 16 次目标 MAC 地址。
pub fn magic_packet(mac: MacAddr) -> [u8; 102] {
    let mut packet = [0xFF; 102];
    for chunk in packet[6..].as_chunks_mut::<6>().0 {
        *chunk = mac.0;
    }
    packet
}

/// 魔术包的目的地址：受限广播、本机各网卡的子网广播、对端最后已知的单播 IP，去重。
pub fn destinations(subnet_broadcasts: &[Ipv4Addr], last_ip: Option<IpAddr>) -> Vec<SocketAddrV4> {
    let unicast = match last_ip {
        Some(IpAddr::V4(ip)) => Some(ip),
        Some(IpAddr::V6(ip)) => ip.to_ipv4_mapped(),
        None => None,
    };
    let mut out: Vec<SocketAddrV4> = Vec::new();
    for ip in std::iter::once(Ipv4Addr::BROADCAST)
        .chain(subnet_broadcasts.iter().copied())
        .chain(unicast)
    {
        let addr = SocketAddrV4::new(ip, WOL_PORT);
        if !out.contains(&addr) {
            out.push(addr);
        }
    }
    out
}

fn lan_targets(nets: &[Ipv4Net], last_ip: Option<IpAddr>) -> (Ipv4Addr, Vec<SocketAddrV4>) {
    if let Some(IpAddr::V4(ip)) = last_ip.map(|ip| ip.to_canonical())
        && let Some(net) = nets
            .iter()
            .filter(|net| net.contains(&ip))
            .max_by_key(|net| net.prefix_len())
    {
        return (
            net.addr(),
            destinations(&[net.broadcast()], Some(ip.into())),
        );
    }
    let broadcasts: Vec<_> = nets.iter().map(Ipv4Net::broadcast).collect();
    (Ipv4Addr::UNSPECIFIED, destinations(&broadcasts, None))
}

/// Wake-on-LAN。有线的 Windows 与 Wi-Fi 下合盖睡眠的 Mac 都适用（后者需目标 MAC 为 `en0` 当前在用的地址）。
#[derive(Debug, Default)]
pub struct WolWaker;

struct Burst {
    socket: UdpSocket,
    packet: [u8; 102],
    targets: Vec<SocketAddrV4>,
}

impl Burst {
    fn new(mac: MacAddr, last_ip: Option<IpAddr>) -> io::Result<Self> {
        let nets: Vec<_> = netdev::get_interfaces()
            .into_iter()
            .filter(|i| i.is_up() && !i.is_loopback() && !i.is_point_to_point())
            .flat_map(|i| i.ipv4)
            .filter(|n| !n.addr().is_loopback() && n.prefix_len() < 31 && n.prefix_len() > 0)
            .collect();
        let (source, targets) = lan_targets(&nets, last_ip);
        let socket = UdpSocket::bind((source, 0))?;
        socket.set_broadcast(true)?;
        socket.set_ttl(1)?;
        Ok(Self {
            socket,
            packet: magic_packet(mac),
            targets,
        })
    }

    fn send_round(&self) -> io::Result<usize> {
        let mut sent = 0;
        let mut last_error = None;
        for dest in &self.targets {
            match self.socket.send_to(&self.packet, dest) {
                Ok(_) => sent += 1,
                Err(e) => {
                    log::debug!("向 {dest} 发送魔术包失败：{e}");
                    last_error = Some(e);
                }
            }
        }
        match (sent, last_error) {
            (0, Some(e)) => Err(e),
            _ => Ok(sent),
        }
    }

    fn repeat(&self, wait: impl Fn(Duration)) -> usize {
        let mut sent = 0;
        for _ in 0..2 {
            wait(RETRY_INTERVAL);
            match self.send_round() {
                Ok(n) => sent += n,
                Err(e) => log::warn!("补发魔术包失败：{e}"),
            }
        }
        sent
    }
}

impl WolWaker {
    /// CLI 退出前等补发完成，返回成功提交给本机的 UDP 包总数。
    pub fn send(&self, mac: MacAddr, last_ip: Option<IpAddr>) -> io::Result<usize> {
        let burst = Burst::new(mac, last_ip)?;
        Ok(burst.send_round()? + burst.repeat(thread::sleep))
    }
}

impl Waker for WolWaker {
    fn method(&self) -> WakeMethod {
        WakeMethod::Wol
    }

    fn wake(&self, target: &WakeTarget) -> Result<WakeOutcome> {
        let mac = target.wol_mac.ok_or_else(|| {
            Error::Wake(format!(
                "不知道 {} 的 MAC 地址：先让它上线一次，或在配置中填写 wol_mac",
                target.device_id.0
            ))
        })?;
        let burst = Burst::new(mac, target.last_ip).map_err(|e| Error::Wake(e.to_string()))?;
        let sent = burst.send_round().map_err(|e| Error::Wake(e.to_string()))?;
        log::info!(
            "已向 {} 发送首轮魔术包，成功提交 {sent} 个",
            target.device_id.0
        );
        if let Err(e) = thread::Builder::new()
            .name("wol-retry".into())
            .spawn(move || {
                burst.repeat(thread::sleep);
            })
        {
            log::warn!("无法启动魔术包补发：{e}");
        }
        Ok(WakeOutcome::Sent)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unicast_stays_on_link_and_accepts_mapped_ipv4() {
        let nets = [
            "192.168.0.2/16".parse().unwrap(),
            "192.168.2.11/24".parse().unwrap(),
            "10.0.1.2/24".parse().unwrap(),
        ];
        let targets = |ip: &str| lan_targets(&nets, Some(ip.parse().unwrap()));
        assert_eq!(targets("203.0.113.9"), lan_targets(&nets, None));
        let (source, addrs) = targets("192.168.2.42");
        assert_eq!(source, Ipv4Addr::new(192, 168, 2, 11));
        assert_eq!(
            addrs,
            destinations(
                &[Ipv4Addr::new(192, 168, 2, 255)],
                Some("192.168.2.42".parse().unwrap())
            )
        );
        assert_eq!(targets("::ffff:192.168.2.42"), targets("192.168.2.42"));
    }

    #[test]
    fn three_rounds_send_identical_packets() {
        let receiver = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        receiver
            .set_read_timeout(Some(Duration::from_secs(2)))
            .unwrap();
        let burst = Burst {
            socket: UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).unwrap(),
            packet: magic_packet(MacAddr([1, 2, 3, 4, 5, 6])),
            targets: vec![SocketAddrV4::new(
                Ipv4Addr::LOCALHOST,
                receiver.local_addr().unwrap().port(),
            )],
        };
        assert_eq!(burst.send_round().unwrap(), 1);
        assert_eq!(
            burst.repeat(|d| assert_eq!(d, Duration::from_millis(500))),
            2
        );
        for _ in 0..3 {
            let mut buf = [0; 103];
            assert_eq!(receiver.recv(&mut buf).unwrap(), 102);
            assert_eq!(buf[..102], burst.packet);
        }
    }

    #[test]
    fn magic_packet_layout() {
        let mac = MacAddr([0x01, 0x23, 0x45, 0x67, 0x89, 0xAB]);
        let packet = magic_packet(mac);
        assert_eq!(&packet[..6], &[0xFF; 6]);
        assert!(packet[6..].as_chunks::<6>().0.iter().all(|c| *c == mac.0));
    }

    #[test]
    fn destinations_cover_broadcasts_and_unicast_once() {
        let subnet = Ipv4Addr::new(192, 168, 1, 255);
        let dests = destinations(
            &[subnet, subnet, Ipv4Addr::BROADCAST],
            Some("192.168.1.20".parse().unwrap()),
        );
        assert_eq!(
            dests,
            [
                SocketAddrV4::new(Ipv4Addr::BROADCAST, WOL_PORT),
                SocketAddrV4::new(subnet, WOL_PORT),
                SocketAddrV4::new(Ipv4Addr::new(192, 168, 1, 20), WOL_PORT),
            ]
        );
    }

    #[test]
    fn destinations_without_known_ip() {
        assert_eq!(
            destinations(&[], None),
            [SocketAddrV4::new(Ipv4Addr::BROADCAST, WOL_PORT)]
        );
        assert_eq!(
            destinations(&[], Some("fe80::1".parse().unwrap())).len(),
            1,
            "非 IPv4 映射的 IPv6 地址不作单播目标"
        );
    }
}
