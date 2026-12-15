//! SLA2 never writes a recovery code, password, device secret or unwrapped
//! data key. Only Android's hardware-authenticated wrapper lives in backups.
//! The two independently replaceable slots are authenticated as one unit.
use super::*;

const FORMAT: &[u8; 4] = b"SLK\x01";
const LENGTH: usize = 16 + 24 + 32 + 16;
const BOTH: usize = FORMAT.len() + 2 * LENGTH;
const SIZE: usize = BOTH + 24 + 16;
const DEVICE: &str = "server-launcher-android-vault-v2";

#[derive(Clone, Copy)]
pub(super) enum Factor {
    Password,
    Recovery,
}

impl Factor {
    fn offset(self) -> usize {
        match self {
            Self::Password => FORMAT.len(),
            Self::Recovery => FORMAT.len() + LENGTH,
        }
    }

    fn label(self) -> &'static [u8] {
        match self {
            Self::Password => b"SLK1-password",
            Self::Recovery => b"SLK1-recovery",
        }
    }
}

pub(super) fn fresh() -> Result<([u8; HEADER], Key), VaultError> {
    let secret = Zeroizing::new(random::<32>()?);
    let (iv, sealed) = crate::gate::crypt(DEVICE, &[], &secret[..])?;
    if iv.len() != 12 || sealed.len() != 48 {
        return Err(Locked);
    }
    let mut header = [0; HEADER];
    header[..4].copy_from_slice(PROTECTED);
    header[4..16].copy_from_slice(&iv);
    header[16..].copy_from_slice(&sealed);
    if device(&header)? != secret {
        return Err(Locked);
    }
    Ok((header, secret))
}

pub(super) fn device(header: &[u8; HEADER]) -> Result<Key, VaultError> {
    if !header.starts_with(PROTECTED) {
        return Err(Locked);
    }
    let (iv, secret) = crate::gate::crypt(DEVICE, &header[4..16], &header[16..])?;
    if iv != header[4..16] || secret.len() != 32 {
        return Err(Locked);
    }
    let mut key = Zeroizing::new([0; 32]);
    key.copy_from_slice(&secret);
    Ok(key)
}

pub(super) fn generate() -> Result<Zeroizing<Vec<u8>>, VaultError> {
    const DIGITS: &[u8; 16] = b"0123456789ABCDEF";
    let bytes = Zeroizing::new(random::<16>()?);
    let mut code = Zeroizing::new(Vec::with_capacity(32));
    for b in bytes.iter() {
        code.push(DIGITS[(b >> 4) as usize]);
        code.push(DIGITS[(b & 15) as usize]);
    }
    Ok(code)
}

pub(super) fn normalize(input: &[u8]) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    if !(32..=64).contains(&input.len()) {
        return Err(Invalid);
    }
    let mut code = Zeroizing::new(Vec::with_capacity(input.len()));
    for &b in input {
        if b.is_ascii_hexdigit() {
            code.push(b.to_ascii_uppercase());
        } else if !matches!(b, b'-' | b' ') {
            return Err(Invalid);
        }
    }
    if code.len() != 32 {
        return Err(Invalid);
    }
    Ok(code)
}

#[derive(Clone, PartialEq)]
pub(super) struct Slots(pub [u8; SIZE]);

impl Slots {
    pub fn load(path: &Path) -> Result<Self, VaultError> {
        Self::parse(&files::read_bounded(path, SIZE)?)
    }

    pub fn parse(bytes: &[u8]) -> Result<Self, VaultError> {
        if !bytes.starts_with(FORMAT) {
            return Err(Locked);
        }
        Ok(Self(bytes.try_into().map_err(|_| Locked)?))
    }

    pub fn create(
        v: &Vault,
        secret: &Key,
        password: &[u8],
        recovery: &[u8],
    ) -> Result<Self, VaultError> {
        let mut slots = Self([0; SIZE]);
        slots.0[..FORMAT.len()].copy_from_slice(FORMAT);
        slots.wrap(v, secret, Factor::Password, password)?;
        slots.wrap(v, secret, Factor::Recovery, recovery)?;
        Ok(slots)
    }

    fn aad(&self, header: &[u8; HEADER]) -> Vec<u8> {
        [b"SLK1-index".as_slice(), header, &self.0[..BOTH]].concat()
    }

    pub fn authenticate(&self, header: &[u8; HEADER], key: &Key) -> Result<(), VaultError> {
        XChaCha20Poly1305::new((&**key).into())
            .decrypt(
                XNonce::from_slice(&self.0[BOTH..BOTH + 24]),
                Payload {
                    msg: &self.0[BOTH + 24..],
                    aad: &self.aad(header),
                },
            )
            .map_err(|_| Locked)?;
        Ok(())
    }

    pub fn wrap(
        &mut self,
        v: &Vault,
        secret: &Key,
        factor: Factor,
        value: &[u8],
    ) -> Result<(), VaultError> {
        let salt = random::<16>()?;
        let nonce = random::<24>()?;
        let wrapping = kdf::derive(value, &salt, Some(secret))?;
        let cipher = XChaCha20Poly1305::new((&*wrapping).into());
        let aad = [factor.label(), &v.header].concat();
        let sealed = cipher
            .encrypt(
                (&nonce).into(),
                Payload {
                    msg: &v.key[..],
                    aad: &aad,
                },
            )
            .map_err(|_| Write)?;
        let slot = &mut self.0[factor.offset()..factor.offset() + LENGTH];
        slot[..16].copy_from_slice(&salt);
        slot[16..40].copy_from_slice(&nonce);
        slot[40..].copy_from_slice(&sealed);
        let nonce = random::<24>()?;
        let tag = XChaCha20Poly1305::new((&*v.key).into())
            .encrypt(
                (&nonce).into(),
                Payload {
                    msg: &[],
                    aad: &self.aad(&v.header),
                },
            )
            .map_err(|_| Write)?;
        self.0[BOTH..BOTH + 24].copy_from_slice(&nonce);
        self.0[BOTH + 24..].copy_from_slice(&tag);
        // Reopen the exact serialized slot and authenticate the index before
        // exposing any candidate for review. Reuse this derivation only here.
        self.unwrap_slot(&v.header, factor, &wrapping)?;
        Ok(())
    }

    pub fn open(
        &self,
        header: &[u8; HEADER],
        secret: &Key,
        factor: Factor,
        value: &[u8],
    ) -> Result<Key, VaultError> {
        let salt = &self.0[factor.offset()..factor.offset() + 16];
        let wrapping = kdf::derive(value, salt, Some(secret))?;
        self.unwrap_slot(header, factor, &wrapping)
    }

    fn unwrap_slot(
        &self,
        header: &[u8; HEADER],
        factor: Factor,
        wrapping: &Key,
    ) -> Result<Key, VaultError> {
        let slot = &self.0[factor.offset()..factor.offset() + LENGTH];
        let opened = Zeroizing::new(
            XChaCha20Poly1305::new((&**wrapping).into())
                .decrypt(
                    XNonce::from_slice(&slot[16..40]),
                    Payload {
                        msg: &slot[40..],
                        aad: &[factor.label(), header].concat(),
                    },
                )
                .map_err(|_| Locked)?,
        );
        if opened.len() != 32 {
            return Err(Locked);
        }
        let mut key = Zeroizing::new([0; 32]);
        key.copy_from_slice(&opened);
        self.authenticate(header, &key)?;
        Ok(key)
    }
}
