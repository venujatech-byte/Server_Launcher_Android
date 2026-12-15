use crate::store::VaultError::{self, Locked};
use jni::{
    JNIEnv, JavaVM,
    objects::{GlobalRef, JByteArray, JObject, JValue},
};
use std::sync::OnceLock;
use zeroize::Zeroizing;

static BRIDGE: OnceLock<(JavaVM, GlobalRef)> = OnceLock::new();

pub fn register(env: &JNIEnv, storage: &JObject) -> Option<()> {
    if BRIDGE.get().is_none() {
        BRIDGE
            .set((env.get_java_vm().ok()?, env.new_global_ref(storage).ok()?))
            .ok()?;
    }
    Some(())
}

type Output = (Vec<u8>, Zeroizing<Vec<u8>>);

pub fn crypt(id: &str, iv: &[u8], bytes: &[u8]) -> Result<Output, VaultError> {
    let (vm, storage) = BRIDGE.get().ok_or(Locked)?;
    let mut env = vm.attach_current_thread().map_err(|_| Locked)?;
    let result = env.with_local_frame(12, |env| -> jni::errors::Result<Output> {
        let nonce = env.byte_array_from_slice(iv)?;
        let cipher = env
            .call_method(
                storage,
                "gate",
                "([B)Ljavax/crypto/Cipher;",
                &[JValue::Object(&nonce)],
            )?
            .l()?;
        let aad = env.byte_array_from_slice(id.as_bytes())?;
        env.call_method(&cipher, "updateAAD", "([B)V", &[JValue::Object(&aad)])?;
        let input = env.byte_array_from_slice(bytes)?;
        let result = env.call_method(&cipher, "doFinal", "([B)[B", &[JValue::Object(&input)]);
        if result.is_err() {
            env.exception_clear()?;
        }
        if iv.is_empty() {
            env.set_byte_array_region(&input, 0, &vec![0; bytes.len()])?;
        }
        let result = JByteArray::from(result?.l()?);
        let data = Zeroizing::new(env.convert_byte_array(&result)?);
        if !iv.is_empty() {
            env.set_byte_array_region(&result, 0, &vec![0; data.len()])?;
        }
        let actual = JByteArray::from(env.call_method(&cipher, "getIV", "()[B", &[])?.l()?);
        Ok((env.convert_byte_array(&actual)?, data))
    });
    if env.exception_check().unwrap_or(true) {
        let _ = env.exception_clear();
        return Err(Locked);
    }
    result.map_err(|_| Locked)
}
