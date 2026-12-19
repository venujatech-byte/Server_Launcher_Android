//! Decode only on demand into one capped, opaque BGRA framebuffer. No
//! unbounded display queue: coalesce only already buffered damage.
use super::{
    Failed, Offline, Permission, Result, Size,
    bounds::{Bounds, OfferProof},
    input,
};
use crate::desktop::{DesktopRect, Requests, clipboard::Clipboard, deliver};
use ironrdp::{
    connector::ConnectionResult,
    graphics::image_processing::PixelFormat,
    pdu::{
        find_size,
        geometry::{InclusiveRectangle as Area, Rectangle},
        mcs::decode_send_data_indication,
        rdp::session_info::LogonErrorNotificationType as Logon,
    },
    session::{ActiveStage, ActiveStageBuilder, ActiveStageOutput as Output, image::DecodedImage},
};
use ironrdp_tokio::{FramedWrite, TokioFramed, split_tokio_framed};
#[cfg(test)]
mod tests;

use std::time::Duration;
use tokio::{
    io::{AsyncRead, AsyncWrite},
    sync::Mutex,
    time::{Instant, timeout_at},
};

pub(super) fn stage(result: ConnectionResult) -> ActiveStage {
    ActiveStageBuilder {
        static_channels: result.static_channels,
        user_channel_id: result.user_channel_id,
        io_channel_id: result.io_channel_id,
        message_channel_id: result.message_channel_id,
        share_id: result.share_id,
        compression_type: result.compression_type,
        enable_server_pointer: false,
        pointer_software_rendering: false,
    }
    .build()
}

pub(super) async fn serve<S: AsyncRead + AsyncWrite + Send + Sync + Unpin>(
    framed: TokioFramed<S>,
    mut stage: ActiveStage,
    Size(width, height): Size,
    io_channel: u16,
    image_channel: Option<u16>,
    offer_account: Option<(String, u32)>,
    Requests {
        mut frames,
        mut events,
        clipboard,
    }: Requests,
) {
    let (mut reader, writer) = split_tokio_framed(framed);
    let writer = Mutex::new(writer);
    let updates = async {
        let mut bounds = Bounds::new(io_channel);
        if let Some((account, share_id)) = offer_account {
            bounds.set_offer_account(account, share_id);
        }
        let mut image = DecodedImage::new(PixelFormat::BgrA32, width, height);
        while let Some(reply) = frames.recv().await {
            let poll = update(
                &mut reader,
                &writer,
                &mut stage,
                &mut image,
                &mut bounds,
                clipboard.as_deref(),
                image_channel,
            );
            if !deliver(reply, 15, poll).await {
                break;
            }
        }
    };
    let controls = async {
        while let Some((event, reply)) = events.recv().await {
            let write = async {
                let bytes = zeroize::Zeroizing::new(input::encode(event)?);
                writer
                    .lock()
                    .await
                    .write_all(&bytes)
                    .await
                    .map_err(|_| Offline)
            };
            if !deliver(reply, 3, write).await {
                break;
            }
        }
    };
    tokio::select! {
        _ = updates => {}
        _ = controls => {}
    }
}

async fn update<R: AsyncRead + Send + Sync + Unpin, W: AsyncWrite + Send + Sync + Unpin>(
    reader: &mut TokioFramed<R>,
    writer: &Mutex<TokioFramed<W>>,
    stage: &mut ActiveStage,
    image: &mut DecodedImage,
    bounds: &mut Bounds,
    clipboard: Option<&Clipboard>,
    image_channel: Option<u16>,
) -> Result<Vec<DesktopRect>> {
    let mut damage = Damage::Empty;
    let deadline = Instant::now() + Duration::from_secs(1);
    if let Some(clipboard) = clipboard {
        flush_clipboard(stage, writer, clipboard).await?;
    }
    for _ in 0..32 {
        if !matches!(damage, Damage::Empty)
            && !find_size(reader.peek())
                .map_err(|_| Failed)?
                .is_some_and(|pdu| pdu.length <= reader.peek().len())
        {
            break;
        }
        let (action, packet) = match timeout_at(deadline, reader.read_pdu()).await {
            Ok(result) => result,
            Err(_) if reader.peek().is_empty() => break,
            // Framed preserves the partial PDU on cancellation. Finish it
            // within the outer deadline or retire the entire session.
            Err(_) => reader.read_pdu().await,
        }
        .map_err(|_| Offline)?;
        let offer_verified = bounds.inspect(action, &packet)?;
        let sample = if action == ironrdp::pdu::Action::X224
            && let Some(channel) = image_channel
            && let Ok(ctx) = decode_send_data_indication(&packet)
            && ctx.channel_id == channel
        {
            super::clipboard::inspect_image_chunk(stage, ctx.user_data)?
        } else {
            None
        };
        let outputs = stage
            .process(image, action, &packet, reader.last_read_at())
            .map_err(|_| Failed)?;
        if stage.take_bitmap_recovery_request() {
            return Err(Failed);
        }
        // The pinned static-channel parser has accepted this complete fragment.
        if let Some(sample) = sample {
            sample.publish();
        }
        if let Some((clipboard, proof)) = clipboard.zip(offer_verified) {
            // Bind the bounded named proof to the same logon accepted by
            // the current ActiveStage, without retaining reported names.
            let verified = match proof {
                OfferProof::Verified(id) => outputs.windows(2).any(|pair| {
                    matches!(pair, [
                    Output::SessionId(session), Output::SaveSessionInfo { logon_complete: true },
                ] if *session == id)
                }),
                OfferProof::Revoked => false,
            };
            clipboard.set_image_offer_verified(verified);
        }
        for output in outputs {
            match output {
                Output::GraphicsUpdate(area) => {
                    if area.left > area.right
                        || area.top > area.bottom
                        || area.right >= image.width()
                        || area.bottom >= image.height()
                    {
                        return Err(Failed);
                    }
                    damage = damage.with(area);
                }
                Output::ResponseFrame(bytes) => {
                    // The frame can contain approved clipboard or virtual-file bytes.
                    let bytes = zeroize::Zeroizing::new(bytes);
                    writer
                        .lock()
                        .await
                        .write_all(&bytes)
                        .await
                        .map_err(|_| Offline)?;
                }
                Output::Terminate(_)
                | Output::DeactivateAll
                | Output::AutoReconnectFailed
                | Output::ServerRedirection(_)
                | Output::MultitransportRequest(_) => return Err(Offline),
                Output::LogonErrors(info) if !matches!(info.error_type, Logon::SessionContinue) => {
                    return Err(Permission);
                }
                _ => {}
            }
        }
        if let Some(clipboard) = clipboard
            && action == ironrdp::pdu::Action::X224
        {
            flush_clipboard(stage, writer, clipboard).await?;
        }
    }
    bounds.check_time()?;
    Ok(damage.pack(image))
}

async fn flush_clipboard<W: AsyncWrite + Send + Sync + Unpin>(
    stage: &mut ActiveStage,
    writer: &Mutex<TokioFramed<W>>,
    clipboard: &Clipboard,
) -> Result<()> {
    if let Some(packet) = super::clipboard::next(stage)? {
        writer
            .lock()
            .await
            .write_all(&packet.wire)
            .await
            .map_err(|_| Offline)?;
        if let Some(bytes) = packet.image_response_bytes {
            clipboard.record_image_response_write(bytes);
        }
    }
    Ok(())
}

// Every area is validated before it reaches this selector. Two disjoint
// areas together cannot exceed the screen's existing pixel bound.
#[cfg_attr(test, derive(Clone))]
enum Damage {
    Empty,
    Single(Area),
    Sparse(Area, Area),
    Union(Area),
}

impl Damage {
    fn with(self, next: Area) -> Self {
        match self {
            Self::Empty => Self::Single(next),
            Self::Single(first) => {
                let cover = first.union(&next);
                if first.intersect(&next).is_none()
                    && area_pixels(&cover) >= 2 * (area_pixels(&first) + area_pixels(&next))
                {
                    Self::Sparse(first, next)
                } else {
                    Self::Union(cover)
                }
            }
            // Three or more reports always use the original union.
            Self::Sparse(first, second) => Self::Union(first.union(&second).union(&next)),
            Self::Union(cover) => Self::Union(cover.union(&next)),
        }
    }

    fn pack(self, image: &DecodedImage) -> Vec<DesktopRect> {
        match self {
            Self::Empty => Vec::new(),
            Self::Single(area) | Self::Union(area) => vec![pixels(image, area)],
            Self::Sparse(first, second) => vec![pixels(image, first), pixels(image, second)],
        }
    }
}

fn area_pixels(area: &Area) -> usize {
    usize::from(area.width()) * usize::from(area.height())
}

fn pixels(image: &DecodedImage, area: Area) -> DesktopRect {
    let width = area.width();
    let height = area.height();
    let bytes = usize::from(width) * 4;
    let mut bgra = Vec::with_capacity(bytes * usize::from(height));
    for row in image.data_for_rect(&area).chunks(image.stride()) {
        bgra.extend_from_slice(&row[..bytes]);
    }
    for alpha in bgra.iter_mut().skip(3).step_by(4) {
        *alpha = 255;
    }
    DesktopRect {
        x: area.left,
        y: area.top,
        width,
        height,
        bgra,
        copy_from: None,
    }
}
