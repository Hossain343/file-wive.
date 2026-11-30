//! VoxLocal's direct LAN audio transport.
//!
//! Audio is mono signed 16-bit PCM at 24 kHz, sent in 10 ms MTU-safe UDP
//! datagrams. The engine never contacts a rendezvous, STUN, TURN, or relay
//! service. Peers are explicitly configured as IP:port pairs by the user.
use serde::Serialize;
use std::collections::{HashMap, VecDeque};
use std::ffi::{c_char, CStr, CString};
use std::net::{SocketAddr, ToSocketAddrs, UdpSocket};
use std::ptr;
use std::slice;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const MAGIC: &[u8; 4] = b"VL01";
const VERSION: u8 = 1;
const HEADER_LEN: usize = 22;
const KIND_AUDIO: u8 = 1;
const KIND_PING: u8 = 2;
const KIND_PONG: u8 = 3;
const KIND_STATE: u8 = 4;
const FRAME_SAMPLES: usize = 240; // 10 ms at 24 kHz
const MAX_QUEUED_FRAMES: usize = 64;
const MAX_OUTBOUND_FRAMES: usize = 20;
const MAX_DATAGRAM: usize = 1200;

#[derive(Clone, Serialize)]
struct PeerStats {
    address: String,
    rtt_ms: f32,
    jitter_ms: f32,
    packet_loss_percent: f32,
    packets_received: u64,
    speaking: bool,
    connected: bool,
    muted: bool,
}
struct Peer {
    stats: PeerStats,
    last_seq: Option<u32>,
    received: u64,
    lost: u64,
    last_arrival: Option<Instant>,
    last_audio: Option<Instant>,
    last_seen: Option<Instant>,
    pending_pings: HashMap<u32, Instant>,
}
struct Shared {
    peers: Mutex<HashMap<SocketAddr, Peer>>,
    audio: Mutex<VecDeque<Vec<i16>>>,
    outbound: Mutex<VecDeque<Vec<u8>>>,
    capture_pending: Mutex<Vec<i16>>,
    stop: AtomicBool,
    seq: AtomicU32,
    ping_seq: AtomicU32,
    muted: AtomicBool,
    local_port: u16,
}
pub struct VoxEngine {
    shared: Arc<Shared>,
    worker: Option<JoinHandle<()>>,
    tx_worker: Option<JoinHandle<()>>,
}

impl VoxEngine {
    pub fn bind(port: u16) -> std::io::Result<Self> {
        let socket = UdpSocket::bind(("0.0.0.0", port))?;
        socket.set_nonblocking(true)?;
        let local_port = socket.local_addr()?.port();
        let rx = socket.try_clone()?;
        let shared = Arc::new(Shared {
            peers: Mutex::new(HashMap::new()),
            audio: Mutex::new(VecDeque::with_capacity(MAX_QUEUED_FRAMES)),
            outbound: Mutex::new(VecDeque::with_capacity(MAX_OUTBOUND_FRAMES)),
            capture_pending: Mutex::new(Vec::with_capacity(FRAME_SAMPLES * 2)),
            stop: AtomicBool::new(false),
            seq: AtomicU32::new(0),
            ping_seq: AtomicU32::new(0),
            muted: AtomicBool::new(false),
            local_port,
        });
        let worker_shared = Arc::clone(&shared);
        let worker = thread::Builder::new().name("voxlocal-udp-rx".into()).spawn(move || {
            receive_loop(rx, worker_shared);
        })?;
        let tx_socket = match socket.try_clone() {
            Ok(socket) => socket,
            Err(error) => { shared.stop.store(true, Ordering::Release); let _ = worker.join(); return Err(error); }
        };
        let tx_shared = Arc::clone(&shared);
        let tx_worker = match thread::Builder::new().name("voxlocal-udp-tx".into()).spawn(move || {
            transmit_loop(tx_socket, tx_shared);
        }) {
            Ok(worker) => worker,
            Err(error) => { shared.stop.store(true, Ordering::Release); let _ = worker.join(); return Err(error); }
        };
        Ok(Self { shared, worker: Some(worker), tx_worker: Some(tx_worker) })
    }

    pub fn add_peer(&self, address: &str) -> Result<(), String> {
        let mut resolved = address.to_socket_addrs().map_err(|e| e.to_string())?;
        let addr = resolved.find(SocketAddr::is_ipv4).ok_or_else(|| "Enter a valid IPv4 LAN address and port".to_string())?;
        if addr.port() == 0 { return Err("Peer port must be between 1 and 65535".into()); }
        if addr.port() == self.shared.local_port && addr.ip().is_unspecified() {
            return Err("Peer address cannot be an unspecified local address".into());
        }
        let mut peers = self.shared.peers.lock().map_err(|_| "Peer table unavailable")?;
        peers.entry(addr).or_insert_with(|| Peer::new(addr));
        drop(peers);
        self.queue_state();
        Ok(())
    }

    pub fn remove_peer(&self, address: &str) -> bool {
        let Ok(mut peers) = self.shared.peers.lock() else { return false };
        let Ok(mut addresses) = address.to_socket_addrs() else { return false };
        let Some(addr) = addresses.next() else { return false };
        peers.remove(&addr).is_some()
    }

    pub fn set_muted(&self, muted: bool) {
        self.shared.muted.store(muted, Ordering::Release);
        self.queue_state();
    }

    fn queue_state(&self) {
        if self.shared.peers.lock().map(|peers| peers.is_empty()).unwrap_or(true) { return; }
        let mut packet = Vec::with_capacity(HEADER_LEN);
        put_header(&mut packet, KIND_STATE, self.shared.ping_seq.fetch_add(1, Ordering::Relaxed), now_millis(), 0);
        packet[6] = self.shared.muted.load(Ordering::Acquire) as u8;
        if let Ok(mut queue) = self.shared.outbound.lock() {
            if queue.len() >= MAX_OUTBOUND_FRAMES { queue.pop_front(); }
            queue.push_back(packet);
        }
    }

    pub fn send_pcm(&self, samples: &[i16]) -> std::io::Result<usize> {
        if samples.is_empty() { return Ok(0); }
        if self.shared.peers.lock().map_err(|_| std::io::Error::other("peer table unavailable"))?.is_empty() { return Ok(0); }
        let mut pending = self.shared.capture_pending.lock().map_err(|_| std::io::Error::other("capture buffer unavailable"))?;
        pending.extend_from_slice(samples);
        let full_len = pending.len() / FRAME_SAMPLES * FRAME_SAMPLES;
        let mut queue = self.shared.outbound.lock().map_err(|_| std::io::Error::other("outbound queue unavailable"))?;
        let mut queued = 0;
        for frame in pending[..full_len].chunks_exact(FRAME_SAMPLES) {
            let seq = self.shared.seq.fetch_add(1, Ordering::Relaxed);
            let mut packet = Vec::with_capacity(HEADER_LEN + FRAME_SAMPLES * 2);
            put_header(&mut packet, KIND_AUDIO, seq, now_millis(), FRAME_SAMPLES as u16);
            for sample in frame { packet.extend_from_slice(&sample.to_le_bytes()); }
            debug_assert!(packet.len() <= MAX_DATAGRAM);
            if queue.len() >= MAX_OUTBOUND_FRAMES { queue.pop_front(); }
            queue.push_back(packet);
            queued += 1;
        }
        pending.drain(..full_len);
        Ok(queued)
    }

    pub fn drain_pcm(&self, output: &mut [i16]) -> usize {
        let Ok(mut queue) = self.shared.audio.lock() else { return 0 };
        if output.is_empty() { return 0; }
        output.fill(0);
        let mut written = 0;
        while written < output.len() {
            let Some(frame) = queue.pop_front() else { break };
            let n = frame.len().min(output.len() - written);
            for (dst, src) in output[written..written+n].iter_mut().zip(frame[..n].iter()) {
                *dst = dst.saturating_add(*src);
            }
            written += n;
        }
        written
    }

    pub fn stats_json(&self) -> String {
        #[derive(Serialize)] struct Snapshot { local_port: u16, peers: Vec<PeerStats> }
        let peers = self.shared.peers.lock().map(|p| p.values().map(|x| x.stats.clone()).collect()).unwrap_or_default();
        serde_json::to_string(&Snapshot { local_port: self.shared.local_port, peers }).unwrap_or_else(|_| "{\"local_port\":0,\"peers\":[]}".into())
    }
}

impl Peer {
    fn new(addr: SocketAddr) -> Self {
        Self { stats: PeerStats { address: addr.to_string(), rtt_ms: 0.0, jitter_ms: 0.0, packet_loss_percent: 0.0, packets_received: 0, speaking: false, connected: false, muted: false }, last_seq: None, received: 0, lost: 0, last_arrival: None, last_audio: None, last_seen: None, pending_pings: HashMap::new() }
    }
}
impl Drop for VoxEngine {
    fn drop(&mut self) {
        self.shared.stop.store(true, Ordering::Release);
        if let Some(worker) = self.worker.take() { let _ = worker.join(); }
        if let Some(worker) = self.tx_worker.take() { let _ = worker.join(); }
    }
}

fn transmit_loop(socket: UdpSocket, shared: Arc<Shared>) {
    let mut next_frame = Instant::now();
    while !shared.stop.load(Ordering::Acquire) {
        let packet = shared.outbound.lock().ok().and_then(|mut queue| queue.pop_front());
        if let Some(packet) = packet {
            let peers: Vec<SocketAddr> = shared.peers.lock().map(|p| p.keys().copied().collect()).unwrap_or_default();
            for peer in peers { let _ = socket.send_to(&packet, peer); }
            next_frame = (next_frame + Duration::from_millis(10)).max(Instant::now());
            let wait = next_frame.saturating_duration_since(Instant::now());
            if !wait.is_zero() { thread::sleep(wait); }
        } else {
            thread::sleep(Duration::from_millis(1));
            next_frame = Instant::now();
        }
    }
}

fn receive_loop(socket: UdpSocket, shared: Arc<Shared>) {
    let mut buf = [0u8; MAX_DATAGRAM];
    let mut last_ping = Instant::now();
    while !shared.stop.load(Ordering::Acquire) {
        match socket.recv_from(&mut buf) {
            Ok((len, from)) => process_packet(&buf[..len], from, &shared, &socket),
            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => thread::sleep(Duration::from_millis(1)),
            Err(_) => thread::sleep(Duration::from_millis(5)),
        }
        let now = Instant::now();
        if now.duration_since(last_ping) >= Duration::from_secs(1) {
            if let Ok(mut peers) = shared.peers.lock() {
                for (addr, peer) in peers.iter_mut() {
                    let id = shared.ping_seq.fetch_add(1, Ordering::Relaxed);
                    peer.pending_pings.insert(id, now);
                    peer.pending_pings.retain(|_, t| now.duration_since(*t) < Duration::from_secs(5));
                    let mut packet = Vec::with_capacity(HEADER_LEN);
                    put_header(&mut packet, KIND_PING, id, now_millis(), 0);
                    let _ = socket.send_to(&packet, addr);
                    peer.stats.speaking = peer.last_audio.is_some_and(|t| now.duration_since(t) < Duration::from_millis(700));
                    peer.stats.connected = peer.last_seen.is_some_and(|t| now.duration_since(t) < Duration::from_secs(3));
                }
            }
            last_ping = now;
        }
    }
}

fn process_packet(packet: &[u8], from: SocketAddr, shared: &Shared, socket: &UdpSocket) {
    if packet.len() < HEADER_LEN || &packet[..4] != MAGIC || packet[4] != VERSION { return; }
    let kind = packet[5];
    let seq = u32::from_be_bytes(packet[8..12].try_into().unwrap_or([0;4]));
    let samples = u16::from_be_bytes(packet[20..22].try_into().unwrap_or([0;2])) as usize;
    let Ok(mut peers) = shared.peers.lock() else { return };
    let Some(peer) = peers.get_mut(&from) else { return }; // Never accept unsolicited LAN audio.
    match kind {
        KIND_PING => {
            let mut pong = Vec::with_capacity(HEADER_LEN);
            put_header(&mut pong, KIND_PONG, seq, now_millis(), 0);
            let _ = socket.send_to(&pong, from);
        }
        KIND_PONG => if let Some(sent) = peer.pending_pings.remove(&seq) {
            peer.stats.rtt_ms = sent.elapsed().as_secs_f32() * 1000.0;
            peer.last_seen = Some(Instant::now());
            peer.stats.connected = true;
        },
        KIND_STATE => {
            if packet.len() != HEADER_LEN || samples != 0 || packet[6] > 1 { return; }
            peer.stats.muted = packet[6] == 1;
            peer.last_seen = Some(Instant::now());
            peer.stats.connected = true;
        }
        KIND_AUDIO => {
            if samples == 0 || samples > FRAME_SAMPLES || packet.len() != HEADER_LEN + samples * 2 { return; }
            if let Some(last) = peer.last_seq { let delta = seq.wrapping_sub(last); if delta > 1 && delta < (1 << 31) { peer.lost += (delta - 1) as u64; } }
            peer.last_seq = Some(seq);
            peer.received += 1;
            peer.stats.packets_received = peer.received;
            let total = peer.received + peer.lost;
            peer.stats.packet_loss_percent = if total == 0 { 0.0 } else { peer.lost as f32 * 100.0 / total as f32 };
            let now = Instant::now();
            if let Some(last) = peer.last_arrival {
                let variance = (now.duration_since(last).as_secs_f32() * 1000.0 - 10.0).abs();
                peer.stats.jitter_ms += (variance - peer.stats.jitter_ms) * 0.0625;
            }
            peer.last_arrival = Some(now);
            peer.last_audio = Some(now);
            peer.last_seen = Some(now);
            peer.stats.speaking = true;
            peer.stats.connected = true;
            drop(peers);
            let mut frame = Vec::with_capacity(samples);
            for bytes in packet[HEADER_LEN..].chunks_exact(2) { frame.push(i16::from_le_bytes([bytes[0], bytes[1]])); }
            if let Ok(mut queue) = shared.audio.lock() {
                if queue.len() >= MAX_QUEUED_FRAMES { queue.pop_front(); }
                queue.push_back(frame);
            }
        }
        _ => {}
    }
}
fn put_header(out: &mut Vec<u8>, kind: u8, seq: u32, timestamp: u64, samples: u16) {
    out.extend_from_slice(MAGIC); out.push(VERSION); out.push(kind); out.extend_from_slice(&[0,0]);
    out.extend_from_slice(&seq.to_be_bytes()); out.extend_from_slice(&timestamp.to_be_bytes()); out.extend_from_slice(&samples.to_be_bytes());
}
fn now_millis() -> u64 { SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_millis() as u64 }

/// Create and bind a transport. A zero port asks the OS for an available port.
#[no_mangle] pub extern "C" fn vox_engine_new(port: u16) -> *mut VoxEngine {
    std::panic::catch_unwind(|| VoxEngine::bind(port).map(Box::new).map(Box::into_raw).unwrap_or(ptr::null_mut())).unwrap_or(ptr::null_mut())
}
/// Destroy an engine and stop its UDP worker. The pointer must come from `vox_engine_new`.
#[no_mangle] pub unsafe extern "C" fn vox_engine_free(engine: *mut VoxEngine) { if !engine.is_null() { drop(Box::from_raw(engine)); } }
/// Add a manual peer, e.g. `192.168.1.24:45890`. Returns 1 on success.
#[no_mangle] pub unsafe extern "C" fn vox_engine_add_peer(engine: *mut VoxEngine, address: *const c_char) -> i32 {
    if engine.is_null() || address.is_null() { return 0; }
    let parsed = CStr::from_ptr(address).to_str();
    match parsed.ok().and_then(|s| (*engine).add_peer(s).ok()) { Some(()) => 1, None => 0 }
}
/// Remove a peer by the same IP:port string. Returns 1 if it was present.
#[no_mangle] pub unsafe extern "C" fn vox_engine_remove_peer(engine: *mut VoxEngine, address: *const c_char) -> i32 {
    if engine.is_null() || address.is_null() { return 0; }
    CStr::from_ptr(address).to_str().ok().map(|s| (*engine).remove_peer(s) as i32).unwrap_or(0)
}
/// Set and broadcast the local mute state to explicitly configured peers.
#[no_mangle] pub unsafe extern "C" fn vox_engine_set_muted(engine: *mut VoxEngine, muted: i32) {
    if !engine.is_null() { (*engine).set_muted(muted != 0); }
}
/// Queue mono PCM16 samples at 24 kHz for paced delivery to every configured peer. Returns frames queued.
#[no_mangle] pub unsafe extern "C" fn vox_engine_send_pcm(engine: *mut VoxEngine, samples: *const i16, count: usize) -> i32 {
    if engine.is_null() || samples.is_null() || count == 0 || count > 1_000_000 { return 0; }
    (*engine).send_pcm(slice::from_raw_parts(samples, count)).unwrap_or(0) as i32
}
/// Mix queued peer audio into caller-owned output and return number of samples written.
#[no_mangle] pub unsafe extern "C" fn vox_engine_receive_pcm(engine: *mut VoxEngine, output: *mut i16, capacity: usize) -> usize {
    if engine.is_null() || output.is_null() || capacity == 0 || capacity > 1_000_000 { return 0; }
    (*engine).drain_pcm(slice::from_raw_parts_mut(output, capacity))
}
/// Returns a JSON snapshot allocated by Rust; release with `vox_string_free`.
#[no_mangle] pub unsafe extern "C" fn vox_engine_stats(engine: *mut VoxEngine) -> *mut c_char {
    if engine.is_null() { return ptr::null_mut(); }
    CString::new((*engine).stats_json()).map(CString::into_raw).unwrap_or(ptr::null_mut())
}
#[no_mangle] pub unsafe extern "C" fn vox_string_free(value: *mut c_char) { if !value.is_null() { drop(CString::from_raw(value)); } }

#[cfg(test)] mod tests {
    use super::*;
    #[test] fn packets_have_expected_wire_header() {
        let mut p = Vec::new(); put_header(&mut p, KIND_AUDIO, 0x10203040, 0x0102030405060708, 240);
        assert_eq!(p.len(), HEADER_LEN); assert_eq!(&p[..4], b"VL01"); assert_eq!(p[5], KIND_AUDIO);
        assert_eq!(&p[8..12], &[0x10,0x20,0x30,0x40]); assert_eq!(&p[20..22], &[0,240]);
    }
    #[test] fn engine_binds_ephemeral_and_emits_snapshot() {
        let engine = VoxEngine::bind(0).expect("bind UDP");
        assert!(engine.shared.local_port > 0);
        assert!(engine.stats_json().contains("local_port"));
    }
    #[test] fn configured_lan_peers_exchange_pcm() {
        let left = VoxEngine::bind(0).expect("left UDP bind");
        let right = VoxEngine::bind(0).expect("right UDP bind");
        left.add_peer(&format!("127.0.0.1:{}", right.shared.local_port)).unwrap();
        right.add_peer(&format!("127.0.0.1:{}", left.shared.local_port)).unwrap();
        let expected = vec![1234i16; FRAME_SAMPLES];
        assert_eq!(left.send_pcm(&expected[..120]).unwrap(), 0);
        assert_eq!(left.send_pcm(&expected[120..]).unwrap(), 1);
        let mut output = vec![0i16; FRAME_SAMPLES];
        let mut received = 0;
        for _ in 0..100 {
            received = right.drain_pcm(&mut output);
            if received > 0 { break; }
            thread::sleep(Duration::from_millis(2));
        }
        assert_eq!(received, FRAME_SAMPLES);
        assert_eq!(output, expected);
    }
}
