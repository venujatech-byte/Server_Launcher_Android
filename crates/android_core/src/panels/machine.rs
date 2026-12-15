//! Bounded snapshots of ordinary, unprivileged Linux metrics. Missing sysfs
//! telemetry is absent rather than silently reported as zero. Process rows use
//! comm only; we deliberately never request arguments or environment values.
use super::{
    PanelRow,
    RemotePanel::{self, *},
    row,
};
use crate::ssh::RemoteError::{self, Failed};
use serde_json::Value;

pub(super) const THERMAL: &str = r#"for file in /sys/class/thermal/thermal_zone*/temp /sys/class/hwmon/hwmon*/temp*_input; do
    [ -r "$file" ] || continue
    read -r value < "$file" || continue
    directory=$(dirname "$file") || continue
    label=$(basename "$directory")
    if [ -r "$directory/type" ]; then read -r label < "$directory/type"; fi
    if [ -r "$directory/name" ]; then read -r label < "$directory/name"; fi
    printf '%s\t%s\t%s\n' "$file" "$label" "$value"
done
true"#;

const POWER: &str = r#"for device in /sys/class/power_supply/*; do
    [ -r "$device/capacity" ] && [ -r "$device/status" ] || continue
    read -r capacity < "$device/capacity" || continue
    read -r status < "$device/status" || continue
    printf '%s\t%s\t%s\n' "$(basename "$device")" "$capacity" "$status"
done
true"#;

const CPU_INFO: &str = r#"LC_ALL=C awk -F ': *' '/^processor[ \t]*:/ {n++} /^model name[ \t]*:|^Hardware[ \t]*:/ {if(!model) model=$2} END {if(model) print "Model\t" model; if(n) print "Logical processors\t" n}' /proc/cpuinfo
awk '{print "Load average (1 / 5 / 15 min)\t" $1 " / " $2 " / " $3}' /proc/loadavg"#;

pub(super) fn process_id(target: &str) -> Option<u32> {
    let pid = target.parse::<u32>().ok()?;
    (pid != 0 && pid.to_string() == target).then_some(pid)
}

pub(super) fn query(panel: RemotePanel, target: &str) -> Option<String> {
    if panel == ProcessDetail {
        let pid = process_id(target)?;
        return Some(format!(
            "awk '/^(Name|State|Pid|PPid|Uid|Gid|VmSize|VmRSS|VmSwap|Threads|voluntary_ctxt_switches|nonvoluntary_ctxt_switches):/ {{print}}' /proc/{pid}/status"
        ));
    }
    if !target.is_empty() {
        return None;
    }
    Some(match panel {
        Processes => "LC_ALL=C ps -eo pid=,user=,pcpu=,pmem=,rss=,stat=,comm= --sort=-pcpu",
        Memory => "cat /proc/meminfo",
        NetworkIo => "cat /proc/net/dev",
        Temperatures => THERMAL,
        Storage => "LC_ALL=C df -P -k",
        Cpu => CPU_INFO,
        Battery => POWER,
        Journal => "journalctl --no-pager --quiet --lines=300 --output=json --output-fields=MESSAGE,PRIORITY,_SYSTEMD_UNIT,SYSLOG_IDENTIFIER",
        _ => return None,
    }.into())
}

pub(super) fn bytes(count: u64) -> String {
    let mut size = count as f64;
    for unit in ["B", "KiB", "MiB", "GiB", "TiB", "PiB"] {
        if size < 1024.0 {
            return if unit == "B" {
                format!("{count} B")
            } else {
                format!("{size:.1} {unit}")
            };
        }
        size /= 1024.0;
    }
    format!("{size:.1} EiB")
}

fn kib(text: &str) -> Option<String> {
    Some(bytes(text.parse::<u64>().ok()?.checked_mul(1024)?))
}

fn process(line: &str) -> Option<PanelRow> {
    let mut cols = line.split_ascii_whitespace();
    let pid = cols.next()?.parse::<u32>().ok()?;
    if pid == 0 {
        return None;
    }
    let user = cols.next()?;
    let cpu = cols.next()?.parse::<f64>().ok()?;
    let memory = cols.next()?.parse::<f64>().ok()?;
    if !cpu.is_finite() || !memory.is_finite() || cpu < 0. || memory < 0. {
        return None;
    }
    let rss = kib(cols.next()?)?;
    let status = cols.next()?;
    let name = cols.collect::<Vec<_>>().join(" ");
    if name.is_empty() {
        return None;
    }
    Some(row(
        pid.to_string(),
        name,
        format!("PID {pid} · {user}"),
        format!("{rss} resident · {memory:.1}% memory · {status}"),
        format!("{cpu:.1}% CPU"),
    ))
}

pub(super) fn temperature(line: &str) -> Option<(&str, &str, i32)> {
    let mut fields = line.split('\t');
    let id = fields.next()?;
    let label = fields.next()?;
    let raw = fields.next()?.parse::<i32>().ok()?;
    (-273_150..=300_000)
        .contains(&raw)
        .then_some((id, label, raw))
}

fn sensor(panel: RemotePanel, line: &str) -> Option<PanelRow> {
    match panel {
        Processes => process(line),
        ProcessDetail | Cpu => {
            let (field, value) = line.split_once(if panel == Cpu { '\t' } else { ':' })?;
            Some(row(field, field, value.trim(), "", ""))
        }
        Memory => {
            let (field, raw) = line.split_once(':')?;
            let label = match field {
                "MemTotal" => "Total RAM",
                "MemAvailable" => "Available RAM",
                "MemFree" => "Free RAM",
                "Cached" => "Cached",
                "Buffers" => "Buffers",
                "SwapTotal" => "Total swap",
                "SwapFree" => "Free swap",
                "Slab" => "Kernel slab",
                "Dirty" => "Pending writes",
                _ => return None,
            };
            let size = kib(raw.trim().strip_suffix(" kB")?)?;
            Some(row(field, label, size, "", ""))
        }
        NetworkIo => {
            let (name, raw) = line.rsplit_once(':')?;
            let mut fields = raw.split_ascii_whitespace();
            let rx = bytes(fields.next()?.parse().ok()?);
            let tx = bytes(fields.nth(7)?.parse().ok()?);
            let name = name.trim();
            if name.is_empty() {
                return None;
            }
            Some(row(
                name,
                name,
                format!("↓ {rx} · ↑ {tx}"),
                "Interface byte counters",
                "",
            ))
        }
        Temperatures => {
            let (id, label, raw) = temperature(line)?;
            Some(row(
                id,
                label,
                format!("{:.1} °C", raw as f64 / 1000.),
                id,
                "",
            ))
        }
        Battery => {
            let mut fields = line.split('\t');
            let label = fields.next()?;
            let level = fields.next()?.parse::<u8>().ok()?;
            if level > 100 {
                return None;
            }
            Some(row(label, label, fields.next()?, "", format!("{level}%")))
        }
        Storage => {
            let mut fields = line.split_ascii_whitespace();
            let dev = fields.next()?;
            let total = kib(fields.next()?)?;
            let used = kib(fields.next()?)?;
            let available = kib(fields.next()?)?;
            let fraction = fields.next()?.strip_suffix('%')?.parse::<u32>().ok()?;
            let mount = fields.collect::<Vec<_>>().join(" ");
            if !mount.starts_with('/') {
                return None;
            }
            Some(row(
                &mount,
                &mount,
                format!("{used} / {total}"),
                format!("{dev} · {available} available"),
                format!("{fraction}%"),
            ))
        }
        _ => None,
    }
}

fn journal(n: usize, line: &str) -> Result<PanelRow, RemoteError> {
    let value: Value = serde_json::from_str(line).map_err(|_| Failed)?;
    let message = match &value["MESSAGE"] {
        Value::String(s) => s.clone(),
        Value::Array(bytes) => {
            let data = bytes
                .iter()
                .map(|v| u8::try_from(v.as_u64()?).ok())
                .collect::<Option<Vec<_>>>()
                .ok_or(Failed)?;
            String::from_utf8_lossy(&data).into_owned()
        }
        Value::Null => "(No message field)".into(),
        _ => return Err(Failed),
    };
    let source = value["_SYSTEMD_UNIT"]
        .as_str()
        .or_else(|| value["SYSLOG_IDENTIFIER"].as_str())
        .unwrap_or("journal");
    let stamp = value["__REALTIME_TIMESTAMP"]
        .as_str()
        .and_then(|v| v.parse::<u64>().ok())
        .map(|us| {
            let t = us / 1_000_000;
            format!("{:02}:{:02}:{:02} UTC", t / 3600 % 24, t / 60 % 60, t % 60)
        })
        .unwrap_or_default();
    let severity = match value["PRIORITY"].as_str() {
        Some("0" | "1" | "2" | "3") => "Error",
        Some("4") => "Warning",
        Some("7") => "Debug",
        Some("5" | "6") => "Info",
        _ => "Log",
    };
    Ok(row(n.to_string(), message, source, stamp, severity))
}

pub(super) fn parse(panel: RemotePanel, text: &str) -> Result<Vec<PanelRow>, RemoteError> {
    if panel == Journal {
        return text
            .lines()
            .enumerate()
            .map(|(n, line)| journal(n, line))
            .collect();
    }
    let rows: Vec<_> = text
        .lines()
        .filter_map(|line| sensor(panel, line))
        .collect();
    if rows.is_empty() && (!text.trim().is_empty() || !matches!(panel, Temperatures | Battery)) {
        return Err(Failed);
    }
    Ok(rows)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn counters_are_not_rates_and_malformed_data_is_not_zero() {
        let nic = sensor(NetworkIo, "  wlan0: 2048 1 0 0 0 0 0 0 4096 2 0 0 0 0 0 0").unwrap();
        assert_eq!(nic.subtitle, "↓ 2.0 KiB · ↑ 4.0 KiB");
        assert!(sensor(NetworkIo, "x: 1 2").is_none());
        assert!(sensor(Battery, "BAT0\t101\tUnknown").is_none());
        assert!(parse(Battery, "").unwrap().is_empty());
        assert_eq!(
            sensor(Temperatures, "/zone/temp\tCPU\t42100")
                .unwrap()
                .subtitle,
            "42.1 °C"
        );
        assert_eq!(
            sensor(Memory, "MemTotal:      1048576 kB")
                .unwrap()
                .subtitle,
            "1.0 GiB"
        );
        assert!(sensor(Memory, "MemFree: 18446744073709551615 kB").is_none());
        assert!(parse(Memory, "not available").is_err());
        let disk = sensor(Storage, "/dev/demo  2048 1024 1024 50% /a dir").unwrap();
        assert_eq!(disk.title, "/a dir");
        assert_eq!(disk.state, "50%");
    }

    #[test]
    fn process_details_never_accept_shell_or_pid_ranges() {
        let item = process(" 1200 demo 3.5 0.1 8192 S worker pool").unwrap();
        assert_eq!(item.id, "1200");
        assert_eq!(item.title, "worker pool");
        assert!(
            query(ProcessDetail, &item.id)
                .unwrap()
                .ends_with("/proc/1200/status")
        );
        for pid in ["0001", "-1", "1;false", "0", "", "5-10"] {
            assert!(query(ProcessDetail, pid).is_none());
        }
        let command = query(Processes, "").unwrap();
        assert!(command.contains("comm="));
        assert!(!command.contains("args"));
    }

    #[test]
    fn journal_handles_text_and_byte_arrays() {
        let fixtures = "{\"MESSAGE\":\"Hello\",\"PRIORITY\":\"4\",\"_SYSTEMD_UNIT\":\"demo.service\",\"__REALTIME_TIMESTAMP\":\"3600000000\"}\n{\"MESSAGE\":[65,66],\"PRIORITY\":\"3\"}\n";
        let rows = parse(Journal, fixtures).unwrap();
        assert_eq!(rows[0].state, "Warning");
        assert_eq!(rows[0].detail, "01:00:00 UTC");
        assert_eq!(rows[1].title, "AB");
        assert_eq!(rows[1].state, "Error");
    }
}
