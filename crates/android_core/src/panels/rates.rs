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

    fn counter(self, line: &str) -> Option<(&str, (u64, u64))> {
        match self {
            Self::Network => {
                let (name, raw) = line.rsplit_once(':')?;
                let name = name.trim();
                let mut fields = raw.split_ascii_whitespace();
                let rx = fields.next()?.parse().ok()?;
                let tx = fields.nth(7)?.parse().ok()?;
                (!name.is_empty()).then_some((name, (rx, tx)))
            }
            Self::Disk => {
                let mut fields = line.split_ascii_whitespace();
                let name = fields.nth(2)?;
                // Linux reports 512-byte sectors even on 4 KiB devices.
                let read = fields.nth(2)?.parse::<u64>().ok()?.checked_mul(512)?;
                let written = fields.nth(3)?.parse::<u64>().ok()?.checked_mul(512)?;
                Some((name, (read, written)))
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
            .map(|(name, (left, right))| {
                let speed = previous.get(name).and_then(|&(old_left, old_right)| {
                    let rate = |after: u64, before| -> Option<String> {
                        let delta = u128::from(after.checked_sub(before)?);
                        let per_second = delta * 100 / u128::from(elapsed?);
                        Some(bytes(per_second.try_into().ok()?))
                    };
                    Some(format!(
                        "{a} {}/s · {b} {}/s",
                        rate(left, old_left)?,
                        rate(right, old_right)?
                    ))
                });
                row(
                    name,
                    name,
                    format!("{a} {} · {b} {}", bytes(left), bytes(right)),
                    speed.unwrap_or_else(|| "Rate unavailable".to_owned()),
                    "",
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
        assert!(Network.parse("@1.00\n@2.00\nx: 1 2").is_err());
    }

    #[test]
    fn account_for_kernel_sectors_resets_and_absent_baselines() {
        let disk = "@1.50\n8 0 sda 0 0 10 0 0 0 4\n@2.50\n8 0 sda 0 0 12 0 0 0 8\n8 1 sda1 0 0 2 0 0 0 1\n";
        let rows = Disk.parse(disk).unwrap();
        assert_eq!(rows[0].subtitle, "Read 6.0 KiB · Written 4.0 KiB");
        assert_eq!(rows[0].detail, "Read 1.0 KiB/s · Written 2.0 KiB/s");
        assert_eq!(rows[1].detail, "Rate unavailable");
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
