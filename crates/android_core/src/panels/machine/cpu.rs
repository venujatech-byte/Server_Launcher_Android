//! Passive CPU details from the existing SSH CPU snapshot. The clock rows
//! name Linux logical CPUs, not separate physical sensors or a measured rate.
use super::{Failed, PanelRow, RemoteError, row};
use std::collections::BTreeMap;

const MAX_CLOCKS: usize = 256;
const MAX_CLOCK_LINE: usize = 31; // 256 records plus newlines fit in 8 KiB.
const MAX_CPUINFO_LINES: usize = 16_384;
const MAX_CPUINFO_BYTES: usize = 1024 * 1024;
const SUMMARY: [&str; 6] = [
    "Architecture",
    "Model",
    "Logical processors",
    "Physical cores",
    "Mean reported clock",
    "Load average (1 / 5 / 15 min)",
];

// One awk process, not a loop of shell commands. Use only valid processor
// IDs from /proc/cpuinfo and two fixed, kernel-defined cpufreq attributes.
const SCAN: &str = r#"
    function trim(v) { sub(/^[ \t]+/, "", v); sub(/[ \t]+$/, "", v); return v }
    function mhz(v) {
        return length(v) <= 13 && v ~ /^[0-9]+([.][0-9]+)?$/ && v + 0 >= 0.001 && v + 0 <= 100000
    }
    function sys_clock(path,   khz, ok) {
        ok = (getline khz < path)
        close(path)
        if (ok == 1 && length(khz) <= 9 && khz ~ /^[0-9]+$/ && khz + 0 > 0 && khz + 0 <= 100000000)
            return khz / 1000
        return 0
    }
    {
        bytes += length($0) + 1
        if (NR > max_lines || bytes > max_bytes) { clipped=1; exit }
    }
    /^[ \t]*$/ { cpu=""; package=""; next }
    /^processor[ \t]*:/ {
        n++; package=""; cpu=trim($2)
        if (length(cpu) > 5 || cpu !~ /^(0|[1-9][0-9]*)$/ || cpu + 0 > 65535) cpu=""
        else if (!(cpu in known)) {
            if (kept < max_clocks) { known[cpu]=1; ordered[++kept]=cpu }
            else cpu=""
        }
    }
    /^(model name|Hardware)[ \t]*:/ {if (!model) model=substr($2, 1, 512)}
    /^cpu MHz[ \t]*:/ {
        clock=trim($2)
        if (mhz(clock)) {
            freq+=clock; speeds++
            if (cpu != "") fallback[cpu]=clock + 0
        }
    }
    /^physical id[ \t]*:/ {package=$2}
    /^core id[ \t]*:/ {if (package!="" && $2!="") ids[package, $2]=1}
    END {
        if (model) print "Model\t" model
        if (!clipped) {
            if (n) print "Logical processors\t" n
            for (id in ids) cores++
            if (cores) print "Physical cores\t" cores
            if (speeds) printf "Mean reported clock\t%.0f MHz\n",freq/speeds
        }
        for (i=1; i<=kept; i++) {
            id=ordered[i]
            base="/sys/devices/system/cpu/cpu" id "/cpufreq/"
            clock=sys_clock(base "scaling_cur_freq"); source="s"
            if (!clock) { clock=sys_clock(base "cpuinfo_cur_freq"); source="h" }
            if (!clock && id in fallback) { clock=fallback[id]; source="p" }
            if (clock) printf "clock\t%s\t%s\t%.3f\n",id,source,clock
        }
    }
"#;

pub(super) fn query() -> String {
    format!(
        r#"architecture=$(uname -m) && printf 'Architecture\t%.64s\n' "$architecture"
LC_ALL=C awk -F ': *' -v max_clocks={MAX_CLOCKS} -v max_lines={MAX_CPUINFO_LINES} -v max_bytes={MAX_CPUINFO_BYTES} '{SCAN}' /proc/cpuinfo
awk 'NR == 1 {{printf "Load average (1 / 5 / 15 min)\t%.16s / %.16s / %.16s\n",$1,$2,$3; exit}}' /proc/loadavg"#
    )
}

fn clock(value: &str) -> Option<(u16, PanelRow)> {
    let (number, value) = value.split_once('\t')?;
    let cpu = number.parse::<u16>().ok()?;
    if cpu.to_string() != number {
        return None;
    }
    let (origin, value) = value.split_once('\t')?;
    let detail = match origin {
        "s" => "Scaling driver report",
        "h" => "Hardware reading",
        "p" => "/proc/cpuinfo report",
        _ => return None,
    };
    let (whole, fraction) = value.split_once('.')?;
    if whole.is_empty()
        || whole.len() > 6
        || fraction.len() != 3
        || !whole
            .bytes()
            .chain(fraction.bytes())
            .all(|b| b.is_ascii_digit())
        || !(0.001..=100_000.0).contains(&value.parse::<f64>().ok()?)
    {
        return None;
    }
    let mhz = value.trim_end_matches('0').trim_end_matches('.');
    Some((
        cpu,
        row(
            format!("clock:{cpu}"),
            format!("CPU {cpu} clock"),
            format!("{mhz} MHz"),
            detail,
            "",
        ),
    ))
}

pub(super) fn parse(text: &str) -> Result<Vec<PanelRow>, RemoteError> {
    if text.len() > MAX_CLOCKS * (MAX_CLOCK_LINE + 1) + 1024 {
        return Err(Failed);
    }
    let mut rows = Vec::new();
    let mut clocks = BTreeMap::new();
    for line in super::super::bounded_lines(text, MAX_CLOCKS + SUMMARY.len())? {
        let Some((field, value)) = line.split_once('\t') else {
            continue;
        };
        if field == "clock" {
            if line.len() <= MAX_CLOCK_LINE
                && clocks.len() < MAX_CLOCKS
                && let Some((cpu, row)) = clock(value)
            {
                clocks.entry(cpu).or_insert(row);
            }
        } else if SUMMARY.contains(&field) && value.len() <= 512 && !value.trim().is_empty() {
            rows.push(row(field, field, value.trim(), "", ""));
        }
    }
    rows.extend(clocks.into_values());
    (!rows.is_empty()).then_some(rows).ok_or(Failed)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_positive_clock_rows_are_sorted_by_actual_cpu_id() {
        let sample = "Model\tExample\nMean reported clock\t1200 MHz\n\
            clock\t30\tp\t0.001\nclock\t8\th\t850.125\nclock\t2\ts\t1600.000\n\
            clock\t2\th\t1000.000\nclock\t1\ts\t0.000\nclock\t4\ts\t100000.001\n\
            clock\t3\tp\tNaN\nclock\t0\td\t1000.000\nclock\t65536\th\t1000.000\n\
            clock\t1/../2\ts\t1000.000\nclock\t+7\th\t1000.000\nclock\t01\th\t1000.000\n\
            clock\t5\th\t1e3\nclock\t6\ts\t2.000\textra\nclock\t7\ts\t200.00";
        let rows = parse(sample).unwrap();
        assert_eq!(
            rows.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(),
            [
                "Model",
                "Mean reported clock",
                "clock:2",
                "clock:8",
                "clock:30"
            ]
        );
        assert_eq!(rows[1].subtitle, "1200 MHz");
        assert_eq!(rows[2].title, "CPU 2 clock");
        assert_eq!(rows[2].subtitle, "1600 MHz");
        assert_eq!(rows[2].detail, "Scaling driver report");
        assert_eq!(rows[3].subtitle, "850.125 MHz");
        assert_eq!(rows[3].detail, "Hardware reading");
        assert_eq!(rows[4].subtitle, "0.001 MHz");
        assert_eq!(rows[4].detail, "/proc/cpuinfo report");
        assert_eq!(parse("Architecture\tx86_64").unwrap().len(), 1);
    }

    #[test]
    fn clock_paths_and_output_are_bounded() {
        let command = query();
        assert!(command.contains("-v max_clocks=256 -v max_lines=16384 -v max_bytes=1048576"));
        assert!(command.contains("base=\"/sys/devices/system/cpu/cpu\" id \"/cpufreq/\""));
        assert!(command.contains("cpu !~ /^(0|[1-9][0-9]*)$/ || cpu + 0 > 65535"));
        assert_eq!(command.matches("getline").count(), 1);
        assert_eq!(command.matches("sys_clock(base ").count(), 2);
        assert!(command.contains("base \"scaling_cur_freq\""));
        assert!(command.contains("base \"cpuinfo_cur_freq\""));
        assert!(!command.contains("find "));
        assert!(!command.contains("/sys/class/"));
        assert!(super::super::query(super::super::Cpu, "1/../../proc").is_none());
        let mut sample = (0..MAX_CLOCKS + 1)
            .rev()
            .map(|id| format!("clock\t{id}\ts\t1010.000\n"))
            .collect::<String>();
        assert_eq!(parse(&sample).unwrap().len(), MAX_CLOCKS);
        assert!(parse(&"x".repeat(9217)).is_err());
        sample.push_str(&"clock\t0\ts\t1000.000\n".repeat(SUMMARY.len()));
        assert!(parse(&sample).is_err());
    }
}
