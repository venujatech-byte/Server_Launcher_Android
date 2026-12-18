//! Capability check inside the Android isolated UID only. It opens and closes
//! one fresh PTY pair; it never creates a process, runs a shell, or opens a
//! caller-supplied path. A positive result is not proof of a Termux runtime.

fn allowed_slave(path: &[u8]) -> bool {
    path.strip_prefix(b"/dev/pts/").is_some_and(|name| {
        !name.is_empty() && name.len() <= 12 && name.iter().all(u8::is_ascii_digit)
    })
}

#[cfg(target_os = "android")]
fn inspect() -> jni::sys::jint {
    use std::{
        ffi::CStr,
        os::fd::{AsRawFd, FromRawFd, OwnedFd},
    };

    // This is a guard in addition to the Kotlin isolated-Sandbox check, not
    // a substitute for that check or proof of the SELinux domain.
    if unsafe { libc::getuid() } == 0 || unsafe { libc::getuid() != libc::geteuid() } {
        return -1;
    }
    let master = unsafe { libc::posix_openpt(libc::O_RDWR | libc::O_NOCTTY | libc::O_CLOEXEC) };
    if master < 0 {
        return 0;
    }
    let master = unsafe { OwnedFd::from_raw_fd(master) };
    if unsafe { libc::grantpt(master.as_raw_fd()) } != 0
        || unsafe { libc::unlockpt(master.as_raw_fd()) } != 0
    {
        return 1;
    }
    let mut path = [0 as libc::c_char; 48];
    if unsafe { libc::ptsname_r(master.as_raw_fd(), path.as_mut_ptr(), path.len()) } != 0 {
        return 1;
    }
    let bytes = path.map(|byte| byte as u8);
    let Ok(path) = CStr::from_bytes_until_nul(&bytes) else {
        return 1;
    };
    if !allowed_slave(path.to_bytes()) {
        return 1;
    }
    let slave = unsafe {
        libc::open(
            path.as_ptr(),
            libc::O_RDWR | libc::O_NOCTTY | libc::O_CLOEXEC | libc::O_NOFOLLOW | libc::O_NONBLOCK,
        )
    };
    if slave < 0 {
        return 2;
    }
    let slave = unsafe { OwnedFd::from_raw_fd(slave) };
    if unsafe { libc::isatty(slave.as_raw_fd()) } == 1 {
        3
    } else {
        2
    }
}

#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_serverlauncher_data_IsolatedShellService_inspectLocalPty(
    _env: jni::JNIEnv<'_>,
    _this: jni::objects::JObject<'_>,
) -> jni::sys::jint {
    inspect()
}

#[test]
fn diagnostic_never_opens_a_path_outside_the_numbered_devpts_slave() {
    for path in [b"/dev/pts/0".as_slice(), b"/dev/pts/123"] {
        assert!(allowed_slave(path));
    }
    for path in [
        b"/dev/ptmx".as_slice(),
        b"/dev/pts/",
        b"/dev/pts/../tty",
        b"/dev/pts/2/fd",
        b"/dev/pts/+1",
        b"/dev/pts/0000000000000",
        b"/dev/pts/1\0/2",
    ] {
        assert!(!allowed_slave(path));
    }
}
