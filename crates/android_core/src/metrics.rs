use crate::{RUNTIME, ssh::Session};
use russh::ChannelMsg;
use std::{sync::Arc, time::Duration};
use tokio::sync::oneshot;

const LOOP: &str = r#"while read -r cpu u n s i w h j t rest < /proc/stat; do
awk -v counters="$u $n $s $i $w $h $j $t" '/^MemTotal:/ {m=$2} /^MemAvailable:/ {print counters,m,$2}' /proc/meminfo || break
sleep 2 || break
done"#;

#[uniffi::export(callback_interface)]
pub trait MetricListener: Send + Sync {
    fn sample(&self, cpu: f32, used_kib: u64, total_kib: u64);
    fn ended(&self);
}

#[derive(uniffi::Object)]
pub struct MetricsStream {
    _stop: oneshot::Sender<()>,
}

pub(crate) fn sample(line: &[u8], previous: &mut Option<(u64, u64)>) -> Option<(f32, u64, u64)> {
    let mut fields = std::str::from_utf8(line).ok()?.split_ascii_whitespace();
    let mut total = 0u64;
    let mut idle = 0u64;
    for i in 0..8 {
        let v = fields.next()?.parse().ok()?;
        total = total.checked_add(v)?;
        if matches!(i, 3 | 4) {
            idle += v;
        }
    }
    let mem = fields.next()?.parse::<u64>().ok()?;
    let used = mem.checked_sub(fields.next()?.parse().ok()?)?;
    if mem == 0 || fields.next().is_some() {
        return None;
    }
    let (last, was_idle) = previous.replace((total, idle))?;
    let elapsed = total.checked_sub(last)?;
    let busy = elapsed.checked_sub(idle.checked_sub(was_idle)?)?;
    (elapsed > 0).then(|| (100.0 * busy as f32 / elapsed as f32, used, mem))
}

#[uniffi::export]
impl Session {
    pub fn metrics(self: Arc<Self>, listener: Box<dyn MetricListener>) -> Arc<MetricsStream> {
        let (stop, mut cancelled) = oneshot::channel();
        RUNTIME.spawn(async move {
            let open =
                tokio::time::timeout(Duration::from_secs(5), self.handle.channel_open_session());
            let opened = tokio::select! {
                biased;
                _ = &mut cancelled => return,
                _ = self.until_retired() => return listener.ended(),
                result = open => result,
            };
            let Ok(Ok(mut channel)) = opened else {
                return listener.ended();
            };
            let read = async {
                channel.exec(true, LOOP).await.ok()?;
                channel.eof().await.ok()?;
                let mut line = Vec::new();
                let mut previous = None;
                loop {
                    match tokio::time::timeout(Duration::from_secs(8), channel.wait())
                        .await
                        .ok()??
                    {
                        ChannelMsg::Data { data } => {
                            for &byte in data.iter() {
                                if byte == b'\n' {
                                    if let Some((cpu, used, total)) = sample(&line, &mut previous) {
                                        listener.sample(cpu, used, total);
                                    }
                                    line.clear();
                                } else if line.len() < 256 {
                                    line.push(byte);
                                } else {
                                    return None::<()>;
                                }
                            }
                        }
                        ChannelMsg::Close | ChannelMsg::Failure | ChannelMsg::Eof => return None,
                        _ => {}
                    }
                }
            };
            tokio::select! {
                biased;
                _ = &mut cancelled => {},
                _ = self.until_retired() => listener.ended(),
                _ = read => listener.ended()
            }
            let _ = channel.close().await;
        });
        Arc::new(MetricsStream { _stop: stop })
    }
}

#[test]
fn linux_deltas() {
    let mut prev = None;
    assert_eq!(sample(b"10 0 0 90 0 0 0 0 1024 512", &mut prev), None);
    assert_eq!(
        sample(b"15 0 0 100 5 0 0 0 1024 256", &mut prev),
        Some((25., 768, 1024))
    );
    for bad in [
        "1",
        "15 0 0 100 5 0 0 0 1024 256",
        "18446744073709551615 1 2 3 4 5 6 7 8 9",
        "25 0 0 100 5 0 0 0 256 512",
        "0 0 0 0 0 0 0 0 512 256",
    ] {
        assert_eq!(sample(bad.as_bytes(), &mut prev), None);
    }
}
