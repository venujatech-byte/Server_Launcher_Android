//! SSH keys and credentials: Keystore gate, generation and descriptor imports.
use super::*;
use russh::keys::{HashAlg, ssh_key::private::Ed25519Keypair};

impl Entry {
    pub(super) fn protect(&mut self) -> Result<(), VaultError> {
        if !self.config.unlock || self.protected.is_some() {
            return Ok(());
        }
        let identity = self.identity()?;
        let bytes =
            Zeroizing::new(serde_json::to_vec(&(&self.key, &self.password)).map_err(|_| Locked)?);
        let (iv, ciphertext) = crate::gate::crypt(&self.config.id, &[], &bytes)?;
        if iv.len() != 12 {
            return Err(Locked);
        }
        self.protected = Some(Protected {
            iv,
            ciphertext: ciphertext.to_vec(),
            identity,
        });
        self.key = None;
        self.password = None;
        Ok(())
    }

    pub(super) fn open_identity(&self) -> Result<Option<Zeroizing<Vec<u8>>>, VaultError> {
        let Some(p) = &self.protected else {
            return Ok(None);
        };
        if !self.config.unlock || p.iv.len() != 12 {
            return Err(Locked);
        }
        let (_, bytes) = crate::gate::crypt(&self.config.id, &p.iv, &p.ciphertext)?;
        Ok(Some(bytes))
    }

    pub(super) fn reveal(&mut self) -> Result<(), VaultError> {
        if let Some(bytes) = self.open_identity()? {
            (self.key, self.password) = serde_json::from_slice(&bytes).map_err(|_| Locked)?;
            self.protected = None;
        }
        Ok(())
    }

    pub(super) fn identity(&self) -> Result<Identity, VaultError> {
        if let Some(p) = &self.protected {
            return Ok(p.identity.clone());
        }
        let key = self
            .key
            .as_ref()
            .map(|k| PrivateKey::from_bytes(k))
            .transpose()
            .map_err(|_| Locked)?;
        let public = key.as_ref().map(PrivateKey::public_key);
        Ok(Identity {
            public_key: public
                .map(|p| p.to_openssh())
                .transpose()
                .map_err(|_| Locked)?,
            fingerprint: public.map(|p| p.fingerprint(HashAlg::Sha256).to_string()),
            has_password: self.password.is_some(),
        })
    }

    pub(super) fn put_key(&mut self, key: PrivateKey) -> Result<(), VaultError> {
        if self.key.is_some() || key.is_encrypted() || !key.algorithm().is_ed25519() {
            return Err(Invalid);
        }
        self.key = Some(key.to_bytes().map_err(|_| Invalid)?);
        Ok(())
    }
}

pub(super) fn generate(name: &str) -> Result<PrivateKey, VaultError> {
    let seed = Zeroizing::new(random::<32>()?);
    PrivateKey::new(Ed25519Keypair::from_seed(&seed).into(), name).map_err(|_| Invalid)
}

pub(super) fn read_descriptor(fd: i32) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    use std::{io::Read, os::fd::FromRawFd};
    if fd < 3 {
        return Err(Invalid);
    }
    // Duplicate the picker descriptor while the Android caller still owns it.
    let copy = unsafe { libc::fcntl(fd, libc::F_DUPFD_CLOEXEC, 3) };
    if copy < 0 {
        return Err(Invalid);
    }
    let file = unsafe { fs::File::from_raw_fd(copy) };
    let mut bytes = Zeroizing::new(Vec::with_capacity(65537));
    file.take(65537)
        .read_to_end(&mut bytes)
        .map_err(|_| Invalid)?;
    if bytes.is_empty() || bytes.len() > 65536 {
        return Err(Invalid);
    }
    Ok(bytes)
}

pub(super) fn decode(bytes: &[u8], passphrase: Option<&[u8]>) -> Result<PrivateKey, VaultError> {
    use russh::keys::ssh_key::Kdf;
    let key = PrivateKey::from_openssh(bytes).map_err(|_| Invalid)?;
    match (key.kdf(), passphrase) {
        (Kdf::None, None) if !key.is_encrypted() => Ok(key),
        (
            Kdf::Bcrypt {
                rounds: 1..=256,
                salt,
            },
            Some(pass),
        ) if salt.len() <= 64 => key.decrypt(single_line(pass)?).map_err(|_| Invalid),
        _ => Err(Invalid),
    }
}

#[test]
fn passphrase_import() {
    use russh::keys::ssh_key::{Cipher, Kdf, LineEnding};
    let key = generate("sample").unwrap();
    let enc = key
        .encrypt_with(
            Cipher::Aes256Ctr,
            Kdf::Bcrypt {
                salt: vec![7; 16],
                rounds: 1,
            },
            1234,
            "test",
        )
        .unwrap();
    let text = enc.to_openssh(LineEnding::LF).unwrap();
    assert!(decode(text.as_bytes(), None).is_err());
    assert!(decode(text.as_bytes(), Some(b"wrong")).is_err());
    assert_eq!(
        decode(text.as_bytes(), Some(b"test\n"))
            .unwrap()
            .public_key(),
        key.public_key()
    );
    assert!(single_line(b"a\nb").is_err());
}
