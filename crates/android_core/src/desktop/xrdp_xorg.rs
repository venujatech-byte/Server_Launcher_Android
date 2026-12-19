//! Exact package/file observations for selected Debian/Ubuntu manifests.
//! Neither Xorg nor module code, configuration, or login is tested.
//! Official xorgxrdp/xserver-xorg-core file lists: Debian Bookworm/Trixie amd64 & arm64;
//! Ubuntu Noble amd64 (noble-updates for Xorg). Other layouts stay manual.
use crate::ssh::{RemoteError, Session};
use std::sync::Arc;

const QUERY: &str = include_str!("xrdp_xorg.sh");

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum XrdpXorgBackend {
    Observed,
    PackageNotVerified,
    ModulesNotVerified,
    XorgNotVerified,
    Manual,
    Unknown,
}

fn parse(stdout: &str) -> XrdpXorgBackend {
    use XrdpXorgBackend::*;
    match stdout {
        "xrdp-xorg/1 observed\n" => Observed,
        "xrdp-xorg/1 package-not-verified\n" => PackageNotVerified,
        "xrdp-xorg/1 modules-not-verified\n" => ModulesNotVerified,
        "xrdp-xorg/1 xorg-not-verified\n" => XorgNotVerified,
        "xrdp-xorg/1 manual\n" => Manual,
        _ => Unknown,
    }
}

#[uniffi::export]
impl Session {
    pub async fn xrdp_xorg_backend(self: Arc<Self>) -> Result<XrdpXorgBackend, RemoteError> {
        let result = self.clone().read_streams(QUERY.into()).await?;
        if !self.connected() {
            return Err(RemoteError::Offline);
        }
        Ok(if !result.truncated && result.stderr.is_empty() {
            parse(&result.stdout)
        } else {
            XrdpXorgBackend::Unknown
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_complete_exact_observations_are_displayed() {
        use XrdpXorgBackend::*;
        for (line, expected) in [
            ("observed", Observed),
            ("package-not-verified", PackageNotVerified),
            ("modules-not-verified", ModulesNotVerified),
            ("xorg-not-verified", XorgNotVerified),
            ("manual", Manual),
            ("unknown", Unknown),
        ] {
            assert_eq!(parse(&format!("xrdp-xorg/1 {line}\n")), expected);
        }
        for invalid in [
            "",
            "xrdp-xorg/1 observed",
            "xrdp-xorg/1 observed\r\n",
            "xrdp-xorg/1 observed\n\n",
            "xrdp-xorg/1 observed loaded\n",
            "other\nxrdp-xorg/1 observed\n",
            "xrdp-xorg/2 observed\n",
        ] {
            assert_eq!(parse(invalid), Unknown);
        }
    }

    #[test]
    fn only_the_fixed_metadata_query_is_available() {
        assert!(QUERY.contains("unset DPKG_ADMINDIR DPKG_ROOT"));
        assert!(QUERY.contains("installed xorgxrdp"));
        assert!(QUERY.contains("installed xserver-xorg-core"));
        assert!(QUERY.contains("ubuntu:24.04:amd64"));
        for denied in ["sudo ", "apt-get", "systemctl", "exec ", "ldd ", "-version"] {
            assert!(!QUERY.contains(denied));
        }
    }
}
