//! Only typed limits and a fixed restart policy may enter the reviewed plan.
#[derive(Default, uniffi::Record)]
pub struct ContainerOptions {
    pub ports: String,
    pub cpus: u16,
    pub memory_mib: u32,
    pub restart_unless_stopped: bool,
}

impl ContainerOptions {
    pub(super) fn flags(&self) -> Option<String> {
        if self.cpus > 256 || !matches!(self.memory_mib, 0 | 64..=1_048_576) {
            return None;
        }
        let mut flags = binding(&self.ports)?;
        if self.cpus != 0 {
            flags.push_str(&format!(" --cpus {}", self.cpus));
        }
        if self.memory_mib != 0 {
            flags.push_str(&format!(" --memory {}m", self.memory_mib));
        }
        if self.restart_unless_stopped {
            flags.push_str(" --restart unless-stopped");
        }
        Some(flags)
    }
}

fn binding(raw: &str) -> Option<String> {
    if raw.is_empty() {
        return Some(String::new());
    }
    let (source, dest) = raw.split_once(':')?;
    for port in [source, dest] {
        let value = port.parse::<u16>().ok()?;
        if value == 0 || value.to_string() != port {
            return None;
        }
    }
    Some(format!(" --publish 127.0.0.1:{source}:{dest}/tcp"))
}

#[test]
fn defaults_are_inert_and_limits_are_independent_from_loopback_ports() {
    let mut options = ContainerOptions::default();
    assert_eq!(options.flags().unwrap(), "");
    options.cpus = 1;
    options.memory_mib = 512;
    options.restart_unless_stopped = true;
    options.ports = "8080:80".into();
    assert_eq!(
        options.flags().unwrap(),
        " --publish 127.0.0.1:8080:80/tcp --cpus 1 --memory 512m --restart unless-stopped"
    );
    options.cpus = 257;
    assert!(options.flags().is_none());
    options.cpus = 0;
    for bad in [1, 63, 1_048_577, u32::MAX] {
        options.memory_mib = bad;
        assert!(options.flags().is_none());
    }
}
