//! Linux host, OpenSSL 3, no sockets, account or key files:
//! cargo test --offline --locked --lib synthetic_pinned_tls -- --ignored
use super::*;
use sha2::{Digest, Sha256};
use std::process::Command;
use tokio_rustls::{
    TlsAcceptor,
    rustls::{
        ServerConfig,
        pki_types::{CertificateDer, PrivateKeyDer, pem::PemObject},
    },
};

fn fixture(send_tickets: bool) -> (TlsAcceptor, [u8; 32]) {
    // Both objects travel over an anonymous pipe and are discarded on exit.
    let pair = Command::new("openssl")
        .env("OPENSSL_CONF", "/dev/null")
        .args(
            "req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 \
            -noenc -days 1 -subj /CN=offline.invalid \
            -addext basicConstraints=critical,CA:FALSE -addext extendedKeyUsage=serverAuth \
            -addext keyUsage=critical,digitalSignature -keyout - -out -"
                .split_ascii_whitespace(),
        )
        .output()
        .expect("OpenSSL 3 is required for this optional test");
    let pem = Zeroizing::new(pair.stdout);
    assert!(pair.status.success());
    let cert = CertificateDer::from_pem_slice(&pem).unwrap();
    let pin = Sha256::digest(cert.as_ref()).into();
    let key = PrivateKeyDer::from_pem_slice(&pem).unwrap();
    let provider = certificate::config(pin).unwrap().crypto_provider().clone();
    let mut server = ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .unwrap()
        .with_no_client_auth()
        .with_single_cert(vec![cert], key)
        .unwrap();
    if !send_tickets {
        // A credential-free probe exits as soon as TLS is verified. Do not
        // send asynchronous session tickets after its orderly TLS close.
        server.send_tls13_tickets = 0;
    }
    (TlsAcceptor::from(Arc::new(server)), pin)
}

const SNAPSHOT: &[u8] = b"fixture-only-payload";

// Read the full first protected message. In TLS-only mode, only channel
// names may be visible before the user signs in, never the file or its alias.
async fn first_message(tls: &mut (impl io::AsyncRead + Unpin), mode: RdpSecurity, sharing: bool) {
    use ironrdp::{
        connector::sspi::credssp::TsRequest,
        pdu::{mcs::ConnectInitial, x224::X224Data},
    };

    let mut first = [0; 4096];
    tls.read_exact(&mut first[..4]).await.unwrap();
    let length = match mode {
        Nla => TsRequest::read_length(&first[..4]).unwrap(),
        XrdpTls => usize::from(u16::from_be_bytes([first[2], first[3]])),
    };
    assert!((9..=first.len()).contains(&length));
    tls.read_exact(&mut first[4..length]).await.unwrap();
    let message = &first[..length];
    for text in [SNAPSHOT, b"SHARED", b"Shared.bin"] {
        let wide: Vec<_> = text.iter().flat_map(|&byte| [byte, 0]).collect();
        assert!(!message.windows(text.len()).any(|w| w == text));
        assert!(!message.windows(wide.len()).any(|w| w == wide));
    }
    if mode == XrdpTls {
        let request = decode::<X224<X224Data<'_>>>(message).unwrap().0;
        let gcc = decode::<ConnectInitial>(&request.data).unwrap();
        let channels = gcc.channel_names().unwrap_or_default();
        let mut names: Vec<_> = channels
            .iter()
            .map(|channel| channel.name.as_str().unwrap())
            .collect();
        names.sort_unstable();
        if sharing {
            // The second channel is a no-format stub, not audio consent.
            assert_eq!(names, ["rdpdr", "rdpsnd"]);
        } else {
            assert!(names.is_empty());
        }
    } else {
        assert_eq!(message[0], 0x30); // CredSSP only
    }
}

#[tokio::test]
#[ignore = "Runs OpenSSL 3 to create a disposable test leaf in memory"]
async fn synthetic_pinned_tls() {
    let (acceptor, pin) = fixture(true);
    for mode in [Nla, XrdpTls] {
        for (good, sharing) in [(false, false), (false, true), (true, false), (true, true)] {
            let (client, mut peer) = io::duplex(32768);
            let mut request = login(mode);
            request.pin = pin;
            request.shared_file = sharing.then(|| Zeroizing::new(SNAPSHOT.to_vec()));
            assert!(request.audio.is_none());
            if !good {
                request.pin[15] ^= 0x80;
            }
            let server = async {
                peer.read_exact(&mut [0; 19]).await.unwrap();
                let response = X224(ConnectionConfirm::Response {
                    flags: ResponseFlags::empty(),
                    protocol: match mode {
                        Nla => Protocol::HYBRID_EX,
                        XrdpTls => Protocol::SSL,
                    },
                });
                peer.write_all(&encode_vec(&response).unwrap())
                    .await
                    .unwrap();
                let Ok(mut tls) = acceptor.accept(peer).await else {
                    assert!(!good);
                    return;
                };
                if good {
                    first_message(&mut tls, mode, sharing).await;
                } else {
                    let n = tls.read(&mut [0; 1]).await.unwrap_or(0);
                    assert_eq!(n, 0, "No application bytes are allowed on a pin mismatch");
                }
            };
            let (outcome, ()) = timeout(Duration::from_secs(3), async {
                tokio::join!(handshake::connect(client, request), server)
            })
            .await
            .unwrap();
            if good {
                assert!(matches!(outcome, Err(Failed | Permission)));
            } else {
                assert!(matches!(outcome, Err(Trust)));
            }
        }
    }
}

#[tokio::test]
#[ignore = "Runs OpenSSL 3 to create a disposable test leaf in memory"]
async fn transport_probe_verifies_leaf_without_sending_any_login() {
    let (acceptor, pin) = fixture(false);
    for mode in [Nla, XrdpTls] {
        for good in [true, false] {
            let (client, mut peer) = io::duplex(32_768);
            let mut expected = pin;
            if !good {
                expected[0] ^= 1;
            }
            let server = async {
                peer.read_exact(&mut [0; 19]).await.unwrap();
                let response = X224(ConnectionConfirm::Response {
                    flags: ResponseFlags::empty(),
                    protocol: match mode {
                        Nla => Protocol::HYBRID_EX,
                        XrdpTls => Protocol::SSL,
                    },
                });
                peer.write_all(&encode_vec(&response).unwrap())
                    .await
                    .unwrap();
                match acceptor.accept(peer).await {
                    Ok(mut tls) => assert_eq!(tls.read(&mut [0; 1]).await.unwrap_or(0), 0),
                    Err(error) => assert!(!good, "pinned fixture failed: {error:?}"),
                }
            };
            let (outcome, ()) = timeout(Duration::from_secs(3), async {
                tokio::join!(handshake::test_transport(client, mode, expected), server)
            })
            .await
            .unwrap();
            assert!(matches!(
                (good, outcome),
                (true, Ok(())) | (false, Err(Trust))
            ));
        }
    }
}
