//! Match the desktop sensor collector's per-interface and per-device deltas.
//! Use a finite pair of snapshots on the same host. SSH latency or Android
//! backgrounding must not determine the elapsed time or create fake rates.
use super::{PanelRow, machine::bytes, row};
use crate::ssh::RemoteError::{self, Failed};
use std::collections::BTreeMap;

#[derive(Clone, Copy)]
pub(super) enum Counters {
    Network,
    Disk,
}

#[derive(Clone, Copy)]
struct Counter {
    bytes: (u64, u64),
    device: Option<(u32, u32)>,
}

fn bytes_per_second(after: u64, before: u64, elapsed: u64) -> Option<u64> {
    (u128::from(after.checked_sub(before)?) * 100 / u128::from(elapsed))
        .try_into()
        .ok()
}

impl Counters {
    pub(super) fn query(self) -> String {
        let path = match self {
            Self::Network => "/proc/net/dev",
            Self::Disk => "/proc/diskstats",
        };
        format!(
            r#"snapshot() {{
    read -r seconds idle < /proc/uptime || return 1
    printf '@%s\n' "$seconds"
    cat {path}
}}
snapshot && sleep 1 && snapshot"#
        )
    }

    fn counter(self, line: &str) -> Option<(&str, Counter)> {
        match self {
            Self::Network => {
                let (name, raw) = line.rsplit_once(':')?;
                let name = name.trim();
                let mut fields = raw.split_ascii_whitespace();
                let rx = fields.next()?.parse().ok()?;
                let tx = fields.nth(7)?.parse().ok()?;
                (!name.is_empty()).then_some((
                    name,
                    Counter {
                        bytes: (rx, tx),
                        device: None,
                    },
                ))
            }
            Self::Disk => {
                let mut fields = line.split_ascii_whitespace();
                let major = fields.next()?.parse::<u32>().ok()?;
                let minor = fields.next()?.parse::<u32>().ok()?;
                let name = fields.next()?;
                // Linux reports 512-byte sectors even on 4 KiB devices.
                let read = fields.nth(2)?.parse::<u64>().ok()?.checked_mul(512)?;
                let written = fields.nth(3)?.parse::<u64>().ok()?.checked_mul(512)?;
                Some((
                    name,
                    Counter {
                        bytes: (read, written),
                        device: Some((major, minor)),
                    },
                ))
            }
        }
    }

    pub(super) fn parse(self, text: &str) -> Result<Vec<PanelRow>, RemoteError> {
        let mut previous = BTreeMap::new();
        let mut current = BTreeMap::new();
        let mut ticks = Vec::new();
        for line in text.lines() {
            if let Some(number) = line.strip_prefix('@')
                && !line.contains(':')
            {
                if ticks.len() == 2 {
                    return Err(Failed);
                }
                let (whole, frac) = number.split_once('.').ok_or(Failed)?;
                if frac.len() != 2 || !frac.bytes().all(|b| b.is_ascii_digit()) {
                    return Err(Failed);
                }
                let t = whole
                    .parse::<u64>()
                    .ok()
                    .and_then(|n| n.checked_mul(100))
                    .and_then(|n| n.checked_add(frac.parse().ok()?))
                    .ok_or(Failed)?;
                ticks.push(t);
            } else if let Some((name, pair)) = self.counter(line) {
                let counters = match ticks.len() {
                    1 => &mut previous,
                    2 => &mut current,
                    _ => return Err(Failed),
                };
                if counters.len() >= 4096 || counters.insert(name, pair).is_some() {
                    return Err(Failed);
                }
            }
        }
        if ticks.len() != 2 || current.is_empty() {
            return Err(Failed);
        }
        let elapsed = ticks[1].checked_sub(ticks[0]).filter(|t| *t > 0);
        let (a, b) = match self {
            Self::Network => ("↓", "↑"),
            Self::Disk => ("Read", "Written"),
        };
        Ok(current
            .into_iter()
            .map(|(name, reading)| {
                let (left, right) = reading.bytes;
                let paired = previous.get(name).and_then(|old| {
                    if old.device != reading.device {
                        return None;
                    }
                    let (old_left, old_right) = old.bytes;
                    Some((
                        old,
                        bytes_per_second(left, old_left, elapsed?)?,
                        bytes_per_second(right, old_right, elapsed?)?,
                    ))
                });
                let speed =
                    paired.map(|(_, l, r)| format!("{a} {}/s · {b} {}/s", bytes(l), bytes(r)));
                // Disk-only closed wire contract: device identity and exact end tick/bytes,
                // optionally followed by the exact baseline and byte rates for a proven pair.
                // Network rows continue to use only the existing display fields.
                let state = reading.device.map_or_else(String::new, |(major, minor)| {
                    let end = ticks[1];
                    let start = ticks[0];
                    let observed = format!("disk-io/1 {major} {minor} {end} {left} {right}");
                    match paired {
                        Some((old, l, r)) => {
                            let (old_l, old_r) = old.bytes;
                            format!("{observed} {start} {old_l} {old_r} {l} {r}")
                        }
                        None => format!("{observed} -"),
                    }
                });
                row(
                    name,
                    name,
                    format!("{a} {} · {b} {}", bytes(left), bytes(right)),
                    speed.unwrap_or_else(|| "Rate unavailable".to_owned()),
                    state,
                )
            })
            .collect())
    }
}

#[cfg(test)]
mod tests {
    use super::Counters::*;

    #[test]
    fn match_by_device_and_use_elapsed_host_time_not_row_order() {
        let sample = "@1.90\neth0: 0 1 0 0 0 0 0 0 100\nlo: 42 0 0 0 0 0 0 0 128\n@3.90\nlo: 42 0 0 0 0 0 0 0 128\neth0: 2048 1 0 0 0 0 0 0 612\n";
        let rows = Network.parse(sample).unwrap();
        assert_eq!(rows[0].id, "eth0");
        assert_eq!(rows[0].subtitle, "↓ 2.0 KiB · ↑ 612 B");
        assert_eq!(rows[0].detail, "↓ 1.0 KiB/s · ↑ 256 B/s");
        assert_eq!(rows[1].detail, "↓ 0 B/s · ↑ 0 B/s");
        assert!(rows.iter().all(|row| row.state.is_empty()));
        assert!(Network.parse("@1.00\n@2.00\nx: 1 2").is_err());
    }

    #[test]
    fn disk_pair_requires_the_same_kernel_device_and_uses_exact_elapsed_time() {
        let snapshot = "@5.00\n8 16 sdb 0 0 10 0 0 0 50\n@7.50\n8 16 sdb 0 0 20 0 0 0 55\n";
        let row = Disk.parse(snapshot).unwrap().remove(0);
        assert_eq!(
            row.state,
            "disk-io/1 8 16 750 10240 28160 500 5120 25600 2048 1024"
        );
        for missing_pair in [
            snapshot.replace("8 16 sdb 0 0 20", "9 16 sdb 0 0 20"),
            snapshot.replace("8 16 sdb 0 0 20", "8 17 sdb 0 0 20"),
            snapshot.replace("sdb 0 0 20", "sdc 0 0 20"),
            snapshot.replace("sdb 0 0 20", "sdb 0 0 9"),
            snapshot.replace("0 0 55", "0 0 48"),
            snapshot.replace("@7.50", "@4.50"),
        ] {
            let unavailable = Disk.parse(&missing_pair).unwrap().remove(0);
            assert_eq!(unavailable.detail, "Rate unavailable");
            assert!(unavailable.state.ends_with(" -"));
        }
    }

    #[test]
    fn account_for_kernel_sectors_resets_and_absent_baselines() {
        let disk = "@1.50\n8 0 sda 0 0 10 0 0 0 4\n@2.50\n8 0 sda 0 0 12 0 0 0 8\n8 1 sda1 0 0 2 0 0 0 1\n";
        let rows = Disk.parse(disk).unwrap();
        assert_eq!(rows[0].subtitle, "Read 6.0 KiB · Written 4.0 KiB");
        assert_eq!(rows[0].detail, "Read 1.0 KiB/s · Written 2.0 KiB/s");
        assert_eq!(rows[1].detail, "Rate unavailable");
        assert_eq!(
            rows[0].state,
            "disk-io/1 8 0 250 6144 4096 150 5120 2048 1024 2048"
        );
        assert_eq!(rows[1].state, "disk-io/1 8 1 250 1024 512 -");
        for bad in [disk.replace("2.50", "1.50"), disk.replace(" 12 ", " 3 ")] {
            assert_eq!(Disk.parse(&bad).unwrap()[0].detail, "Rate unavailable");
        }
        for bad in [
            disk.replace("@1.50", ""),
            disk.replace("@2.50", "@invalid"),
            disk.replace("sda1", "sda"),
            disk.replace("@2.50", "@2.50\n@3.00"),
        ] {
            assert!(Disk.parse(&bad).is_err());
        }
    }
}
