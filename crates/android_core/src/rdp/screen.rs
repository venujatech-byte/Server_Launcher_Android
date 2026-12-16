//! Decode only on demand into one capped, opaque BGRA framebuffer. No
//! unbounded display queue: coalesce already buffered PDUs into one region.
use super::{Failed, Offline, Permission, Result, Size, bounds::Bounds, input};
use crate::desktop::{DesktopRect, Requests, deliver};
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
        let mut image = DecodedImage::new(PixelFormat::BgrA32, width, height);
        while let Some(reply) = frames.recv().await {
            let poll = update(
                &mut reader,
                &writer,
                &mut stage,
                &mut image,
                &mut bounds,
                clipboard.is_some(),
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
    clipboard: bool,
    image_channel: Option<u16>,
) -> Result<Vec<DesktopRect>> {
    let mut damage: Option<Area> = None;
    let deadline = Instant::now() + Duration::from_secs(1);
    if clipboard {
        flush_clipboard(stage, writer).await?;
    }
    for _ in 0..32 {
        if damage.is_some()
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
        bounds.inspect(action, &packet)?;
        if action == ironrdp::pdu::Action::X224
            && let Some(channel) = image_channel
            && let Ok(ctx) = decode_send_data_indication(&packet)
            && ctx.channel_id == channel
        {
            super::clipboard::inspect_image_chunk(stage, ctx.user_data)?;
        }
        let outputs = stage
            .process(image, action, &packet, reader.last_read_at())
            .map_err(|_| Failed)?;
        if stage.take_bitmap_recovery_request() {
            return Err(Failed);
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
                    damage = Some(match damage {
                        Some(previous) => previous.union(&area),
                        None => area,
                    });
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
        if clipboard && action == ironrdp::pdu::Action::X224 {
            flush_clipboard(stage, writer).await?;
        }
    }
    bounds.check_time()?;
    Ok(damage.map(|area| pixels(image, area)).into_iter().collect())
}

async fn flush_clipboard<W: AsyncWrite + Send + Sync + Unpin>(
    stage: &mut ActiveStage,
    writer: &Mutex<TokioFramed<W>>,
) -> Result<()> {
    if let Some(bytes) = super::clipboard::next(stage)? {
        writer
            .lock()
            .await
            .write_all(&bytes)
            .await
            .map_err(|_| Offline)?;
    }
    Ok(())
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
    }
}
