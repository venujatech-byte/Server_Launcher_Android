//! RFC 9106 second recommended Argon2id profile. One in-flight KDF across
//! document import, export, unlock and rotation bounds the process working set.
use super::*;
use argon2::{Algorithm, Argon2, Block, Params, Version};

static DERIVING: Mutex<()> = Mutex::new(());

pub(super) fn derive(
    password: &[u8],
    salt: &[u8],
    hardware_secret: Option<&Key>,
) -> Result<Key, VaultError> {
    if salt.len() != 16
        || password.len() > 512
        || !std::str::from_utf8(password)
            .is_ok_and(|v| v.trim().chars().count() >= 12 && !v.contains(char::is_control))
    {
        return Err(Invalid);
    }
    let _limit = DERIVING.lock().map_err(|_| Locked)?;
    let params = Params::new(65_536, 3, 4, Some(32)).map_err(|_| Locked)?;
    // The default alloc-backed helper frees its scratch allocation without
    // clearing its contents. Own the memory explicitly on all exit paths.
    let mut blocks = Zeroizing::new(Vec::<Block>::new());
    blocks
        .try_reserve_exact(params.block_count())
        .map_err(|_| Locked)?;
    blocks.resize_with(params.block_count(), Block::default);
    let kdf = match hardware_secret {
        Some(secret) => {
            Argon2::new_with_secret(&secret[..], Algorithm::Argon2id, Version::V0x13, params)
                .map_err(|_| Locked)?
        }
        None => Argon2::new(Algorithm::Argon2id, Version::V0x13, params),
    };
    let mut key = Zeroizing::new([0; 32]);
    kdf.hash_password_into_with_memory(password, salt, key.as_mut(), blocks.as_mut_slice())
        .map_err(|_| Locked)?;
    Ok(key)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compatible_with_portable_v1_but_device_keys_are_distinct() {
        let pass = b"synthetic test passphrase";
        let salt = [4; 16];
        let mut original = [0; 32];
        Argon2::new(
            Algorithm::Argon2id,
            Version::V0x13,
            Params::new(65_536, 3, 4, Some(32)).unwrap(),
        )
        .hash_password_into(pass, &salt, &mut original)
        .unwrap();
        assert_eq!(derive(pass, &salt, None).unwrap()[..], original);
        assert_ne!(
            derive(pass, &salt, Some(&Zeroizing::new([7; 32]))).unwrap()[..],
            original
        );
        assert!(derive(pass, &[], None).is_err());
        assert!(derive(&[b'A'; 513], &salt, None).is_err());
        assert!(derive(b"weak         ", &salt, None).is_err());
        assert!(derive(b"long but\nhas controls", &salt, None).is_err());
    }
}
