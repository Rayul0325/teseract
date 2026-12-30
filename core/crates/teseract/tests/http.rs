//! What strangers can do to the local address: nothing.
#![allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]

mod common;

use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream, UdpSocket};
use std::time::{Duration, Instant};

use common::{Space, raw, status_in};
use serde_json::{Value, json};

/// A whole request. `head` are its lines without the ends.
fn ask(space: &Space, head: &[&str], body: &str) -> (u16, Value) {
    let text = format!("{}\r\nContent-Length: {}\r\n\r\n{body}", head.join("\r\n"), body.len());
    let answer = raw(space.port(), text.as_bytes());
    let (head, body) = answer.split_once("\r\n\r\n").unwrap_or_default();
    (status_in(head), serde_json::from_str(body).unwrap_or_default())
}

#[test]
fn only_programs_with_the_key_get_in() {
    let space = Space::new();
    space.start();
    let (key, port) = (space.key(), space.port());
    let host = format!("Host: 127.0.0.1:{port}");
    let good = format!("X-Teseract-Key: {key}");
    let start = "POST /v1/tools/status HTTP/1.1";
    assert_eq!(ask(&space, &[start, &host, &good], "{}").0, 200);
    assert_eq!(ask(&space, &[start, &format!("host: LOCALHOST:{port}"), &good], "").0, 200);

    let wrong = format!("X-Teseract-Key: {}", "0".repeat(key.len()));
    let short = format!("X-Teseract-Key: {}", &key[..key.len() - 1]);
    let refused = [
        (401, vec![start, &host]),
        (401, vec![start, &host, "X-Teseract-Key:"]),
        (401, vec![start, &host, &wrong]),
        (401, vec![start, &host, &short]),
        // Web pages, with the right key.
        (403, vec![start, &host, &good, "Origin: https://example.org"]),
        (403, vec![start, &host, &good, "Origin: null"]),
        (403, vec![start, &host, &good, "Origin: http://127.0.0.1"]),
        (403, vec![start, &host, &good, "Sec-Fetch-Site: cross-site"]),
        (403, vec!["OPTIONS /v1/tools/status HTTP/1.1", &host, "Origin: https://example.org"]),
        // A page whose own name leads here.
        (403, vec![start, "Host: evil.example", &good]),
        (403, vec![start, "Host: 127.0.0.1.evil.example:47825", &good]),
        (403, vec![start, "Host: 127.0.0.1", &good]),
        (403, vec![start, &good]),
    ];
    for (status, head) in refused {
        for path in ["/v1/tools/status", "/mcp", "/v1/cli/trash_empty", "/v1/mcp-stream", "/v1/replace"] {
            let first = head[0].replace("/v1/tools/status", path);
            let head: Vec<_> = std::iter::once(first.as_str()).chain(head[1..].iter().copied()).collect();
            let (got, body) = ask(&space, &head, "{}");
            assert_eq!(got, status, "{head:?}");
            assert_eq!(body["error"], "unauthorized");
            assert!(!body.to_string().contains(&key));
        }
    }
    // Nothing of this ended up in the log.
    assert!(!space.log().contains(&key));
    assert!(space.is_running());
}

#[test]
fn odd_requests_are_refused_and_do_no_harm() {
    let space = Space::new();
    space.start();
    let (key, port) = (space.key(), space.port());
    let host = format!("Host: 127.0.0.1:{port}");
    let good = format!("X-Teseract-Key: {key}");
    let base = |first: &str, more: &str| format!("{first}\r\n{host}\r\n{good}\r\n{more}\r\n");
    let status = "/v1/tools/status HTTP/1.1";
    let long = format!("X-Long: {}\r\n", "x".repeat(20_000));
    let many: String = (0..100).map(|n| format!("X-{n}: 1\r\n")).collect();
    let cases = [
        (405, base(&format!("GET {status}"), "")),
        (405, base(&format!("DELETE {status}"), "")),
        (405, base("GET /mcp HTTP/1.1", "")),
        (404, base("POST / HTTP/1.1", "")),
        (404, base("GET /../key HTTP/1.1", "")),
        (404, base("POST /v1/tools/no_such_tool HTTP/1.1", "Content-Length: 0\r\n")),
        (400, base("POST /v1/tools/trash_empty HTTP/1.1", "Content-Length: 0\r\n")),
        (411, base(&format!("POST {status}"), "Transfer-Encoding: chunked\r\n")),
        (411, base(&format!("POST {status}"), "")),
        // It would be lost in silence otherwise.
        (411, base(&format!("POST {status}"), "") + "{\"not\": \"read\"}"),
        (411, base("POST /mcp HTTP/1.1", "")),
        (400, base(&format!("POST {status}"), "Content-Length: 1\r\nContent-Length: 2\r\n")),
        (400, base(&format!("POST {status}"), "Content-Length: -1\r\n")),
        (400, base(&format!("POST {status}"), &format!("{good}\r\n"))),
        (413, base(&format!("POST {status}"), "Content-Length: 9000000\r\n")),
        (413, base(&format!("POST {status}"), "Content-Length: 99999999999999999999999\r\n")),
        (400, base(&format!("POST {status}"), "Content-Length: 1\r\n") + "{"),
        (431, base(&format!("POST {status}"), &long)),
        (431, base(&format!("POST {status}"), &many)),
        (400, "\u{0}\u{1}\u{2} nonsense\r\n\r\n".to_owned()),
        (400, base(&format!("POST {status}"), "Content-Length: 0\r\nX-Teseract-As: \t \r\n")),
    ];
    for (expected, text) in cases {
        let answer = raw(port, text.as_bytes());
        let shown: String = text.chars().take(200).collect();
        assert_eq!(status_in(&answer), expected, "{shown}: {answer}");
        let body: Value = serde_json::from_str(answer.split_once("\r\n\r\n").unwrap().1).unwrap();
        assert!(["error", "message", "hint"].iter().all(|part| body[part].is_string()), "{answer}");
    }
    // A huge body that really comes is not taken in, and the answer still arrives.
    let head = base(&format!("POST {status}"), "Content-Length: 50000000\r\n");
    let huge = [head.as_bytes(), &vec![b'x'; 3_000_000]].concat();
    let begun = Instant::now();
    let _ = raw(port, &huge);
    assert!(begun.elapsed() < Duration::from_secs(5));
    // One that is announced properly works, as curl does it.
    let text = base(&format!("POST {status}"), "Expect: 100-continue\r\nContent-Length: 2\r\n") + "{}";
    let answer = raw(port, text.as_bytes());
    assert!(answer.starts_with("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK"), "{answer}");
    space.ok("x", "status", json!({}));
}

#[test]
fn slow_clients_are_cut_off_and_hold_nobody_up() {
    let space = Space::new();
    space.start();
    let port = space.port();
    let mut slow: Vec<_> = (0..40)
        .map(|_| {
            let mut stream = TcpStream::connect(("127.0.0.1", port)).unwrap();
            stream.write_all(b"POST /v1/tools/status HTTP/1.1\r\nHost: 127").unwrap();
            stream
        })
        .collect();
    let begun = Instant::now();
    space.ok("x", "status", json!({}));
    assert!(begun.elapsed() < Duration::from_secs(2));
    // A byte now and then does not help.
    let first = &mut slow[0];
    first.set_read_timeout(Some(Duration::from_millis(200))).unwrap();
    let mut answer = Vec::new();
    while begun.elapsed() < Duration::from_secs(10) {
        let _ = first.write_all(b".");
        let mut piece = [0; 1024];
        match first.read(&mut piece) {
            Ok(0) => break,
            Ok(count) => answer.extend_from_slice(&piece[..count]),
            Err(error)
                if matches!(error.kind(), std::io::ErrorKind::TimedOut | std::io::ErrorKind::WouldBlock) => {}
            Err(_) => break,
        }
    }
    assert!(begun.elapsed() < Duration::from_secs(8), "{:?}", begun.elapsed());
    let answer = String::from_utf8_lossy(&answer);
    assert!(answer.is_empty() || status_in(&answer) == 408, "{answer}");
    space.ok("x", "status", json!({}));
}

#[test]
fn nobody_outside_of_this_computer_reaches_it() {
    let space = Space::new();
    space.start();
    // The address this computer has in its network. Nothing is sent for this.
    let probe = UdpSocket::bind("0.0.0.0:0").unwrap();
    if probe.connect("192.0.2.1:9").is_err() {
        return;
    }
    let outside = SocketAddr::new(probe.local_addr().unwrap().ip(), space.port());
    if outside.ip().is_loopback() {
        return;
    }
    assert!(TcpStream::connect_timeout(&outside, Duration::from_secs(2)).is_err(), "{outside}");
}
