//! Desktop materaudit RDP display config, with disabled-by-default playback.
use super::{RdpSecurity, Size};
use ironrdp::{
    connector::{self, AudioPlaybackMode, Credentials},
    pdu::{
        gcc::{ConnectionType, KeyboardType, RdpVersion},
        rdp::{
            capability_sets::{MajorPlatformType, RailSupportLevel},
            client_info::{PerformanceFlags, TimezoneInfo},
        },
    },
};

pub(super) fn valid_user(user: &str) -> bool {
    let (name, domain) = if let Some((domain, name)) = user.split_once('\\') {
        (name, Some(domain))
    } else if let Some((name, domain)) = user.split_once('@') {
        (name, Some(domain))
    } else {
        (user, None)
    };
    (1..=128).contains(&name.len())
        && name == name.trim()
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"._- ".contains(&b))
        && domain.is_none_or(|d| {
            (1..=64).contains(&d.len())
                && d.as_bytes()[0].is_ascii_alphanumeric()
                && d.as_bytes()[d.len() - 1].is_ascii_alphanumeric()
                && d.bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b".-".contains(&b))
        })
}

#[expect(
    deprecated,
    reason = "Pinned connector still requires the legacy playback boolean in Config"
)]
pub(super) fn config(
    Size(width, height): Size,
    security: RdpSecurity,
    playback: bool,
) -> connector::Config {
    connector::Config {
        // An empty username suppresses the pre-TLS mstshash cookie.
        credentials: Credentials::UsernamePassword {
            username: String::new(),
            password: String::new(),
        },
        domain: None,
        // IronRDP uses enable_tls for standalone TLS *without* NLA.
        // HYBRID / HYBRID_EX still require TLS followed by CredSSP.
        enable_tls: security == RdpSecurity::XrdpTls,
        enable_credssp: security == RdpSecurity::Nla,
        enable_standard_rdp_security: false,
        keyboard_type: KeyboardType::IBM_ENHANCED,
        keyboard_subtype: 0,
        keyboard_layout: 0,
        keyboard_functional_keys_count: 12,
        connection_type: ConnectionType::BroadbandHigh,
        ime_file_name: String::new(),
        dig_product_id: String::new(),
        desktop_size: connector::DesktopSize { width, height },
        bitmap: None, // 32-bit, lossless, no optional surface codecs
        client_build: 0,
        client_name: "ServerLauncher".into(),
        client_dir: String::new(),
        platform: MajorPlatformType::UNIX,
        enable_server_pointer: false,
        request_data: None,
        autologon: false,
        enable_audio_playback: playback,
        enable_audio_capture: false,
        audio_playback_mode: Some(if playback {
            AudioPlaybackMode::Client
        } else {
            AudioPlaybackMode::Disabled
        }),
        compression_type: None,
        pointer_software_rendering: false,
        multitransport_flags: None,
        support_dyn_vc_gfx_protocol: false,
        rdp_version: RdpVersion::V5_PLUS,
        performance_flags: PerformanceFlags::default(),
        desktop_scale_factor: 0,
        desktop_physical_size: None,
        desktop_orientation: None,
        device_scale_factor: None,
        monitor_layout: None,
        monitor_extended_layout: None,
        relative_mouse_input: false,
        hardware_id: None,
        license_cache: None,
        timezone_info: TimezoneInfo::default(),
        alternate_shell: String::new(),
        work_dir: String::new(),
        remote_application_mode: false,
        rail_support_level: RailSupportLevel::empty(),
    }
}
