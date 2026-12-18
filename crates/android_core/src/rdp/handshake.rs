//! No login bytes until the explicitly requested security protocol AND
//! the separately verified leaf pin have both matched. No fallback.
use super::{
    Failed, LOOPBACK, Login, Offline, Permission, RdpSecurity, Result, Trust, certificate, options,
};
use crate::ssh::RemoteError::RdpNegotiation;
use ironrdp::{
    connector::{
        ClientConnector, ClientConnectorState as State, ConnectionResult, ConnectorResult,
        Credentials, Sequence,
        credssp::{CredsspAuth, CredsspSequence},
        general_err,
        sspi::generator::NetworkRequest,
    },
    core::WriteBuf,
    pdu::nego::SecurityProtocol as Protocol,
};
use ironrdp_tokio::{self as rdp, FramedWrite, TokioFramed};
use std::sync::Arc;
use tokio::io::{self, AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio_rustls::{TlsConnector, client::TlsStream, rustls::pki_types::ServerName};
use zeroize::{Zeroize, Zeroizing};

struct NoNetwork;

impl rdp::NetworkClient for NoNetwork {
    async fn send(&mut self, _: &NetworkRequest) -> ConnectorResult<Vec<u8>> {
        Err(general_err!(
            "External authentication services are disabled"
        ))
    }
}

fn selected(connector: &ClientConnector, security: RdpSecurity) -> bool {
    let State::EnhancedSecurityUpgrade {
        selected_protocol: protocol,
    } = connector.state
    else {
        return false;
    };
    match security {
        RdpSecurity::Nla => protocol == Protocol::HYBRID || protocol == Protocol::HYBRID_EX,
        RdpSecurity::XrdpTls => protocol == Protocol::SSL,
    }
}

// Assign login data synchronously, then discard our secret before awaiting
// network I/O. It must not be copied into the reactivation configuration.
fn with_login<T>(
    connector: &mut ClientConnector,
    login: Login,
    encode: impl FnOnce(&mut ClientConnector) -> ConnectorResult<T>,
) -> Result<T> {
    let (name, domain) = match login.user.split_once('\\') {
        Some((domain, name)) => (name, Some(domain)),
        None => (login.user.as_str(), None),
    };
    connector.config.domain = domain.map(str::to_owned);
    connector.config.credentials = Credentials::UsernamePassword {
        username: name.to_owned(),
        password: std::str::from_utf8(&login.password)
            .map_err(|_| Failed)?
            .to_owned(),
    };
    connector.config.autologon = login.security == RdpSecurity::XrdpTls;
    let encoded = encode(connector);
    if let Credentials::UsernamePassword { password, .. } = &mut connector.config.credentials {
        password.zeroize();
    }
    connector.config.autologon = false;
    encoded.map_err(|_| Permission)
}

async fn authenticate<S: AsyncRead + AsyncWrite + Unpin + Send + Sync>(
    connector: &mut ClientConnector,
    framed: &mut TokioFramed<S>,
    login: Login,
    public_key: Vec<u8>,
) -> Result<()> {
    let mut buf = WriteBuf::new();
    match login.security {
        RdpSecurity::Nla if connector.should_perform_credssp() => {
            let (auth, first) = with_login(connector, login, |connector| {
                CredsspSequence::init_for_connector(
                    connector,
                    LOOPBACK.into(),
                    public_key,
                    CredsspAuth::Ntlm,
                )
            })?;
            let sequence =
                rdp::perform_credssp_with_context(framed, &mut NoNetwork, &mut buf, auth, first)
                    .await
                    .map_err(|_| Permission)?;
            connector
                .complete_credssp(sequence)
                .map_err(|_| Permission)?;
        }
        RdpSecurity::XrdpTls if !connector.should_perform_credssp() => {
            // Only xrdp gets an encrypted autologon Client Info PDU. Wait
            // until its exact state, then wipe the wire buffer on any exit.
            while !matches!(connector.state, State::SecureSettingsExchange { .. }) {
                rdp::single_sequence_step(framed, connector, &mut buf)
                    .await
                    .map_err(|_| Failed)?;
            }
            buf.clear();
            let written = with_login(connector, login, |c| c.step_no_input(&mut buf));
            let bytes = Zeroizing::new(buf.into_inner());
            let size = written?.size().ok_or(Failed)?;
            framed
                .write_all(bytes.get(..size).ok_or(Failed)?)
                .await
                .map_err(|_| Offline)?;
        }
        _ => return Err(Trust),
    }
    Ok(())
}

async fn pinned_transport<S: AsyncRead + AsyncWrite + Unpin + Send + Sync>(
    stream: S,
    connector: &mut ClientConnector,
    security: RdpSecurity,
    pin: [u8; 32],
) -> Result<(TlsStream<S>, rdp::ShouldUpgrade)> {
    let mut plain = TokioFramed::new(stream);
    let upgrade = rdp::connect_begin(&mut plain, connector)
        .await
        .map_err(|_| RdpNegotiation)?;
    let (stream, trailing) = plain.into_inner();
    if !selected(connector, security) || !trailing.is_empty() {
        return Err(RdpNegotiation);
    }

    let tls = TlsConnector::from(Arc::new(certificate::config(pin).map_err(|_| Trust)?))
        .connect(ServerName::try_from(LOOPBACK).map_err(|_| Trust)?, stream)
        .await
        .map_err(|_| Trust)?;
    Ok((tls, upgrade))
}

/// The explicit test closes after pinned TLS. It never sends CredSSP or an
/// RDP Client Info packet, so success is not proof a desktop login works.
pub(super) async fn test_transport<S: AsyncRead + AsyncWrite + Unpin + Send + Sync>(
    stream: S,
    security: RdpSecurity,
    pin: [u8; 32],
) -> Result<()> {
    let config = options::config(super::Size(1024, 768), security, false);
    let mut connector = ClientConnector::new(config, ([127, 0, 0, 1], 0).into());
    let (mut tls, _) = pinned_transport(stream, &mut connector, security, pin).await?;
    // Close at the TLS layer. This flushes the final flight and sends a
    // close notification rather than abandoning a completed handshake.
    tls.shutdown().await.map_err(|_| Offline)
}

pub(super) async fn connect<S: AsyncRead + AsyncWrite + Unpin + Send + Sync>(
    stream: S,
    mut login: Login,
) -> Result<(TokioFramed<TlsStream<S>>, ConnectionResult)> {
    let sharing = login.shared_file.is_some();
    let config = options::config(login.size, login.security, login.audio.is_some());
    let mut connector = ClientConnector::new(config, ([127, 0, 0, 1], 0).into());
    if let Some(output) = &login.audio {
        super::audio::attach(&mut connector, output.clone());
    }
    if let Some(mailbox) = &login.clipboard {
        super::clipboard::attach(&mut connector, mailbox.clone());
    }
    if let Some(file) = login.shared_file.take() {
        super::drive::attach(&mut connector, file, login.audio.is_some());
    }
    let (tls, upgrade) =
        pinned_transport(stream, &mut connector, login.security, login.pin).await?;
    let public_key = tls
        .get_ref()
        .1
        .peer_certificates()
        .and_then(|chain| chain.first())
        .and_then(|leaf| certificate::public_key(leaf.as_ref()))
        .ok_or(Trust)?;
    let upgraded = rdp::mark_as_upgraded(upgrade, &mut connector);

    // Bound decrypted negotiation, including malformed/incomplete BER hints.
    let (read, write) = io::split(tls);
    let mut framed = TokioFramed::new(io::join(read.take(2 * 1024 * 1024), write));
    authenticate(&mut connector, &mut framed, login, public_key).await?;
    if connector.should_perform_credssp() {
        return Err(Permission);
    }
    let result = rdp::connect_finalize(
        upgraded,
        connector,
        &mut framed,
        &mut NoNetwork,
        LOOPBACK.into(),
        Vec::new(),
        None,
    )
    .await
    .map_err(|_| Failed)?
    .into_connected()
    .map_err(|_| Trust)?;
    check_drive(sharing, &result.static_channels)?;
    let (io, leftover) = framed.into_inner();
    let (read, write) = io.into_inner();
    if read.limit() == 0 {
        return Err(Offline);
    }
    let tls = read.into_inner().unsplit(write);
    Ok((TokioFramed::new_with_leftover(tls, leftover), result))
}

// The connector retains requested channels even when the server did not bind
// them. A channel assignment is necessary; it does not confirm a mount or read.
fn check_drive(sharing: bool, channels: &ironrdp::svc::StaticChannelSet) -> Result<()> {
    if sharing
        && matches!(
            channels.get_channel_id_by_type::<ironrdp::rdpdr::Rdpdr>(),
            None | Some(0)
        )
    {
        return Err(super::RemoteError::DriveUnavailable);
    }
    Ok(())
}

#[test]
fn requested_drive_requires_a_real_channel_before_viewer_creation() {
    use ironrdp::{rdpdr::Rdpdr, rdpsnd::client::Rdpsnd};
    use std::any::TypeId;

    let mut client = ClientConnector::new(
        options::config(super::Size(800, 600), RdpSecurity::Nla, false),
        ([127, 0, 0, 1], 0).into(),
    );
    check_drive(false, &client.static_channels).unwrap();
    super::drive::attach(&mut client, Zeroizing::new(vec![1]), false);
    let channels = &mut client.static_channels;
    channels.attach_channel_id(TypeId::of::<Rdpsnd>(), 1004);
    for id in [None, Some(0), Some(1005)] {
        if let Some(id) = id {
            channels.attach_channel_id(TypeId::of::<Rdpdr>(), id);
        }
        let result = check_drive(true, channels);
        if id == Some(1005) {
            result.unwrap();
        } else {
            assert!(matches!(result, Err(super::RemoteError::DriveUnavailable)));
        }
    }
}

#[test]
fn connector_drops_the_password_before_success_or_error_continues() {
    for mode in [RdpSecurity::Nla, RdpSecurity::XrdpTls] {
        for ok in [false, true] {
            let login = Login::new(
                vec![3; 32],
                "LAB\\example".into(),
                b"offline".to_vec(),
                800,
                600,
                mode,
                None,
            )
            .unwrap();
            let mut c = ClientConnector::new(
                options::config(login.size, mode, false),
                ([127, 0, 0, 1], 0).into(),
            );
            let result = with_login(&mut c, login, |c| {
                assert_eq!(c.config.autologon, mode == RdpSecurity::XrdpTls);
                assert_eq!(c.config.domain.as_deref(), Some("LAB"));
                assert!(
                    matches!(&c.config.credentials, Credentials::UsernamePassword{username,password} if username == "example" && password == "offline")
                );
                if ok {
                    Ok(())
                } else {
                    Err(general_err!("Synthetic rejection"))
                }
            });
            assert_eq!(result.is_ok(), ok);
            assert!(!c.config.autologon);
            assert!(
                matches!(&c.config.credentials, Credentials::UsernamePassword{password,..} if password.is_empty())
            );
        }
    }
}
