//! Bounded snapshots of ordinary, unprivileged Linux metrics. Missing sysfs
//! telemetry is absent rather than silently reported as zero. Process rows use
//! comm only; we deliberately never request arguments or environment values.
use super::{
    PanelRow,
    RemotePanel::{self, *},
    rates::Counters,
    row,
};
use crate::ssh::RemoteError::{self, Failed};
use serde_json::Value;

mod cpu;
mod disks;
mod storage;

pub(super) const THERMAL: &str = r#"for file in /sys/class/thermal/thermal_zone*/temp /sys/class/hwmon/hwmon*/temp*_input; do
    [ -r "$file" ] || continue
    read -r value < "$file" || continue
    directory=${file%/*}
    label=${directory##*/}
    if [ -r "$directory/type" ]; then read -r label < "$directory/type"; fi
    if [ -r "$directory/name" ]; then read -r label < "$directory/name"; fi
    title="${file%_input}_label"
    if [ -r "$title" ] && read -r field < "$title"; then label="$label · $field"; fi
    printf '%s\t%s\t%s\n' "$file" "$label" "$value"
done
true"#;

const FANS: &str = r#"for file in /sys/class/hwmon/hwmon*/fan*_input; do
    [ -r "$file" ] && read -r value < "$file" || continue
    title="${file%_input}_label"
    if [ -r "$title" ]; then read -r label < "$title" || continue
    else label=${file##*/}; label=${label%_input}; fi
    printf 'rpm\t%s\t%s\t%s\n' "$file" "$label" "$value"
done
true"#;

const POWER: &str = r#"for device in /sys/class/power_supply/*; do
    [ -r "$device/capacity" ] && [ -r "$device/status" ] || continue
    read -r capacity < "$device/capacity" || continue
    read -r status < "$device/status" || continue
    printf '%s\t%s\t%s' "${device##*/}" "$capacity" "$status"
    for key in power_now voltage_now cycle_count energy_full energy_full_design charge_full charge_full_design; do
        [ -r "$device/$key" ] && read -r n < "$device/$key" || continue
        printf '\t%s=%s' "$key" "$n"
    done
    if [ "$status" = Discharging ] &&
        [ -r "$device/type" ] && read -r supply_type < "$device/type" &&
        [ "$supply_type" = Battery ] &&
        [ -r "$device/time_to_empty_avg" ] && read -r seconds < "$device/time_to_empty_avg" &&
        read -r checked_status < "$device/status" && [ "$checked_status" = Discharging ]; then
        printf '\tsupply_type=Battery\ttime_to_empty_avg=%s' "$seconds"
    fi
    printf '\n'
done
true"#;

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
        NetworkIo => return Some(Counters::Network.query()),
        Temperatures => return Some(format!("{THERMAL}\n{FANS}")),
        Storage => "LC_ALL=C df -P -k",
        Cpu => return Some(cpu::query()),
        WholeDisks => return Some(disks::query()),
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

pub(super) fn ram(used: u64, total: u64) -> Option<PanelRow> {
    if total == 0 {
        return None;
    }
    Some(row(
        "ram",
        "Memory",
        format!("{:.1}%", 100.0 * used as f64 / total as f64),
        format!(
            "{} / {}",
            bytes(used.checked_mul(1024)?),
            bytes(total.checked_mul(1024)?)
        ),
        "",
    ))
}

// Compute the graph from the same meminfo as the table. MemFree is not
// interchangeable with MemAvailable on a host without that counter.
fn memory_summary(text: &str) -> Option<PanelRow> {
    let kib = |key: &str| {
        text.lines()
            .find_map(|line| line.strip_prefix(key))?
            .trim()
            .strip_suffix(" kB")?
            .parse::<u64>()
            .ok()
    };
    let total = kib("MemTotal:")?;
    ram(total.checked_sub(kib("MemAvailable:")?)?, total)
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

// Linux power_supply reports micro-units. Keep each battery separate; a
// missing design capacity is not an estimate of battery health.
fn power_detail<'a>(status: &str, fields: impl Iterator<Item = &'a str>) -> String {
    let fields: Vec<_> = fields.filter_map(|f| f.split_once('=')).collect();
    let mut details = Vec::new();
    for &(key, value) in &fields {
        let Ok(value) = value.parse::<u64>() else {
            continue;
        };
        match key {
            "power_now" => details.push(format!("{:.2} W", value as f64 / 1e6)),
            "voltage_now" if value > 0 => details.push(format!("{:.2} V", value as f64 / 1e6)),
            // Generic sysfs-class-power ABI: zero means cycle count information is absent.
            "cycle_count" if value > 0 => details.push(format!("{value} cycles")),
            _ => {}
        }
    }
    let single = |key| {
        let mut matches = fields.iter().filter_map(|&(k, v)| (k == key).then_some(v));
        let value = matches.next()?;
        matches.next().is_none().then_some(value)
    };
    // Drivers may report either pair (µWh or µAh). Do not convert between the
    // two or combine fields from different measures; preserve a valid >100%.
    let pair = |full, design| {
        let positive = |key| {
            let text = single(key)?;
            text.parse::<u64>()
                .ok()
                .filter(|n| *n > 0 && n.to_string() == text)
        };
        Some((positive(full)?, positive(design)?))
    };
    if let Some((full, design)) = pair("energy_full", "energy_full_design")
        .or_else(|| pair("charge_full", "charge_full_design"))
    {
        details.push(format!(
            "Full/design {:.1}%",
            100.0 * full as f64 / design as f64
        ));
    }
    // This is a driver-averaged time in seconds, not an estimate derived from watts.
    // https://docs.kernel.org/power/power_supply_class.html
    if status == "Discharging"
        && single("supply_type") == Some("Battery")
        && let Some(seconds) = single("time_to_empty_avg")
            .and_then(|v| v.parse::<u32>().ok().filter(|n| n.to_string() == v))
            .filter(|n| (1..=604_800).contains(n))
    {
        details.push(format!("Driver remaining {seconds} s"));
    }
    details.join(" · ")
}

fn sensor(panel: RemotePanel, line: &str) -> Option<PanelRow> {
    match panel {
        Processes => process(line),
        ProcessDetail => {
            let (field, value) = line.split_once(':')?;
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
        Temperatures => {
            if let Some(fan) = line.strip_prefix("rpm\t") {
                let mut parts = fan.split('\t');
                let path = parts.next()?;
                let label = parts.next()?;
                let speed = parts.next()?.parse::<u32>().ok()?;
                return Some(row(path, label, format!("{speed} RPM"), path, ""));
            }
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
            let status = fields.next()?;
            Some(row(
                label,
                label,
                status,
                power_detail(status, fields),
                format!("{level}%"),
            ))
        }
        Storage => storage::mount(line),
        _ => None,
    }
}

fn journal(n: usize, line: &str) -> Result<PanelRow, RemoteError> {
    let value: Value = serde_json::from_str(line).map_err(|_| Failed)?;
    if !value.is_object() {
        return Err(Failed);
    }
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
    if panel == NetworkIo {
        return Counters::Network.parse(text);
    }
    if panel == Cpu {
        return cpu::parse(text);
    }
    if panel == WholeDisks {
        return disks::parse(text);
    }
    let limit = if panel == Journal {
        300
    } else {
        super::MAX_ROWS
    };
    let lines = super::bounded_lines(text, limit)?;
    if panel == Journal {
        return lines
            .enumerate()
            .map(|(n, line)| journal(n, line))
            .collect();
    }
    let mut rows: Vec<_> = lines.filter_map(|line| sensor(panel, line)).collect();
    if rows.is_empty() && (!text.trim().is_empty() || !matches!(panel, Temperatures | Battery)) {
        return Err(Failed);
    }
    if panel == Memory {
        rows.extend(memory_summary(text));
    }
    Ok(rows)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn malformed_data_is_not_zero() {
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
        assert_eq!(disk.subtitle, "1048576 2097152 1048576");
    }

    #[test]
    fn memory_chart_requires_a_consistent_available_reading() {
        let rows = parse(Memory, "MemAvailable:   512 kB\nMemTotal: 2048 kB\n").unwrap();
        assert_eq!(rows.len(), 3);
        assert_eq!(rows[2].id, "ram");
        assert_eq!(rows[2].subtitle, "75.0%");
        assert_eq!(rows[2].detail, "1.5 MiB / 2.0 MiB");
        for raw in [
            "MemTotal: 2048 kB\nMemFree: 1024 kB",
            "MemTotal: 1024 kB\nMemAvailable: 2048 kB",
            "MemTotal: 0 kB\nMemAvailable: 0 kB",
            "MemTotal: 2048 kB\nMemAvailable: 1 MB",
            "MemTotal: 18446744073709551615 kB\nMemAvailable: 1 kB",
        ] {
            let rows = parse(Memory, raw).unwrap();
            assert!(!rows.is_empty());
            assert!(!rows.iter().any(|row| row.id == "ram"));
        }
    }

    #[test]
    fn optional_fans_and_battery_telemetry_have_distinct_units() {
        let fan = sensor(Temperatures, "rpm\t/sys/demo\tfan1\t1650").unwrap();
        assert_eq!(fan.subtitle, "1650 RPM");
        let supply=sensor(Battery,"BAT1\t63\tDischarging\tpower_now=5800000\tvoltage_now=3990000\tcycle_count=20\tenergy_full=30000000\tenergy_full_design=40000000").unwrap();
        assert_eq!(
            supply.detail,
            "5.80 W · 3.99 V · 20 cycles · Full/design 75.0%"
        );
        let missing = sensor(
            Battery,
            "BAT0\t0\tUnknown\tpower_now=?\tenergy_full=1200\tenergy_full_design=0",
        )
        .unwrap();
        assert!(missing.detail.is_empty());
        assert!(parse(Journal, &"{}\n".repeat(301)).is_err());
        assert!(parse(Cpu, &"x\t1\n".repeat(16_385)).is_err());
    }

    #[test]
    fn design_capacity_uses_one_positive_pair_from_one_supply() {
        let detail = |line: &str| power_detail("Full", line.split('\t'));
        for (line, expected) in [
            (
                "charge_full=4080\tcharge_full_design=4000",
                "Full/design 102.0%",
            ),
            (
                "energy_full=30\tenergy_full_design=40\tcharge_full=3\tcharge_full_design=5",
                "Full/design 75.0%",
            ),
            (
                "energy_full=30\tcharge_full=3\tcharge_full_design=5",
                "Full/design 60.0%",
            ),
            ("energy_full=30\tcharge_full_design=40", ""),
            ("charge_full=30\tenergy_full_design=40", ""),
            ("charge_full=30\tcharge_full=31\tcharge_full_design=40", ""),
            ("charge_full=30\tcharge_full_design=-40", ""),
            ("charge_full=30\tcharge_full_design=0", ""),
            ("charge_full=+30\tcharge_full_design=40", ""),
            ("capacity=75\tcharge_now=30\tcharge_full_design=40", ""),
        ] {
            assert_eq!(detail(line), expected, "{line}");
        }
    }

    #[test]
    fn power_detail_requires_a_bounded_average_for_discharging_batteries() {
        let fields = "power_now=0\tcycle_count=0\tsupply_type=Battery\ttime_to_empty_avg=15300";
        assert_eq!(
            power_detail("Discharging", fields.split('\t')),
            "0.00 W · Driver remaining 15300 s"
        );
        for status in ["Charging", "Full", "Not charging", "discharging", "Unknown"] {
            assert_eq!(power_detail(status, fields.split('\t')), "0.00 W");
        }
        for fields in [
            "supply_type=USB\ttime_to_empty_avg=15300",
            "time_to_empty_avg=15300",
            "supply_type=Battery\ttime_to_empty_now=15300",
            "supply_type=Battery\ttime_to_empty_avg=0",
            "supply_type=Battery\ttime_to_empty_avg=-1",
            "supply_type=Battery\ttime_to_empty_avg=+1",
            "supply_type=Battery\ttime_to_empty_avg=05300",
            "supply_type=Battery\ttime_to_empty_avg=604801",
            "supply_type=Battery\ttime_to_empty_avg=15300\ttime_to_empty_avg=15300",
            "supply_type=Battery\tsupply_type=Battery\ttime_to_empty_avg=15300",
        ] {
            assert_eq!(
                power_detail("Discharging", fields.split('\t')),
                "",
                "{fields}"
            );
        }
        assert_eq!(
            power_detail(
                "Discharging",
                [
                    "cycle_count=132",
                    "supply_type=Battery",
                    "time_to_empty_avg=604800"
                ]
                .into_iter()
            ),
            "132 cycles · Driver remaining 604800 s"
        );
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
    fn journal_rejects_json_records_that_are_not_objects() {
        for invalid in [r#"[]"#, r#""message""#, "null", "true", "7"] {
            assert!(matches!(parse(Journal, invalid), Err(Failed)));
            let mixed = format!("{{\"MESSAGE\":\"valid\"}}\n{invalid}");
            assert!(matches!(parse(Journal, &mixed), Err(Failed)));
        }
    }

    #[test]
    fn journal_distinguishes_missing_and_empty_message_fields() {
        let fixtures = [
            "{}",
            r#"{"MESSAGE":null}"#,
            r#"{"MESSAGE":""}"#,
            r#"{"MESSAGE":[]}"#,
        ]
        .join("\n");
        let rows = parse(Journal, &fixtures).unwrap();
        assert_eq!(rows.len(), 4);
        assert_eq!(rows[0].title, "(No message field)");
        assert_eq!(rows[1].title, "(No message field)");
        assert_eq!(rows[2].title, "");
        assert_eq!(rows[3].title, "");
    }

    #[test]
    fn journal_rejects_invalid_binary_message_bytes() {
        for invalid in [
            r#"{"MESSAGE":[-1]}"#,
            r#"{"MESSAGE":[256]}"#,
            r#"{"MESSAGE":["65"]}"#,
        ] {
            assert!(matches!(parse(Journal, invalid), Err(Failed)));
        }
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
