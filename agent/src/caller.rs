//! Who may talk to the agent.
//!
//! The agent runs as root and offers a shell, so being on the loopback
//! address is not enough: installed apps and web pages can reach 127.0.0.1
//! too. (While Tor is on, its redirect happens to cut most of them off; with
//! Tor off nothing does.) A caller is let in only when
//!
//! * its end of the connection belongs to root, the system (LETHE's own app
//!   runs as `android.uid.system`) or the user running this agent, and
//! * the request does not come from a web page.
//!
//! Anything unclear is refused.

use axum::extract::connect_info::{ConnectInfo, Connected};
use axum::extract::Request;
use axum::http::{header, HeaderMap, StatusCode};
use axum::middleware::Next;
use axum::response::{IntoResponse, Response};
use axum::serve::IncomingStream;
use std::net::SocketAddr;
use std::os::unix::fs::MetadataExt;
use tokio::net::TcpListener;

const ROOT_UID: u32 = 0;
/// AID_SYSTEM on Android.
const SYSTEM_UID: u32 = 1000;
/// TCP_ESTABLISHED in /proc/net/tcp. In every closing state the kernel may
/// report uid 0 for a socket its owner has dropped, so none of them count.
const ESTABLISHED: &str = "01";

/// The uid at the other end, looked up once when the connection arrives.
#[derive(Clone, Copy, Debug)]
pub struct Caller {
    uid: Option<u32>,
}

impl Connected<IncomingStream<'_, TcpListener>> for Caller {
    fn connect_info(stream: IncomingStream<'_, TcpListener>) -> Self {
        let ours = stream.io().local_addr().ok();
        Caller { uid: ours.and_then(|ours| peer_uid(*stream.remote_addr(), ours)) }
    }
}

fn peer_uid(peer: SocketAddr, ours: SocketAddr) -> Option<u32> {
    // Java opens IPv6 sockets even for 127.0.0.1, so look in both tables.
    ["/proc/net/tcp", "/proc/net/tcp6"].iter().find_map(|path| {
        uid_in_table(&std::fs::read_to_string(path).ok()?, peer.port(), ours.port())
    })
}

/// Find the caller's own row: its local port is the peer port we see, its
/// remote port is ours, and both ends are 127.0.0.1.
fn uid_in_table(table: &str, peer_port: u16, our_port: u16) -> Option<u32> {
    table.lines().skip(1).find_map(|line| {
        let cols: Vec<&str> = line.split_whitespace().collect();
        let is_end = |col: &str, port: u16| {
            col.rsplit_once(':').is_some_and(|(ip, p)| {
                is_loopback(ip) && u16::from_str_radix(p, 16) == Ok(port)
            })
        };
        let matches = cols.len() > 7
            && is_end(cols[1], peer_port)
            && is_end(cols[2], our_port)
            && cols[3] == ESTABLISHED;
        if matches { cols[7].parse().ok() } else { None }
    })
}

/// 127.0.0.1 as the kernel prints it (little-endian words), plain or mapped
/// into IPv6.
fn is_loopback(hex: &str) -> bool {
    hex == "0100007F" || hex == "0000000000000000FFFF00000100007F"
}

fn is_trusted(uid: Option<u32>, own: Option<u32>) -> bool {
    uid.is_some_and(|u| u == ROOT_UID || u == SYSTEM_UID || Some(u) == own)
}

fn own_uid() -> Option<u32> {
    std::fs::metadata("/proc/self").ok().map(|m| m.uid())
}

/// Browsers add Origin or Sec-Fetch-Site and pages cannot remove them. The
/// Host check stops a site whose name was pointed at 127.0.0.1.
fn is_from_web_page(headers: &HeaderMap) -> bool {
    let host = headers.get(header::HOST).and_then(|h| h.to_str().ok()).unwrap_or("");
    let name = host.rsplit_once(':').map_or(host, |(name, _)| name);
    headers.contains_key(header::ORIGIN)
        || headers.contains_key("sec-fetch-site")
        || !(name == "127.0.0.1" || name == "localhost")
}

/// Middleware for every route of the main port.
pub async fn guard(
    ConnectInfo(caller): ConnectInfo<Caller>,
    request: Request,
    next: Next,
) -> Response {
    if is_trusted(caller.uid, own_uid()) && !is_from_web_page(request.headers()) {
        return next.run(request).await;
    }
    eprintln!("refused {} from uid {:?}", request.uri().path(), caller.uid);
    (StatusCode::FORBIDDEN, "Only LETHE may use this agent.").into_response()
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::routing::get;
    use axum::Router;

    const HEAD: &str = "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n";

    fn row(local: &str, remote: &str, state: &str, uid: u32) -> String {
        format!("{HEAD}   1: {local} {remote} {state} 00000000:00000000 00:00000000 00000000 {uid:>5}        0 1 1\n")
    }

    #[test]
    fn finds_the_callers_uid_in_both_tables() {
        let v4 = row("0100007F:9C40", "0100007F:1F90", "01", 10180);
        assert_eq!(uid_in_table(&v4, 40000, 8080), Some(10180));
        let mapped = "0000000000000000FFFF00000100007F";
        let v6 = row(&format!("{mapped}:9C40"), &format!("{mapped}:1F90"), "01", 1000);
        assert_eq!(uid_in_table(&v6, 40000, 8080), Some(1000));
    }

    #[test]
    fn ignores_our_own_end_closing_sockets_and_other_addresses() {
        let ours = row("0100007F:1F90", "0100007F:9C40", "01", 0);
        assert_eq!(uid_in_table(&ours, 40000, 8080), None);
        // A dropped socket shows uid 0 while it closes.
        for state in ["04", "05", "06"] {
            let closing = row("0100007F:9C40", "0100007F:1F90", state, 0);
            assert_eq!(uid_in_table(&closing, 40000, 8080), None);
        }
        let elsewhere = row("0101A8C0:9C40", "0100007F:1F90", "01", 0);
        assert_eq!(uid_in_table(&elsewhere, 40000, 8080), None);
        assert_eq!(uid_in_table("garbage\nmore garbage", 1, 2), None);
    }

    #[test]
    fn trusts_only_root_system_and_itself() {
        assert!(is_trusted(Some(0), None));
        assert!(is_trusted(Some(1000), Some(0)));
        assert!(is_trusted(Some(2000), Some(2000)));
        assert!(!is_trusted(Some(10180), Some(0)));
        assert!(!is_trusted(None, None));
        assert!(!is_trusted(None, Some(0)));
    }

    #[test]
    fn recognises_web_pages() {
        let headers = |pairs: &[(&'static str, &'static str)]| {
            pairs.iter().fold(HeaderMap::new(), |mut h, (k, v)| {
                h.insert(*k, v.parse().unwrap());
                h
            })
        };
        assert!(!is_from_web_page(&headers(&[("host", "127.0.0.1:8080")])));
        assert!(!is_from_web_page(&headers(&[("host", "localhost:8080")])));
        assert!(is_from_web_page(&headers(&[])));
        assert!(is_from_web_page(&headers(&[("host", "evil.example:8080")])));
        assert!(is_from_web_page(&headers(&[("host", "127.0.0.1.evil.example")])));
        let origin = [("host", "127.0.0.1:8080"), ("origin", "null")];
        assert!(is_from_web_page(&headers(&origin)));
        let image = [("host", "127.0.0.1:8080"), ("sec-fetch-site", "cross-site")];
        assert!(is_from_web_page(&headers(&image)));
    }

    /// Through a real socket: this test's own requests pass, a page's do not.
    #[tokio::test]
    async fn guards_a_live_server() {
        let app = Router::new()
            .route("/", get(|| async { "in" }))
            .layer(axum::middleware::from_fn(guard))
            .into_make_service_with_connect_info::<Caller>();
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}/", listener.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });

        let client = reqwest::Client::new();
        assert_eq!(client.get(&url).send().await.unwrap().status(), 200);
        let page = client.get(&url).header("origin", "https://evil.example");
        let reply = page.send().await.unwrap();
        assert_eq!(reply.status(), 403);
        assert!(reply.headers().get("access-control-allow-origin").is_none());
    }
}
