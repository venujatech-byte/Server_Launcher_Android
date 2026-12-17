use super::*;

const RECORD: &str = "# Tailscale SSH requires an additional check.\r\n# To authenticate, visit: https://login.tailscale.com/a/000000000000\r\n";

#[test]
fn only_canonical_check_can_trigger_a_login() {
    fn standalone(text: &str) -> Option<&str> {
        login_token(&mut false, text)
    }
    assert_eq!(standalone(RECORD), Some("000000000000"));
    assert_eq!(standalone(&RECORD.replace('\r', "")), Some("000000000000"));
    for (from, to) in [
        ("https:", "http:"),
        (".com/", ".com.other.example/"),
        (".com/", ".com@other.example/"),
        (".com/", ".com:443/"),
        ("/a/", "/login/"),
        ("000000000000", ""),
        ("000000000000", "."),
        ("000000000000", "token- with space"),
        ("000000000000", "000000000000/next"),
        ("000000000000", "000000000000?more"),
        ("000000000000", "000000000000#"),
        ("000000000000", "000000000000%20"),
        ("000000000000", "000000000000\0"),
        ("000000000000", "000000000000\u{202e}"),
        ("Tailscale SSH", "Demo SSH"),
        ("# Tailscale", "## Tailscale"),
        ("# Tailscale", "\u{00a0}# Tailscale"),
        ("# To authenticate", "\x1b[0m# To authenticate"),
    ] {
        assert!(standalone(&RECORD.replace(from, to)).is_none());
    }
    assert!(standalone(&RECORD.repeat(2)).is_none());
    assert!(standalone(&RECORD.replace("000000000000", &"a".repeat(129))).is_none());
    assert!(standalone(&format!("{}{}", "\n".repeat(MAX_BANNER_BYTES + 1), RECORD)).is_none());
    assert!(
        standalone(&format!(
            "{}\n{RECORD}",
            "N".repeat(MAX_BANNER_LINE_BYTES + 1)
        ))
        .is_none()
    );
}

#[test]
fn desktop_compatible_id_and_adjacent_lines_within_an_ordinary_banner() {
    const ID: &str = "Server_check-2026";
    let record = RECORD.replace("000000000000", ID);
    let preface = "This is a routine authorized-use SSH service notice.\r\n".repeat(11);
    assert!(preface.len() > 512);
    let full = format!("{preface}{record}\r\nApproval returns to this session.\r\n");
    assert_eq!(login_token(&mut false, &full), Some(ID));
    assert_eq!(
        login_token(&mut false, &record.replace("visit: ", "visit:\t  ")),
        Some(ID)
    );
    let limit = "Aa_0-".repeat(25) + "123";
    assert_eq!(limit.len(), 128);
    for id in [ID, "a", limit.as_str()] {
        assert_eq!(login_token(&mut false, &record.replace(ID, id)), Some(id));
    }
    let prompt = record.lines().nth(1).unwrap();
    let marker = record.lines().next().unwrap();
    for invalid in [
        format!("{prompt}\r\n{record}"),
        format!("{record}{prompt}\r\n"),
        format!("{record}{marker}\r\n"),
        format!("{record}{record}"),
        format!("{marker}\r\nDifferent message\r\n{prompt}\r\n"),
        format!("Notice\u{202e}\r\n{record}"),
        format!("Notice\rwith a bare CR\r\n{record}"),
        record.replace("To authenticate", "Sign in"),
        record.replace("https://login.", "https://LOGIN."),
    ] {
        assert_eq!(login_token(&mut false, &invalid), None);
    }
}

#[test]
fn two_complete_lines_can_be_adjacent_records_but_not_disjoint_fragments() {
    let header = " \t# \tTailscale SSH requires an additional check. \r\n";
    let prompt = "\tTo authenticate, visit: https://login.tailscale.com/a/000000000000 \t";
    assert_eq!(
        login_token(&mut false, &format!("{header}\n{prompt}")),
        Some("000000000000")
    );
    let mut waiting = false;
    assert_eq!(login_token(&mut waiting, prompt), None);
    assert_eq!(login_token(&mut waiting, header), None);
    assert_eq!(login_token(&mut waiting, " \t\r\n \n"), None);
    assert_eq!(login_token(&mut waiting, prompt), Some("000000000000"));
    assert_eq!(login_token(&mut waiting, prompt), None);
    assert_eq!(login_token(&mut waiting, header), None);
    assert_eq!(login_token(&mut waiting, RECORD), Some("000000000000"));
    assert!(!waiting);

    for middle in [
        header,
        "#",
        "another notice",
        &" ".repeat(513),
        "To authenticate, visit:",
        "https://login.tailscale.com/a/000000000000",
    ] {
        assert_eq!(login_token(&mut waiting, header), None);
        assert_eq!(login_token(&mut waiting, middle), None);
        assert_eq!(login_token(&mut waiting, prompt), None);
    }
    assert_eq!(login_token(&mut waiting, header), None);
    assert_eq!(login_token(&mut waiting, &format!("{prompt}\nextra")), None);
    assert!(!waiting);
}

#[test]
fn only_tailnet_device_addresses_are_eligible() {
    for addr in ["100.64.0.1", "100.127.255.254", "fd7a:115c:a1e0::42"] {
        assert!(device(addr.parse().unwrap()));
    }
    for addr in [
        "127.0.0.1",
        "100.63.255.254",
        "100.128.0.1",
        "100.100.0.8",
        "100.100.100.100",
        "100.115.93.7",
        "100.101.102.103",
        "::1",
        "fd7a:115c:a1e0:b1a::42",
        "fd7a:115c:a1e0::53",
        "fd7a:115d:a1e0::42",
    ] {
        assert!(!device(addr.parse().unwrap()));
    }
}

#[test]
fn eligible_endpoints_keep_order_and_cap_distinct_results() {
    let endpoints = |addresses: &[&str]| {
        device_endpoints(addresses.iter().map(|address| address.parse().unwrap()))
    };
    let v6 = "[fd7a:115c:a1e0::42]:22";
    let v4 = "100.64.0.1:22";
    let second_v4 = "100.64.0.2:22";
    let second_v6 = "[fd7a:115c:a1e0::43]:22";
    let rejected = ["127.0.0.1:22", "100.100.100.100:22", "100.64.0.1:2222"];
    assert!(endpoints(&rejected).is_empty());
    assert_eq!(endpoints(&[v4]), [v4.parse::<SocketAddr>().unwrap()]);
    assert_eq!(endpoints(&[v6]), [v6.parse::<SocketAddr>().unwrap()]);
    assert_eq!(
        endpoints(&[
            rejected[0],
            v6,
            v6,
            rejected[1],
            v4,
            rejected[2],
            second_v4,
            second_v6,
            "100.64.0.3:22",
        ]),
        [v6, v4, second_v4, second_v6].map(|address| address.parse::<SocketAddr>().unwrap())
    );
}

#[tokio::test]
async fn socket_connector_can_pass_a_refusal_before_ssh() {
    use tokio::net::{TcpListener, TcpSocket, TcpStream};

    // Hold a bound but non-listening loopback port to make refusal deterministic.
    let refused = TcpSocket::new_v4().unwrap();
    refused.bind("127.0.0.1:0".parse().unwrap()).unwrap();
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let available = listener.local_addr().unwrap();
    let candidates = [refused.local_addr().unwrap(), available];
    let stream = tokio::time::timeout(Duration::from_secs(2), TcpStream::connect(&candidates[..]))
        .await
        .unwrap()
        .unwrap();
    assert_eq!(stream.peer_addr().unwrap(), available);
    // No SSH handshake, authentication, external address, or tailnet is involved.
}

struct Notice(tokio::sync::mpsc::UnboundedSender<String>);

impl TailscaleCheck for Notice {
    fn require_login(&self, token: String) {
        self.0.send(token).unwrap();
    }
}

#[test]
fn check_stays_bound_to_one_live_attempt() {
    RUNTIME.block_on(async {
        let (routes, lease) = tokio::sync::watch::channel(Some("active".into()));
        let (events, mut receive) = tokio::sync::mpsc::unbounded_channel();
        let prompt = || Box::new(Notice(events.clone())) as Box<dyn TailscaleCheck>;
        let (mut banners, attempt) = check();
        banners.receive(RECORD);
        assert!(banners.send.is_some()); // A pre-auth check is ignored, not queued.
        let permit = async {
            banners.receive(RECORD);
            banners.receive(RECORD);
            assert!(banners.send.is_none());
            assert_eq!(receive.recv().await.as_deref(), Some("000000000000"));
            Ok(client::AuthResult::Success)
        };
        let checked = wait(permit, attempt, prompt(), &lease, "active");
        assert!(
            tokio::time::timeout(Duration::from_secs(1), checked)
                .await
                .unwrap()
                .unwrap()
                .success()
        );
        assert!(receive.try_recv().is_err());

        // An immediate decision wins even if a banner was queued during its poll.
        let (mut banners, attempt) = check();
        assert!(
            wait(
                async {
                    banners.receive(RECORD);
                    Ok(client::AuthResult::Success)
                },
                attempt,
                prompt(),
                &lease,
                "active"
            )
            .await
            .unwrap()
            .success()
        );
        assert!(receive.try_recv().is_err());
        assert!(!banners.armed.load(Ordering::Acquire));

        // Even a switch away and back invalidates a late challenge.
        let (mut banners, attempt) = check();
        let late = async {
            routes.send_replace(None);
            routes.send_replace(Some("active".into()));
            banners.receive(RECORD);
            std::future::pending().await
        };
        assert!(matches!(
            wait(late, attempt, prompt(), &lease, "active").await,
            Err(Trust)
        ));
        assert!(receive.try_recv().is_err());
        assert!(!banners.armed.load(Ordering::Acquire));
    });
}

#[tokio::test]
async fn inactive_and_cancelled_attempts_do_not_leave_an_armed_banner() {
    let (_routes, lease) = tokio::sync::watch::channel(Some("active".into()));
    let (events, mut receive) = tokio::sync::mpsc::unbounded_channel();
    let (mut banners, attempt) = check();
    assert!(matches!(
        wait(
            std::future::pending(),
            attempt,
            Box::new(Notice(events.clone())),
            &lease,
            "other"
        )
        .await,
        Err(Trust)
    ));
    banners.receive(RECORD);
    assert!(banners.send.is_some());

    let (mut banners, attempt) = check();
    let (started, ready) = oneshot::channel();
    let work = tokio::spawn(async move {
        let pending = async {
            started.send(()).unwrap();
            std::future::pending().await
        };
        wait(pending, attempt, Box::new(Notice(events)), &lease, "active").await
    });
    ready.await.unwrap();
    work.abort();
    assert!(work.await.unwrap_err().is_cancelled());
    banners.receive(RECORD);
    assert!(banners.send.is_some());
    assert!(receive.try_recv().is_err());
}
