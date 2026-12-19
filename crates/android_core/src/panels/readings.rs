//! Supplementary, read-only host telemetry. Queries are bounded by the same
//! active workspace, time and stdout limits as the other resource panels.
//! No remote daemon, Bluetooth discovery, SSID lookup, process arguments,
//! descriptor contents or memory addresses are needed for these readings.
mod bluetooth;

use super::{PanelRow, machine, rates::Counters, row};
use crate::{
    metrics,
    ssh::{RemoteError, Session},
};
use std::sync::Arc;

#[derive(Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum MonitorSource {
    Highlights,
    Graphics,
    Wireless,
    Bluetooth,
    DiskCounters,
    ProcessMemory,
    ProcessIo,
    Descriptors,
    // Reserved for a deliberate one-shot read, never a MonitorPage source.
    BluetoothLinks,
}
use MonitorSource::*;

// One finite sample, not a background task. Reuse the same CPU accounting
// as the home chart, excluding guest times already counted under user/nice.
const SNAPSHOT: &str = r#"snapshot() {
    read -r cpu u n s i w h j t rest < /proc/stat || return 1
    [ "$cpu" = cpu ] || return 1
    awk -v counts="$u $n $s $i $w $h $j $t" '/^MemTotal:/ {m=$2} /^MemAvailable:/ {a=$2} END {if (!m || a=="") exit 1; print counts,m,a}' /proc/meminfo
}
snapshot && sleep 1 && snapshot || exit 1
"#;

const GRAPHICS: &str = r#"for dev in /sys/class/drm/card[0-9]*/device; do
    [ -d "$dev" ] || continue
    card=${dev%/*}
    card=${card##*/}
    case "$card" in *-*) continue;; esac
    for key in gpu_busy_percent mem_info_vram_used mem_info_vram_total; do
        [ -r "$dev/$key" ] || continue
        read -r n < "$dev/$key" || continue
        printf '%s\t%s\t%s\n' "$card" "$key" "$n"
    done
done
true"#;

const BLUETOOTH: &str = r#"for dev in /sys/class/rfkill/rfkill*; do
    [ -r "$dev/type" ] && read -r type < "$dev/type" && [ "$type" = bluetooth ] || continue
    read -r soft < "$dev/soft" && read -r hard < "$dev/hard" || continue
    printf '%s\t%s\t%s\n' "${dev##*/}" "$soft" "$hard"
done
true"#;

fn query(source: MonitorSource, target: &str) -> Option<String> {
    match source {
        ProcessMemory | ProcessIo | Descriptors => {
            let pid = machine::process_id(target)?;
            let command = match source {
                // smaps_rollup is the kernel's aggregate, not raw maps.
                ProcessMemory => {
                    "awk '/^(Rss|Pss|Pss_Anon|Pss_File|Pss_Shmem|Shared_Clean|Shared_Dirty|Private_Clean|Private_Dirty|Anonymous|Swap|SwapPss):/ {print}' smaps_rollup"
                }
                ProcessIo => {
                    "awk '/^(read_bytes|write_bytes|rchar|wchar|syscr|syscw):/ {print}' io"
                }
                Descriptors => "LC_ALL=C ls -1 fd",
                _ => return None,
            };
            // Work relative to this proc directory. A reused numeric PID cannot
            // redirect a subsequent step to a different process in this query.
            Some(format!("cd /proc/{pid} && {command}"))
        }
        _ if !target.is_empty() => None,
        Highlights => Some(format!("{SNAPSHOT}{}", machine::THERMAL)),
        Graphics => Some(GRAPHICS.into()),
        Wireless => Some("if [ -r /proc/net/wireless ]; then cat /proc/net/wireless; fi".into()),
        Bluetooth => Some(BLUETOOTH.into()),
        BluetoothLinks => Some(bluetooth::query()),
        DiskCounters => Some(Counters::Disk.query()),
    }
}

fn highlights(text: &str) -> Option<Vec<PanelRow>> {
    let mut lines = text.lines();
    let mut previous = None;
    metrics::sample(lines.next()?.as_bytes(), &mut previous);
    let (busy, used, total) = metrics::sample(lines.next()?.as_bytes(), &mut previous)?;
    let mut rows = vec![
        row("cpu", "CPU", format!("{busy:.1}%"), "1 second sample", ""),
        machine::ram(used, total)?,
    ];
    if let Some((_, label, milli)) = lines
        .filter_map(machine::temperature)
        .max_by_key(|entry| entry.2)
    {
        rows.push(row(
            "temp",
            "Highest sensor",
            format!("{:.1} °C", milli as f64 / 1000.),
            label,
            "",
        ));
    }
    Some(rows)
}

fn counter(source: MonitorSource, line: &str) -> Option<PanelRow> {
    match source {
        Graphics => {
            let mut parts = line.split('\t');
            let card = parts.next()?;
            let key = parts.next()?;
            let n = parts.next()?.parse::<u64>().ok()?;
            let (label, value) = match key {
                "gpu_busy_percent" if n <= 100 => ("GPU utilization", format!("{n}%")),
                "mem_info_vram_used" => ("Used VRAM", machine::bytes(n)),
                "mem_info_vram_total" => ("Total VRAM", machine::bytes(n)),
                _ => return None,
            };
            Some(row(format!("{card}:{key}"), label, value, card, ""))
        }
        Bluetooth => {
            let mut fields = line.split('\t');
            let device = fields.next()?;
            let number = device.strip_prefix("rfkill")?;
            let index: u32 = number.parse().ok()?;
            if index.to_string() != number {
                return None;
            }
            let state = match (fields.next()?, fields.next()?, fields.next()) {
                ("0", "0", None) => "Unblocked",
                ("1", "0", None) => "Software blocked",
                ("0", "1", None) => "Hardware blocked",
                ("1", "1", None) => "Hardware and software blocked",
                _ => return None,
            };
            Some(row(device, device, state, "Bluetooth radio switch", ""))
        }
        Wireless => {
            let (name, raw) = line.rsplit_once(':')?;
            let name = name.trim();
            let mut parts = raw.split_ascii_whitespace().skip(1);
            let mut number = || parts.next()?.trim_end_matches('.').parse::<i32>().ok();
            let quality = number()?;
            let level = number()?;
            let noise = number()?;
            // These legacy counters are driver-specific; quality may not be a
            // percentage and positive signal values are not reliably dBm.
            Some(row(
                name,
                name,
                format!("Signal {level}"),
                format!("Quality {quality} · Noise {noise} · Driver units"),
                "",
            ))
        }
        ProcessMemory | ProcessIo => {
            let (key, raw) = line.split_once(':')?;
            let raw = raw.trim();
            let value = match (source, key) {
                (ProcessIo, "syscr" | "syscw") => raw.parse::<u64>().ok()?.to_string(),
                (ProcessIo, "read_bytes" | "write_bytes" | "rchar" | "wchar") => {
                    machine::bytes(raw.parse().ok()?)
                }
                (ProcessMemory, _) => machine::bytes(
                    raw.strip_suffix(" kB")?
                        .parse::<u64>()
                        .ok()?
                        .checked_mul(1024)?,
                ),
                _ => return None,
            };
            Some(row(key, key, value, "", ""))
        }
        Descriptors => {
            let n = line.parse::<u32>().ok()?;
            let what = match n {
                0 => "Standard input",
                1 => "Standard output",
                2 => "Standard error",
                _ => "Open descriptor",
            };
            Some(row(n.to_string(), format!("FD {n}"), what, "", ""))
        }
        Highlights | DiskCounters | BluetoothLinks => None,
    }
}

fn parse(source: MonitorSource, text: &str) -> Result<Vec<PanelRow>, RemoteError> {
    if source == BluetoothLinks {
        return bluetooth::parse(text).ok_or(RemoteError::Failed);
    }
    if source == DiskCounters {
        return Counters::Disk.parse(text);
    }
    if source == Highlights {
        return highlights(text).ok_or(RemoteError::Failed);
    }
    let mut rows: Vec<_> = super::bounded_lines(text, 8192)?
        .filter_map(|line| counter(source, line))
        .collect();
    if rows.is_empty()
        && (!text.is_empty() && source != Wireless || matches!(source, ProcessMemory | ProcessIo))
    {
        return Err(RemoteError::Failed);
    }
    if source == Descriptors {
        rows.sort_unstable_by_key(|row| row.id.parse::<u32>().ok());
    }
    Ok(rows)
}

#[uniffi::export]
impl Session {
    pub async fn monitor(
        self: Arc<Self>,
        source: MonitorSource,
        target: String,
    ) -> Result<Vec<PanelRow>, RemoteError> {
        let command = query(source, &target).ok_or(RemoteError::Failed)?;
        parse(source, &self.exec(command).await?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cpu_working_set_and_maximum_real_sensor_are_consistent() {
        let sample = "10 10 10 70 0 0 0 0 2048 1024\n15 10 10 85 0 0 0 0 2048 512\n/cpu\tCPU\t54000\n/gpu\tGPU\t41300";
        let stats = parse(Highlights, sample).unwrap();
        assert_eq!(stats[0].subtitle, "25.0%");
        assert_eq!(stats[1].subtitle, "75.0%");
        assert_eq!(stats[2].subtitle, "54.0 °C");
        assert_eq!(stats[2].detail, "CPU");
        assert_eq!(
            parse(Highlights, sample.split("/cpu").next().unwrap())
                .unwrap()
                .len(),
            2
        );
        assert!(parse(Highlights, "10 0 0 0 0 0 0 0 512 0\n10 0 0 0 0 0 0 0 512 0").is_err());
        assert!(parse(Highlights, "no counters").is_err());
    }

    #[test]
    fn optional_devices_do_not_invent_percentages_or_networks() {
        for source in [Graphics, Wireless, Bluetooth] {
            assert!(parse(source, "").unwrap().is_empty());
            assert!(query(source, "lo").is_none());
        }
        assert!(counter(Graphics, "card0\tgpu_busy_percent\t123").is_none());
        assert_eq!(
            counter(Graphics, "card0\tgpu_busy_percent\t73")
                .unwrap()
                .subtitle,
            "73%"
        );
        assert_eq!(
            counter(Wireless, "eth1: 0000 55. -53. -256. 0 1")
                .unwrap()
                .subtitle,
            "Signal -53"
        );
        assert_eq!(
            counter(Bluetooth, "rfkill1\t1\t0").unwrap().subtitle,
            "Software blocked"
        );
    }

    #[test]
    fn ordinary_bluetooth_poll_retains_only_its_existing_rfkill_read() {
        assert_eq!(query(Bluetooth, "").as_deref(), Some(BLUETOOTH));
        assert!(!BLUETOOTH.contains("python"));
        assert!(
            query(BluetoothLinks, "")
                .unwrap()
                .contains("/usr/bin/python3 -I -S")
        );
        assert!(query(BluetoothLinks, "hci0").is_none());
    }

    #[test]
    fn bluetooth_keeps_both_blocks_and_never_promotes_unblocked_to_connected() {
        for (raw, status) in [
            ("rfkill0\t0\t0", "Unblocked"),
            ("rfkill1\t1\t0", "Software blocked"),
            ("rfkill2\t0\t1", "Hardware blocked"),
            ("rfkill3\t1\t1", "Hardware and software blocked"),
        ] {
            let radio = counter(Bluetooth, raw).unwrap();
            assert_eq!(radio.subtitle, status);
            assert_eq!(radio.detail, "Bluetooth radio switch");
            assert!(radio.state.is_empty());
        }
        for raw in [
            "hci0\t0\t0",
            "rfkill01\t0\t0",
            "rfkill4294967296\t0\t0",
            "rfkill2\t0\t2",
            "rfkill2\t1",
            "rfkill2\t1\t0\textra",
        ] {
            assert!(counter(Bluetooth, raw).is_none(), "{raw}");
        }
    }

    #[test]
    fn per_process_stats_require_a_single_decimal_pid() {
        for source in [ProcessMemory, ProcessIo, Descriptors] {
            for bad in ["", "001", "-", "2/../../tmp", "abc", "-1", "0", "1;false"] {
                assert!(query(source, bad).is_none());
            }
            let cmd = query(source, "123").unwrap();
            assert!(cmd.starts_with("cd /proc/123 && "));
            assert!(!cmd.contains("cmdline"));
            assert!(!cmd.contains("environ"));
        }
        assert_eq!(
            counter(ProcessMemory, "Pss: 48 kB").unwrap().subtitle,
            "48.0 KiB"
        );
        assert_eq!(
            counter(ProcessIo, "read_bytes: 8192").unwrap().subtitle,
            "8.0 KiB"
        );
        let rows = parse(Descriptors, "0\n1\n10\n9\n").unwrap();
        assert_eq!(rows[2].title, "FD 9");
        assert!(counter(Descriptors, "2 -> hidden").is_none());
        assert!(parse(Descriptors, &"1\n".repeat(8193)).is_err());
    }
}
