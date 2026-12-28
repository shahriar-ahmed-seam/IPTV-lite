use std::io::{BufRead, BufReader, Write};
use std::net::{Shutdown, TcpListener, TcpStream};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};

use crate::{PipChannel, PipSession};

/// Wire request sent from the XWayland PiP helper process to the main Tarango process
/// over a localhost-only TCP socket authenticated with a per-launch random token.
#[derive(Debug, Serialize, Deserialize)]
pub struct BridgeEnvelope {
    pub token: String,
    pub request: BridgeRequest,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
pub enum BridgeRequest {
    GetBootstrap,
    ToggleFavorite {
        url: String,
        global: bool,
    },
    PlaybackSuccess {
        url: String,
        global: bool,
    },
    PlaybackFailure {
        url: String,
        global: bool,
    },
    GetBackups {
        url: String,
        key: String,
        global: bool,
    },
    PrewarmChannels {
        urls: Vec<String>,
    },
    RestoreFromPip {
        index: usize,
        volume: f64,
        muted: bool,
        #[serde(default)]
        smooth_mode: Option<bool>,
    },
    ClosePip,
    MinimizeMainWindow,
    WaitEvent {
        after_seq: u64,
    },
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum BridgeResponse {
    Bootstrap {
        proxy_port: u16,
        session: Option<PipSession>,
        seq: u64,
    },
    Bool {
        value: bool,
    },
    Backups {
        channels: Vec<PipChannel>,
    },
    EventSession {
        seq: u64,
        session: PipSession,
    },
    EventShutdown,
    EventNoop,
    Ok,
    Error {
        message: String,
    },
}

struct BridgeNotifyState {
    seq: u64,
    shutdown: bool,
}

pub struct PipBridgeHandle {
    pub port: u16,
    pub token: String,
    notify: Arc<(Mutex<BridgeNotifyState>, Condvar)>,
}

impl PipBridgeHandle {
    pub fn start<F>(handler: F) -> std::io::Result<Self>
    where
        F: Fn(BridgeRequest) -> BridgeResponse + Send + Sync + 'static,
    {
        let listener = TcpListener::bind("127.0.0.1:0")?;
        let port = listener.local_addr()?.port();
        let token = generate_token();
        let notify = Arc::new((
            Mutex::new(BridgeNotifyState {
                seq: 1,
                shutdown: false,
            }),
            Condvar::new(),
        ));

        let handler = Arc::new(handler);
        let token_srv = token.clone();
        let notify_srv = Arc::clone(&notify);

        std::thread::Builder::new()
            .name("tarango-pip-bridge".into())
            .spawn(move || {
                for incoming in listener.incoming() {
                    let Ok(stream) = incoming else { continue };
                    let h = Arc::clone(&handler);
                    let tok = token_srv.clone();
                    let n = Arc::clone(&notify_srv);
                    std::thread::spawn(move || {
                        handle_client(stream, &tok, &h, &n);
                    });
                }
            })?;

        Ok(Self {
            port,
            token,
            notify,
        })
    }

    pub fn current_seq(&self) -> u64 {
        self.notify.0.lock().unwrap().seq
    }

    pub fn notify_session_updated(&self) -> u64 {
        let mut st = self.notify.0.lock().unwrap();
        st.seq = st.seq.saturating_add(1);
        let seq = st.seq;
        self.notify.1.notify_all();
        seq
    }

    pub fn notify_shutdown(&self) {
        let mut st = self.notify.0.lock().unwrap();
        st.shutdown = true;
        self.notify.1.notify_all();
    }
}

fn handle_client<F>(
    stream: TcpStream,
    expected_token: &str,
    handler: &Arc<F>,
    notify: &Arc<(Mutex<BridgeNotifyState>, Condvar)>,
) where
    F: Fn(BridgeRequest) -> BridgeResponse + Send + Sync + 'static,
{
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(Duration::from_secs(10)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(10)));

    let Ok(read_stream) = stream.try_clone() else {
        return;
    };
    let mut reader = BufReader::new(read_stream);
    let mut line = String::new();
    if reader.read_line(&mut line).unwrap_or(0) == 0 {
        return;
    }

    let env: BridgeEnvelope = match serde_json::from_str(line.trim()) {
        Ok(e) => e,
        Err(err) => {
            let _ = write_response(
                stream,
                &BridgeResponse::Error {
                    message: err.to_string(),
                },
            );
            return;
        }
    };

    if env.token != expected_token {
        let _ = write_response(
            stream,
            &BridgeResponse::Error {
                message: "unauthorized".into(),
            },
        );
        return;
    }

    let resp = match env.request {
        BridgeRequest::WaitEvent { after_seq } => {
            let (lock, cvar) = &**notify;
            let mut guard = lock.lock().unwrap();
            let timeout = Duration::from_secs(20);
            while !guard.shutdown && guard.seq <= after_seq {
                let (next, res) = cvar.wait_timeout(guard, timeout).unwrap();
                guard = next;
                if res.timed_out() {
                    break;
                }
            }
            if guard.shutdown {
                BridgeResponse::EventShutdown
            } else if guard.seq > after_seq {
                let seq = guard.seq;
                drop(guard);
                match handler(BridgeRequest::GetBootstrap) {
                    BridgeResponse::Bootstrap {
                        session: Some(session),
                        ..
                    } => BridgeResponse::EventSession { seq, session },
                    _ => BridgeResponse::EventNoop,
                }
            } else {
                BridgeResponse::EventNoop
            }
        }
        other => handler(other),
    };

    let _ = write_response(stream, &resp);
}

fn write_response(mut stream: TcpStream, resp: &BridgeResponse) -> std::io::Result<()> {
    let mut data = serde_json::to_vec(resp).unwrap_or_else(|_| b"{\"kind\":\"ok\"}".to_vec());
    data.push(b'\n');
    stream.write_all(&data)?;
    stream.flush()?;
    let _ = stream.shutdown(Shutdown::Write);
    Ok(())
}

/// Client-side call from the XWayland PiP helper process to the main Tarango bridge.
pub fn call_bridge(
    port: u16,
    token: &str,
    request: BridgeRequest,
    read_timeout: Duration,
) -> Result<BridgeResponse, String> {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).map_err(|e| e.to_string())?;
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(read_timeout));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));

    let env = BridgeEnvelope {
        token: token.to_string(),
        request,
    };
    let mut payload = serde_json::to_vec(&env).map_err(|e| e.to_string())?;
    payload.push(b'\n');
    stream.write_all(&payload).map_err(|e| e.to_string())?;
    stream.flush().map_err(|e| e.to_string())?;

    let mut reader = BufReader::new(stream);
    let mut line = String::new();
    let n = reader.read_line(&mut line).map_err(|e| e.to_string())?;
    if n == 0 {
        return Err("bridge closed".into());
    }
    serde_json::from_str(line.trim()).map_err(|e| e.to_string())
}

fn generate_token() -> String {
    static SEQ: AtomicU64 = AtomicU64::new(1);
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let pid = std::process::id() as u128;
    let seq = SEQ.fetch_add(1, Ordering::Relaxed) as u128;
    let mixed = nanos
        .wrapping_mul(0x9E3779B97F4A7C15_u128)
        ^ (pid << 64)
        ^ (seq.wrapping_mul(0xBF58476D1CE4E5B9_u128));
    format!("{:032x}", mixed)
}
