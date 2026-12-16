use super::*;

const CHECK: &str = "# Tailscale SSH requires an additional check.\r\n# To authenticate, visit: https://login.tailscale.com/a/000000000000\r\n";

#[test]
fn only_canonical_check_can_trigger_a_login() {
    assert_eq!(login_token(CHECK), Some("000000000000"));
    assert_eq!(login_token(&CHECK.replace('\r', "")), Some("000000000000"));
    for (from, to) in [
        ("https:", "http:"),
        (".com/", ".com.other.example/"),
        (".com/", ".com@other.example/"),
        (".com/", ".com:443/"),
        ("/a/", "/login/"),
        ("000000000000", "authorize"),
        ("000000000000", "123456789"),
        ("000000000000", "0123456789aB"),
        ("000000000000", "000000000000/next"),
        ("000000000000", "000000000000?more"),
        ("000000000000", "000000000000#"),
        ("000000000000", "000000000000%20"),
        ("000000000000", "000000000000\0"),
        ("000000000000", "000000000000\u{202e}"),
        ("Tailscale SSH", "Demo SSH"),
    ] {
        assert!(login_token(&CHECK.replace(from, to)).is_none());
    }
    assert!(login_token(&CHECK.repeat(2)).is_none());
    assert!(login_token(&CHECK.replace("000000000000", &"a".repeat(65))).is_none());
    assert!(login_token(&format!("{}{}", "\n".repeat(513), CHECK)).is_none());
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
        let mut verify = Verify::require_pin(true, Some("pin".into())).unwrap();
        let (send, notice) = oneshot::channel();
        verify.notice = Some(send);
        verify.banner("unrelated");
        assert!(verify.notice.is_some());
        verify.banner(CHECK);
        verify.banner(CHECK);
        assert!(verify.notice.is_none());
        let permit = async {
            assert_eq!(receive.recv().await.as_deref(), Some("000000000000"));
            Ok(client::AuthResult::Success)
        };
        let prompt = || Box::new(Notice(events.clone())) as Box<dyn TailscaleCheck>;
        let checked = wait(permit, notice, prompt(), &lease, "active");
        assert!(
            tokio::time::timeout(Duration::from_secs(1), checked)
                .await
                .unwrap()
                .unwrap()
                .success()
        );

        // An already-approved connection never needs a browser.
        let (send, notice) = oneshot::channel();
        verify.notice = Some(send);
        verify.banner(CHECK);
        assert!(
            wait(
                async { Ok(client::AuthResult::Success) },
                notice,
                prompt(),
                &lease,
                "active"
            )
            .await
            .unwrap()
            .success()
        );
        assert!(receive.try_recv().is_err());

        // Even a switch away and back invalidates a late challenge.
        let (send, notice) = oneshot::channel();
        verify.notice = Some(send);
        verify.banner(CHECK);
        routes.send_replace(None);
        routes.send_replace(Some("active".into()));
        assert!(matches!(
            wait(std::future::pending(), notice, prompt(), &lease, "active").await,
            Err(Trust)
        ));
        assert!(receive.try_recv().is_err());
    });
}
