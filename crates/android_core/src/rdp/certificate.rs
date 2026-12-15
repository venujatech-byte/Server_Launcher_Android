//! One reviewed endpoint, one connection. The independently obtained full leaf
//! digest is the trust anchor, not the tunnel's address or an untrusted issuer.
//! rustls still requires the server to prove possession of the matching key.
use sha2::{Digest, Sha256};
use std::sync::Arc;
use tokio_rustls::rustls::{
    CertificateError, ClientConfig, DigitallySignedStruct, Error, SignatureScheme,
    client::{
        Resumption,
        danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier},
    },
    crypto::{self, WebPkiSupportedAlgorithms},
    pki_types::{CertificateDer, ServerName, UnixTime},
    server::ParsedCertificate,
};
use x509_cert::{
    Certificate,
    der::{
        Decode,
        oid::{ObjectIdentifier, db::rfc5280::ID_KP_SERVER_AUTH},
    },
    ext::pkix::{BasicConstraints, ExtendedKeyUsage, KeyUsage},
};

// Select the same Android-compatible provider for TLS and for signature checks.
// rustls 0.23.48 marked ring deprecated because it does not offer post-quantum KX.
#[expect(
    deprecated,
    reason = "Android ships ring; no alternate provider or PQ assumption"
)]
fn provider() -> crypto::CryptoProvider {
    crypto::ring::default_provider()
}

// RDS accepts serverAuth and the Microsoft Remote Desktop Authentication EKU.
const REMOTE_DESKTOP: ObjectIdentifier = ObjectIdentifier::new_unwrap("1.3.6.1.4.1.311.54.1.2");

fn server_usage(usage: ExtendedKeyUsage) -> bool {
    usage.0.contains(&ID_KP_SERVER_AUTH) || usage.0.contains(&REMOTE_DESKTOP)
}

#[derive(Debug)]
struct Pinned {
    expected: [u8; 32],
    algorithms: WebPkiSupportedAlgorithms,
}

pub(super) fn config(expected: [u8; 32]) -> Result<ClientConfig, Error> {
    if expected == [0; 32] {
        return Err(CertificateError::ApplicationVerificationFailure.into());
    }
    let provider = provider();
    let verifier = Pinned {
        expected,
        algorithms: provider.signature_verification_algorithms,
    };
    let mut tls = ClientConfig::builder_with_provider(Arc::new(provider))
        .with_safe_default_protocol_versions()?
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(verifier))
        .with_no_client_auth();
    tls.resumption = Resumption::disabled();
    Ok(tls)
}

// CredSSP binds to the raw subjectPublicKey BIT STRING, not the SPKI container.
// Call only on the leaf from the completed, pinned TLS handshake.
pub(super) fn public_key(der: &[u8]) -> Option<Vec<u8>> {
    Certificate::from_der(der)
        .ok()?
        .tbs_certificate()
        .subject_public_key_info()
        .subject_public_key
        .as_bytes()
        .filter(|key| !key.is_empty())
        .map(<[u8]>::to_vec)
}

fn validate(der: &CertificateDer<'_>, now: UnixTime) -> Result<(), Error> {
    use CertificateError::{BadEncoding, Expired, InvalidPurpose, NotValidYet};

    ParsedCertificate::try_from(der)?;
    let cert = Certificate::from_der(der.as_ref()).map_err(|_| BadEncoding)?;
    let leaf = cert.tbs_certificate();
    if cert.signature_algorithm() != leaf.signature()
        || cert.signature().as_bytes().is_none_or(<[u8]>::is_empty)
        || leaf
            .subject_public_key_info()
            .subject_public_key
            .as_bytes()
            .is_none_or(<[u8]>::is_empty)
    {
        return Err(BadEncoding.into());
    }
    let validity = leaf.validity();
    if now.as_secs() < validity.not_before.to_unix_duration().as_secs() {
        return Err(NotValidYet.into());
    }
    if now.as_secs() > validity.not_after.to_unix_duration().as_secs() {
        return Err(Expired.into());
    }
    // Windows and xrdp may use self-signed leaves without usage extensions.
    // Never accept an explicit incompatible purpose, duplicate usages or a CA.
    if leaf
        .get_extension::<BasicConstraints>()
        .map_err(|_| BadEncoding)?
        .is_some_and(|(_, c)| c.ca)
        || leaf
            .get_extension::<KeyUsage>()
            .map_err(|_| BadEncoding)?
            .is_some_and(|(_, k)| !k.digital_signature())
        || leaf
            .get_extension::<ExtendedKeyUsage>()
            .map_err(|_| BadEncoding)?
            .is_some_and(|(_, k)| !server_usage(k))
    {
        return Err(InvalidPurpose.into());
    }
    Ok(())
}

impl ServerCertVerifier for Pinned {
    fn verify_server_cert(
        &self,
        leaf: &CertificateDer<'_>,
        _: &[CertificateDer<'_>],
        _: &ServerName<'_>,
        _: &[u8],
        now: UnixTime,
    ) -> Result<ServerCertVerified, Error> {
        if Sha256::digest(leaf.as_ref()).as_slice() != self.expected {
            return Err(CertificateError::ApplicationVerificationFailure.into());
        }
        validate(leaf, now)?;
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        leaf: &CertificateDer<'_>,
        proof: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        crypto::verify_tls12_signature(message, leaf, proof, &self.algorithms)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        leaf: &CertificateDer<'_>,
        proof: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        crypto::verify_tls13_signature(message, leaf, proof, &self.algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.algorithms.supported_schemes()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;
    use tokio_rustls::rustls::{internal::msgs::codec::Codec, pki_types::pem::PemObject};

    // Synthetic P-256 leaf, valid 2025-01-01 to 2035-01-01 UTC, and a detached
    // signature of "offline TLS proof". Only public fixture material is retained.
    const PEM: &[u8] = b"-----BEGIN CERTIFICATE-----
MIIBRzCB7qADAgECAgEBMAoGCCqGSM49BAMCMBoxGDAWBgNVBAMMD29mZmxpbmUu
aW52YWxpZDAeFw0yNTAxMDEwMDAwMDBaFw0zNTAxMDEwMDAwMDBaMBoxGDAWBgNV
BAMMD29mZmxpbmUuaW52YWxpZDBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABJRD
Kxi/KIisjlXB9gZ8dcdiE33tBgF7vTIkmAfFHjlVjsNBliIj38HSi3sf5EW5lWsD
4s6t0EAxJCvMKLEE0LGjJTAjMAwGA1UdEwEB/wQCMAAwEwYDVR0lBAwwCgYIKwYB
BQUHAwEwCgYIKoZIzj0EAwIDSAAwRQIgMm8gdZ3ahdsTsrWOB74rFiEoNCVgzfVv
Lz1/2Y4fdgICIQDYetJbIaQvhaq8z9Dxa0G+0p3tLfdWwL8OtZEBFGqilA==
-----END CERTIFICATE-----
";
    const PIN: [u8; 32] = *b"\xba\xec\x48\x3a\xe2\x1b\x60\xa7\x10\xfa\xa4\xc2\x4c\xae\x81\xac\
        \x21\x09\x70\x0c\x87\x49\xdd\x56\xd5\xcc\x33\xeb\x41\xbb\xeb\xce";
    const PROOF: &[u8] = b"\x04\x03\x00\x47\x30\x45\x02\x21\x00\xed\x58\x4e\x0e\xda\xaa\xcc\
        \xeb\x48\xef\xcf\x83\xc6\xc4\xb8\x36\xb4\x9a\xd9\xe9\x66\xf2\xb5\
        \x09\x19\xda\x05\x8e\xfd\x18\x5d\x39\x02\x20\x7d\x70\xe4\x77\x12\
        \x37\x95\x24\x51\x22\xc0\xe0\x4b\x33\x61\x11\x49\xb2\x1a\x1d\x41\
        \x8a\x0d\x14\xf0\xed\x36\x28\xca\x77\xe4\x39";

    fn verifier(expected: [u8; 32]) -> Pinned {
        Pinned {
            expected,
            algorithms: provider().signature_verification_algorithms,
        }
    }

    fn check(
        der: &CertificateDer<'_>,
        pin: [u8; 32],
        time: u64,
    ) -> Result<ServerCertVerified, Error> {
        verifier(pin).verify_server_cert(
            der,
            &[],
            &ServerName::try_from("offline.invalid").unwrap(),
            &[],
            UnixTime::since_unix_epoch(Duration::from_secs(time)),
        )
    }

    #[test]
    fn pins_the_whole_leaf_and_checks_both_validity_bounds() {
        let leaf = CertificateDer::from_pem_slice(PEM).unwrap();
        const START: u64 = 1_735_689_600;
        const END: u64 = 2_051_222_400;
        assert!(config(PIN).is_ok() && config([0; 32]).is_err());
        assert!(check(&leaf, PIN, START).is_ok() && check(&leaf, PIN, END).is_ok());
        assert!(matches!(
            check(&leaf, PIN, START - 1),
            Err(Error::InvalidCertificate(CertificateError::NotValidYet))
        ));
        assert!(matches!(
            check(&leaf, PIN, END + 1),
            Err(Error::InvalidCertificate(CertificateError::Expired))
        ));
        let mut wrong = PIN;
        wrong[31] ^= 1;
        assert!(check(&leaf, wrong, START).is_err());
        let key = public_key(leaf.as_ref()).unwrap();
        assert_eq!(
            Sha256::digest(&key).as_slice(),
            b"\x66\xb6\xf8\xd3\xb1\x9a\xe2\xf9\x0d\x85\x62\x01\xff\x01\x8b\x45\
        \xc9\x66\x03\xc2\xbc\x17\x86\x66\x90\x5a\x87\x3c\x8c\x43\x91\x9d"
        );
        assert!(check(&leaf, Sha256::digest(&key).into(), START).is_err());
    }

    #[test]
    fn matching_hash_does_not_authorize_malformed_der_or_client_only_keys() {
        let leaf = CertificateDer::from_pem_slice(PEM).unwrap();
        let truncated = &leaf.as_ref()[..leaf.len() - 1];
        assert!(public_key(truncated).is_none());
        assert!(
            check(
                &CertificateDer::from(truncated),
                Sha256::digest(truncated).into(),
                1_800_000_000
            )
            .is_err()
        );
        let mut bytes = leaf.to_vec();
        let usage = b"\x06\x08\x2b\x06\x01\x05\x05\x07\x03\x01";
        let index = bytes.windows(usage.len()).position(|w| w == usage).unwrap();
        bytes[index + usage.len() - 1] = 2;
        let pin = Sha256::digest(&bytes).into();
        assert!(matches!(
            check(&CertificateDer::from(bytes), pin, 1_800_000_000),
            Err(Error::InvalidCertificate(CertificateError::InvalidPurpose))
        ));
    }

    #[test]
    fn rds_specific_purpose_is_supported_but_unrelated_usage_is_not() {
        let rds = ObjectIdentifier::new_unwrap("1.3.6.1.4.1.311.54.1.2");
        assert!(server_usage(ExtendedKeyUsage(vec![rds])));
        let code_signing = ObjectIdentifier::new_unwrap("1.3.6.1.5.5.7.3.3");
        assert!(!server_usage(ExtendedKeyUsage(vec![code_signing])));
    }

    #[test]
    fn both_tls_versions_require_real_proof_not_just_a_matching_certificate() {
        let leaf = CertificateDer::from_pem_slice(PEM).unwrap();
        let proof = DigitallySignedStruct::read_bytes(PROOF).unwrap();
        let pinned = verifier(PIN);
        assert!(pinned.supported_verify_schemes().contains(&proof.scheme));
        for verify in [
            Pinned::verify_tls12_signature,
            Pinned::verify_tls13_signature,
        ] {
            assert!(verify(&pinned, b"offline TLS proof", &leaf, &proof).is_ok());
            assert!(verify(&pinned, b"changed transcript", &leaf, &proof).is_err());
        }
    }
}
