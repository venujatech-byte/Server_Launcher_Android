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

    pub(super) fn has_password(&self) -> bool {
        self.protected
            .as_ref()
            .map_or(self.password.is_some(), |p| p.identity.has_password)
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
        self.docker_read_sudo = false;
        Ok(())
    }
}

pub(super) fn generate(name: &str) -> Result<PrivateKey, VaultError> {
    let seed = Zeroizing::new(random::<32>()?);
    PrivateKey::new(Ed25519Keypair::from_seed(&seed).into(), name).map_err(|_| Invalid)
}

fn duplicate_descriptor(fd: i32) -> Result<fs::File, VaultError> {
    use std::os::fd::FromRawFd;
    if fd < 3 {
        return Err(Invalid);
    }
    // Duplicate the picker descriptor while the Android caller still owns it.
    let copy = unsafe { libc::fcntl(fd, libc::F_DUPFD_CLOEXEC, 3) };
    if copy < 0 {
        return Err(Invalid);
    }
    Ok(unsafe { fs::File::from_raw_fd(copy) })
}

pub(super) fn read_descriptor(fd: i32) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    use std::io::Read;
    let mut bytes = Zeroizing::new(Vec::with_capacity(65537));
    duplicate_descriptor(fd)?
        .take(65537)
        .read_to_end(&mut bytes)
        .map_err(|_| Invalid)?;
    if bytes.is_empty() || bytes.len() > 65536 {
        return Err(Invalid);
    }
    Ok(bytes)
}

const PASSWORD_FILE_LIMIT: usize = SSH_PASSWORD_LIMIT + 2;

fn password_document(bytes: &[u8]) -> Result<&str, VaultError> {
    let line = bytes
        .strip_suffix(b"\r\n")
        .or_else(|| bytes.strip_suffix(b"\n"))
        .unwrap_or(bytes);
    typed_ssh_password(line)
}

pub(super) fn read_password_descriptor(fd: i32) -> Result<Zeroizing<String>, VaultError> {
    use std::os::unix::fs::FileExt;
    let file = duplicate_descriptor(fd)?;
    let info = file.metadata().map_err(|_| Invalid)?;
    if !info.is_file() || info.len() > PASSWORD_FILE_LIMIT as u64 {
        // Pipes/streams have no finite file size and may wait for more bytes.
        return Err(Invalid);
    }
    let mut bytes = Zeroizing::new([0; PASSWORD_FILE_LIMIT + 1]);
    let mut size = 0;
    loop {
        let read = file
            .read_at(&mut bytes[size..], size as u64)
            .map_err(|_| Invalid)?;
        if read == 0 {
            break;
        }
        size += read;
        if size > PASSWORD_FILE_LIMIT {
            return Err(Invalid);
        }
    }
    Ok(Zeroizing::new(
        password_document(&bytes[..size])?.to_owned(),
    ))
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

#[test]
fn typed_and_single_line_files_preserve_literal_secrets_and_reject_invalid_input() {
    for valid in [" ", "  café 東京  ", &"a".repeat(SSH_PASSWORD_LIMIT)] {
        assert_eq!(typed_ssh_password(valid.as_bytes()).unwrap(), valid);
        assert_eq!(password_document(valid.as_bytes()).unwrap(), valid);
        assert_eq!(
            password_document(format!("{valid}\n").as_bytes()).unwrap(),
            valid
        );
        assert_eq!(
            password_document(format!("{valid}\r\n").as_bytes()).unwrap(),
            valid
        );
    }
    for invalid in [
        b"".as_slice(),
        b"\r\n",
        b"a\nb",
        b"x\n\n",
        b"\tx",
        b"x\r",
        b"x\0",
        &[0xff],
        &vec![b'x'; SSH_PASSWORD_LIMIT + 1],
    ] {
        assert!(password_document(invalid).is_err());
    }
    assert!(typed_ssh_password(b"a\r\n").is_err());
}

#[test]
fn password_descriptor_is_bounded_and_seek_independent() {
    use std::{
        io::{Seek, Write},
        os::fd::AsRawFd,
    };
    let mut doc = tempfile::tempfile().unwrap();
    doc.write_all(b"  fixture  \r\n").unwrap();
    assert_eq!(doc.stream_position().unwrap(), 13);
    assert_eq!(
        read_password_descriptor(doc.as_raw_fd()).unwrap().as_str(),
        "  fixture  "
    );
    assert_eq!(doc.stream_position().unwrap(), 13);
    doc.set_len((PASSWORD_FILE_LIMIT + 1) as u64).unwrap();
    assert!(read_password_descriptor(doc.as_raw_fd()).is_err());
    let directory = tempfile::tempdir().unwrap();
    let folder = fs::File::open(directory.path()).unwrap();
    assert!(read_password_descriptor(folder.as_raw_fd()).is_err());
    assert!(read_password_descriptor(-1).is_err());
}
