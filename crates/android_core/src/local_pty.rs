//! Capability check inside the Android isolated UID only. It exchanges fixed
//! bytes over a fresh PTY pair; it never creates a process, runs a shell, or
//! opens a caller-supplied path. Success does not prove shell or Termux support.

#[cfg(any(target_os = "android", all(test, target_os = "linux")))]
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd, RawFd};

fn allowed_slave(path: &[u8]) -> bool {
    path.strip_prefix(b"/dev/pts/").is_some_and(|name| {
        !name.is_empty() && name.len() <= 12 && name.iter().all(u8::is_ascii_digit)
    })
}

#[cfg(any(target_os = "android", all(test, target_os = "linux")))]
fn open_pair() -> Result<(OwnedFd, OwnedFd), i32> {
    use std::ffi::CStr;

    let flags = libc::O_RDWR | libc::O_NOCTTY | libc::O_CLOEXEC | libc::O_NONBLOCK;
    let master = unsafe { libc::posix_openpt(flags) };
    if master < 0 {
        return Err(0);
    }
    let master = unsafe { OwnedFd::from_raw_fd(master) };
    if unsafe { libc::grantpt(master.as_raw_fd()) } != 0
        || unsafe { libc::unlockpt(master.as_raw_fd()) } != 0
    {
        return Err(1);
    }
    let mut path = [0 as libc::c_char; 48];
    if unsafe { libc::ptsname_r(master.as_raw_fd(), path.as_mut_ptr(), path.len()) } != 0 {
        return Err(1);
    }
    let bytes = path.map(|byte| byte as u8);
    let Ok(path) = CStr::from_bytes_until_nul(&bytes) else {
        return Err(1);
    };
    if !allowed_slave(path.to_bytes()) {
        return Err(1);
    }
    let slave = unsafe { libc::open(path.as_ptr(), flags | libc::O_NOFOLLOW) };
    if slave < 0 {
        return Err(2);
    }
    let slave = unsafe { OwnedFd::from_raw_fd(slave) };
    if unsafe { libc::isatty(slave.as_raw_fd()) } != 1 {
        return Err(2);
    }
    Ok((master, slave))
}

#[cfg(any(target_os = "android", all(test, target_os = "linux")))]
fn set_raw(slave: RawFd) -> bool {
    let mut attrs = std::mem::MaybeUninit::<libc::termios>::uninit();
    if unsafe { libc::tcgetattr(slave, attrs.as_mut_ptr()) } != 0 {
        return false;
    }
    let mut attrs = unsafe { attrs.assume_init() };
    unsafe { libc::cfmakeraw(&mut attrs) };
    attrs.c_cc[libc::VMIN] = 1;
    attrs.c_cc[libc::VTIME] = 0;
    // Never wait for a drain. This fresh pair is closed immediately after the probe.
    unsafe { libc::tcsetattr(slave, libc::TCSANOW, &attrs) == 0 }
}

#[cfg(any(target_os = "android", all(test, target_os = "linux")))]
fn write_byte(fd: RawFd, byte: u8) -> bool {
    unsafe { libc::write(fd, (&raw const byte).cast(), 1) == 1 }
}

#[cfg(any(target_os = "android", all(test, target_os = "linux")))]
fn read_byte(fd: RawFd, expected: u8, wait_ms: libc::c_int) -> bool {
    let mut poll = libc::pollfd {
        fd,
        events: libc::POLLIN,
        revents: 0,
    };
    // One bounded wait and one nonblocking read. An interruption, hangup or
    // unrelated byte doesn't prove data flow. Never retry or return the byte.
    if unsafe { libc::poll(&mut poll, 1, wait_ms) } != 1 || poll.revents != libc::POLLIN {
        return false;
    }
    let mut seen = 0_u8;
    let count = unsafe { libc::read(fd, (&raw mut seen).cast(), 1) };
    count == 1 && seen == expected
}

#[cfg(any(target_os = "android", all(test, target_os = "linux")))]
fn check_duplex(master: RawFd, slave: RawFd) -> i32 {
    const WAIT_MS: libc::c_int = 500;
    if !set_raw(slave) {
        return 4;
    }
    // These different fixed control bytes expose newline translation or an echo
    // being mistaken for the return path. Neither byte comes from a user.
    if !write_byte(master, b'\r') || !read_byte(slave, b'\r', WAIT_MS) {
        return 5;
    }
    if !write_byte(slave, b'\n') || !read_byte(master, b'\n', WAIT_MS) {
        return 6;
    }
    7
}

#[cfg(target_os = "android")]
fn inspect() -> jni::sys::jint {
    // This is a guard in addition to the Kotlin isolated service checks, not
    // a substitute for those checks or proof of the SELinux domain.
    if unsafe { libc::getuid() } == 0 || unsafe { libc::getuid() != libc::geteuid() } {
        return -1;
    }
    match open_pair() {
        Ok((master, slave)) => check_duplex(master.as_raw_fd(), slave.as_raw_fd()),
        Err(stage) => stage,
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

#[cfg(target_os = "linux")]
#[test]
#[ignore = "requires a host devpts mount; does not establish Android availability"]
fn fresh_pair_moves_fixed_untranslated_bytes_in_both_directions() {
    let (master, slave) = open_pair().expect("host PTY pair");
    assert_eq!(check_duplex(master.as_raw_fd(), slave.as_raw_fd()), 7);
}

#[cfg(target_os = "linux")]
#[test]
#[ignore = "requires a host devpts mount; does not establish Android availability"]
fn an_unexpected_byte_or_silent_peer_does_not_count_as_data() {
    let (master, slave) = open_pair().expect("host PTY pair");
    assert!(set_raw(slave.as_raw_fd()));
    assert!(write_byte(master.as_raw_fd(), b'x'));
    assert!(!read_byte(slave.as_raw_fd(), b'\r', 500));
    assert!(!read_byte(master.as_raw_fd(), b'\n', 10));
}
