//! Only the negotiated RDPSND static channel on the existing RDP transport.
//! No capture, UDP, compressed codecs, host volume control or recording.
use crate::desktop::audio::Playback;
use ironrdp::{
    connector::ClientConnector,
    rdpsnd::{
        client::{Rdpsnd, RdpsndClientHandler},
        pdu::{AudioFormat, PitchPdu, VolumePdu, WaveFormat},
    },
};
use std::{borrow::Cow, fmt, sync::Arc, time::Duration};

#[cfg(test)]
mod tests;

const fn pcm(rate: u32, channels: u16) -> AudioFormat {
    AudioFormat {
        format: WaveFormat::PCM,
        n_channels: channels,
        n_samples_per_sec: rate,
        n_avg_bytes_per_sec: rate * channels as u32 * 2,
        n_block_align: channels * 2,
        bits_per_sample: 16,
        data: None,
    }
}

static FORMATS: [AudioFormat; 4] = [
    pcm(48_000, 2),
    pcm(44_100, 2),
    pcm(48_000, 1),
    pcm(44_100, 1),
];

pub(super) fn attach(connector: &mut ClientConnector, audio: Arc<Playback>) {
    connector
        .static_channels
        .set_max_message_size(super::SVC_LIMIT);
    connector.attach_static_channel(Rdpsnd::new(Box::new(Sink(audio))));
}

struct Sink(Arc<Playback>);

impl fmt::Debug for Sink {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("PCM playback")
    }
}

impl RdpsndClientHandler for Sink {
    fn get_formats(&self) -> &[AudioFormat] {
        &FORMATS
    }

    fn choose_formats(&self, offered: &[AudioFormat]) -> Vec<AudioFormat> {
        if let Some(format) = FORMATS.iter().find(|format| offered.contains(format)) {
            vec![format.clone()]
        } else {
            self.0.stop();
            Vec::new()
        }
    }

    fn wave(&mut self, format: &AudioFormat, _: u32, data: Cow<'_, [u8]>) {
        if !FORMATS.contains(format) {
            self.0.stop();
            return;
        }
        self.0
            .push(format.n_samples_per_sec, format.n_channels, &data);
    }

    fn playback_latency(&self) -> Duration {
        self.0.latency()
    }
    fn set_volume(&mut self, _: VolumePdu) {}
    fn set_pitch(&mut self, _: PitchPdu) {}
    fn close(&mut self) {
        self.0.flush();
    }
}

impl Drop for Sink {
    fn drop(&mut self) {
        self.0.stop();
    }
}
