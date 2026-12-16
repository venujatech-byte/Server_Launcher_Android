//! A foreground playback sink can have one pending pull. Bound both PCM time
//! and packet count, including for peers which send very small waves.
use super::DesktopViewer;
use std::{
    borrow::Cow,
    collections::VecDeque,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};
use tokio::sync::Notify;
use zeroize::Zeroizing;

const WINDOW: Duration = Duration::from_millis(120);
const LIMIT: usize = 24;

#[derive(uniffi::Record)]
pub struct PcmPacket {
    pub bytes: Vec<u8>,
    pub rate: i32,
    pub channels: i32,
}

#[derive(Default)]
struct Buffer {
    format: Option<(u32, u16)>,
    queued_bytes: usize,
    packets: VecDeque<(Instant, Zeroizing<Vec<u8>>)>,
}

impl Buffer {
    fn pop(&mut self) -> Option<(Instant, Zeroizing<Vec<u8>>)> {
        let packet = self.packets.pop_front()?;
        self.queued_bytes -= packet.1.len();
        Some(packet)
    }

    fn enqueue(&mut self, rate: u32, channels: u16, mut data: Cow<'_, [u8]>) -> bool {
        if !matches!(rate, 44_100 | 48_000)
            || !matches!(channels, 1 | 2)
            || self.format.is_some_and(|old| old != (rate, channels))
        {
            return false;
        }
        let stride = 2 * usize::from(channels);
        if data.is_empty() || !data.len().is_multiple_of(stride) {
            return false;
        }
        self.format = Some((rate, channels));
        let packet = rate as usize / 25 * stride; // 40 ms
        let limit = packet * 3;
        let arrived = Instant::now();
        if let Cow::Owned(bytes) = &mut data
            && bytes.len() <= packet
            && bytes.capacity() == bytes.len()
        {
            // Retaining spare capacity would exceed the queue's byte bound.
            self.append(arrived, bytes.len(), limit, || std::mem::take(bytes));
        } else {
            let tail = data.len().saturating_sub(limit);
            for piece in data[tail..].chunks(packet) {
                self.append(arrived, piece.len(), limit, || piece.to_vec());
            }
        }
        true
    }

    fn append(&mut self, at: Instant, bytes: usize, limit: usize, take: impl FnOnce() -> Vec<u8>) {
        while self.packets.len() >= LIMIT || self.queued_bytes + bytes > limit {
            self.pop();
        }
        self.queued_bytes += bytes;
        self.packets.push_back((at, Zeroizing::new(take())));
    }
}

pub(crate) struct Playback {
    buffer: Mutex<Option<Buffer>>,
    consumer: tokio::sync::Mutex<()>,
    wake: Notify,
}

impl Playback {
    pub(crate) fn new() -> Arc<Self> {
        Arc::new(Self {
            buffer: Mutex::new(Some(Buffer::default())),
            consumer: tokio::sync::Mutex::new(()),
            wake: Notify::new(),
        })
    }

    pub(crate) fn push(&self, rate: u32, channels: u16, data: Cow<'_, [u8]>) {
        if let Ok(mut slot) = self.buffer.lock()
            && let Some(buffer) = slot.as_mut()
        {
            if !buffer.enqueue(rate, channels, data) {
                *slot = None;
            }
            self.wake.notify_one();
        }
    }

    pub(crate) fn latency(&self) -> Duration {
        if let Ok(slot) = self.buffer.lock()
            && let Some(buffer) = slot.as_ref()
            && let Some((rate, channels)) = buffer.format
        {
            return Duration::from_micros(
                buffer.queued_bytes as u64 * 1_000_000
                    / (u64::from(rate) * u64::from(channels) * 2),
            );
        }
        Duration::ZERO
    }

    // RDPSND signals close before *initial* negotiation as well as at the end
    // of a sound. Flush unsent PCM, but never re-arm an explicitly stopped sink.
    pub(crate) fn flush(&self) {
        if let Ok(mut slot) = self.buffer.lock()
            && let Some(buffer) = slot.as_mut()
        {
            buffer.packets.clear();
            buffer.queued_bytes = 0;
        }
    }

    pub(crate) fn stop(&self) {
        if let Ok(mut slot) = self.buffer.lock() {
            *slot = None;
        }
        self.wake.notify_one();
    }

    fn active(&self) -> bool {
        self.buffer.lock().is_ok_and(|slot| slot.is_some())
    }
}

#[uniffi::export]
impl DesktopViewer {
    pub fn audio_available(&self) -> bool {
        self.audio.as_ref().is_some_and(|audio| audio.active()) && self.connected()
    }

    pub fn stop_audio(&self) {
        if let Some(audio) = &self.audio {
            audio.stop();
        }
    }

    pub async fn next_audio(self: Arc<Self>) -> Option<PcmPacket> {
        let audio = self.audio.as_ref()?;
        let _single = audio.consumer.try_lock().ok()?;
        loop {
            if !self.connected() {
                audio.stop();
                return None;
            }
            {
                let mut slot = audio.buffer.lock().ok()?;
                let buffer = slot.as_mut()?;
                while let Some((at, mut bytes)) = buffer.pop() {
                    if at.elapsed() <= WINDOW {
                        let (rate, channels) = buffer.format?;
                        return Some(PcmPacket {
                            bytes: std::mem::take(&mut *bytes),
                            rate: rate as i32,
                            channels: i32::from(channels),
                        });
                    }
                }
            }
            // notify_one retains a permit if a wave or stop won the race.
            audio.wake.notified().await;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tightly_sized_owned_packet_transfers_without_a_copy() {
        let mut queue = Buffer::default();
        let owned = vec![1; 7_680];
        let pointer = owned.as_ptr();
        assert!(queue.enqueue(48_000, 2, Cow::Owned(owned)));
        let (_, retained) = queue.pop().unwrap();
        assert_eq!(retained.as_ptr(), pointer);
        assert_eq!(&retained[..], &[1; 7_680]);

        let mut spare = Vec::with_capacity(64 * 1024);
        spare.extend_from_slice(&[1, 2, 3, 4]);
        assert!(queue.enqueue(48_000, 2, Cow::Owned(spare)));
        let (_, retained) = queue.pop().unwrap();
        assert_eq!(retained.capacity(), retained.len());
        assert_eq!(&retained[..], &[1, 2, 3, 4]);
    }

    #[test]
    fn queue_bounds_time_count_and_oversized_wave_tail() {
        let mut queue = Buffer::default();
        let mut stream = vec![0; 32_000];
        stream[32_000 - 23_040] = 1;
        assert!(queue.enqueue(48_000, 2, Cow::Borrowed(&stream)));
        assert_eq!(queue.queued_bytes, 23_040);
        assert_eq!(queue.packets.len(), 3);
        let first = queue.pop().unwrap().1;
        assert_eq!(first.len(), 7_680);
        assert_eq!(first[0], 1);
        for _ in 0..64 {
            assert!(queue.enqueue(48_000, 2, Cow::Borrowed(&[0; 4])));
        }
        assert_eq!(queue.packets.len(), LIMIT);
        assert_eq!(queue.queued_bytes, LIMIT * 4);
        let mut mono = Buffer::default();
        assert!(mono.enqueue(44_100, 1, Cow::Borrowed(&[0; 12_000])));
        assert_eq!(mono.queued_bytes, 10_584);
        assert_eq!(mono.pop().unwrap().1.len(), 3_528);
    }

    #[test]
    fn changed_or_invalid_samples_permanently_disable_and_wipe() {
        for (rate, channels, data) in [
            (44_100, 1, vec![0; 2]),
            (48_000, 2, vec![1; 3]),
            (48_000, 2, Vec::new()),
            (16_000, 2, vec![1; 4]),
        ] {
            let audio = Playback::new();
            audio.push(48_000, 2, Cow::Borrowed(&[0; 384]));
            assert_eq!(audio.latency(), Duration::from_millis(2));
            audio.push(rate, channels, Cow::Borrowed(&data));
            audio.flush();
            audio.push(48_000, 2, Cow::Borrowed(&[0; 4]));
            assert!(!audio.active());
            assert_eq!(audio.latency(), Duration::ZERO);
        }
    }

    #[tokio::test]
    async fn stale_packets_never_replay_when_consumer_returns() {
        use crate::desktop::{Controls, Route, Size};
        let output = Playback::new();
        let viewer = Route::new(Arc::new(|| true))
            .run(
                Size(8, 8),
                Controls::ViewOnly,
                None,
                Some(output.clone()),
                std::future::pending(),
                |mut requests| async move {
                    let _ = requests.frames.recv().await;
                },
            )
            .unwrap();
        output.push(48_000, 2, Cow::Borrowed(&[0; 4]));
        output.buffer.lock().unwrap().as_mut().unwrap().packets[0].0 = Instant::now() - WINDOW * 2;
        // The expired packet must be removed without resolving a pull.
        tokio::select! {
            biased;
            _ = viewer.clone().next_audio() => panic!("stale packet delivered or sink unexpectedly stopped"),
            _ = std::future::ready(()) => {}
        }
        assert_eq!(output.latency(), Duration::ZERO);
        assert!(viewer.audio_available());
        viewer.disconnect();
    }
}
