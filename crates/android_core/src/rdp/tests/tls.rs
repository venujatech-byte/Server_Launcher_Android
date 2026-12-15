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

fn fixture() -> (TlsAcceptor, [u8; 32]) {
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
    let server = ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .unwrap()
        .with_no_client_auth()
        .with_single_cert(vec![cert], key)
        .unwrap();
    (TlsAcceptor::from(Arc::new(server)), pin)
}

#[tokio::test]
#[ignore = "Runs OpenSSL 3 to create a disposable test leaf in memory"]
async fn synthetic_pinned_tls() {
    let (acceptor, pin) = fixture();
    for mode in [Nla, XrdpTls] {
        for good in [false, true] {
            let (client, mut peer) = io::duplex(32768);
            let mut request = login(mode);
            request.pin = pin;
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
                let mut first = [0; 256];
                let n = tls.read(&mut first).await.unwrap_or(0);
                if good {
                    assert!(n > 8);
                    // CredSSP TSRequest or X.224/MCS. No challenge or real login.
                    assert_eq!(
                        first[0],
                        match mode {
                            Nla => 0x30,
                            XrdpTls => 0x03,
                        }
                    );
                } else {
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
