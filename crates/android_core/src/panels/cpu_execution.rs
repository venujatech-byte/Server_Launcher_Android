//! One foreground Linux CPU execution sample. No process or device details.
use super::bounded_lines;
use crate::ssh::{
    RemoteError::{self, Failed, Offline},
    Session,
};
use std::{collections::BTreeMap, str::Lines, sync::Arc};

const MAX_CPUS: usize = 256;
const MAX_LINE: usize = 256;
const MAX_BYTES: usize = 128 * 1024;
const BEFORE: &str = "SL_CPU_BEFORE";
const AFTER: &str = "SL_CPU_AFTER";
const COMPLETE: &str = "SL_CPU_COMPLETE";

// Linux prints aggregate cpu, the online cpuN rows, then intr. Require the
// boundary, never send the aggregate, IRQ counts or any other proc data.
// Keep decimal text intact; awk's numeric types can lose integer precision.
const SCAN: &str = r#"
    NR == 1 {
        if ($1 != "cpu") exit 1
        next
    }
    /^intr[ \t]/ {
        complete=1
        exit
    }
    {
        if (++n > max_cpus || length($0) > max_line ||
            $1 !~ /^cpu(0|[1-9][0-9]*)$/ || length($1) > 8 || NF < 9 || NF > 11) exit 1
        for (i=2; i<=NF; i++)
            if ($i !~ /^[0-9]+$/ || length($i) > 20) exit 1
        print
    }
    END { if (!complete || !n) exit 1 }
"#;

fn command() -> String {
    format!(
        r#"cpu_snapshot() {{
    LC_ALL=C awk -v max_cpus={MAX_CPUS} -v max_line={MAX_LINE} '{SCAN}' /proc/stat
}}
printf '%s\n' '{BEFORE}' && cpu_snapshot && sleep 1 &&
printf '%s\n' '{AFTER}' && cpu_snapshot && printf '%s\n' '{COMPLETE}'"#
    )
}

#[derive(Debug, uniffi::Record)]
pub struct LogicalCpuExecution {
    pub cpu: u16,
    pub execution_percent: Option<f64>,
}

struct Ticks {
    fields: [u64; 10],
    len: usize,
}

type Snapshot = BTreeMap<u16, Ticks>;

fn snapshot(lines: &mut Lines<'_>, end: &str) -> Result<Snapshot, RemoteError> {
    let mut entries = Snapshot::new();
    for line in lines {
        if line == end {
            return (!entries.is_empty()).then_some(entries).ok_or(Failed);
        }
        if line.len() > MAX_LINE || entries.len() == MAX_CPUS {
            return Err(Failed);
        }
        let mut parts = line.split_ascii_whitespace();
        let number = parts
            .next()
            .and_then(|s| s.strip_prefix("cpu"))
            .ok_or(Failed)?;
        if number.is_empty()
            || number.len() > 5
            || (number.starts_with('0') && number.len() != 1)
            || !number.bytes().all(|b| b.is_ascii_digit())
        {
            return Err(Failed);
        }
        let cpu = number.parse::<u16>().map_err(|_| Failed)?;
        let mut ticks = Ticks {
            fields: [0; 10],
            len: 0,
        };
        for part in parts {
            if part.len() > 20 || !part.bytes().all(|b| b.is_ascii_digit()) {
                return Err(Failed);
            }
            *ticks.fields.get_mut(ticks.len).ok_or(Failed)? = part.parse().map_err(|_| Failed)?;
            ticks.len += 1;
        }
        if ticks.len < 8 || entries.insert(cpu, ticks).is_some() {
            return Err(Failed);
        }
    }
    Err(Failed)
}

fn percentage(first: &Ticks, last: &Ticks) -> Option<f64> {
    if first.len != last.len {
        return None;
    }
    let mut total = 0u64;
    let mut executing = 0u64;
    for i in 0..last.len {
        // A falling iowait counter is possible in Linux; do not clamp it
        // or any other counter decrease into a false zero sample.
        let ticks = last.fields[i].checked_sub(first.fields[i])?;
        if i < 8 {
            // The optional guest counters are already in user/nice.
            total = total.checked_add(ticks)?;
            if matches!(i, 0..=2 | 5..=6) {
                executing = executing.checked_add(ticks)?;
            }
        }
    }
    (total != 0).then(|| 100.0 * (executing as f64 / total as f64))
}

fn parse(output: &str) -> Result<Vec<LogicalCpuExecution>, RemoteError> {
    if output.len() > MAX_BYTES || !output.ends_with('\n') {
        return Err(Failed);
    }
    let mut lines = bounded_lines(output, MAX_CPUS * 2 + 3)?;
    if lines.next() != Some(BEFORE) {
        return Err(Failed);
    }
    let first = snapshot(&mut lines, AFTER)?;
    let last = snapshot(&mut lines, COMPLETE)?;
    // Missing/new IDs mean the visible CPU set changed between the reads.
    if lines.next().is_some() || first.keys().ne(last.keys()) {
        return Err(Failed);
    }
    let rows: Vec<_> = first
        .iter()
        .zip(&last)
        .map(|((&cpu, before), (_, after))| LogicalCpuExecution {
            cpu,
            execution_percent: percentage(before, after),
        })
        .collect();
    rows.iter()
        .any(|r| r.execution_percent.is_some())
        .then_some(rows)
        .ok_or(Failed)
}

#[uniffi::export]
impl Session {
    pub async fn logical_cpu_execution(
        self: Arc<Self>,
    ) -> Result<Vec<LogicalCpuExecution>, RemoteError> {
        let output = self.clone().read_streams(command()).await?;
        if !output.stderr.is_empty() {
            return Err(Failed);
        }
        let rows = parse(&output.stdout)?;
        if !self.connected() {
            return Err(Offline);
        }
        Ok(rows)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn framed(first: &str, last: &str) -> String {
        format!("{BEFORE}\n{first}{AFTER}\n{last}{COMPLETE}\n")
    }

    #[test]
    fn logical_ids_are_sparse_sorted_and_paired_by_id() {
        let first = "cpu32 10 0 0 80 0 0 0 0\ncpu0 0 0 0 10 0 0 0 0\ncpu2048 0 0 0 0 0 0 0 0\n";
        let last = "cpu2048 0 0 0 0 0 0 0 0\ncpu32 12 0 0 82 1 1 0 6\ncpu0 0 0 0 20 0 0 0 0\n";
        let readings = parse(&framed(first, last)).unwrap();
        assert_eq!(
            readings
                .iter()
                .map(|r| (r.cpu, r.execution_percent))
                .collect::<Vec<_>>(),
            [(0, Some(0.0)), (32, Some(25.0)), (2048, None)]
        );
    }

    #[test]
    fn guest_is_not_counted_twice_and_tick_units_cancel() {
        for unit in [1, 10, 250] {
            let row = |values: [u64; 10]| {
                format!(
                    "cpu2 {}\n",
                    values.map(|v| (v * unit).to_string()).join(" ")
                )
            };
            let first = row([100, 20, 30, 450, 50, 60, 70, 80, 10, 5]);
            let last = row([104, 22, 33, 470, 55, 61, 74, 91, 12, 7]);
            let actual = parse(&framed(&first, &last)).unwrap()[0]
                .execution_percent
                .unwrap();
            assert!((actual - 28.0).abs() < f64::EPSILON * 32.0);
        }
    }

    #[test]
    fn decreasing_ticks_and_overflow_are_unavailable_without_masking_valid_idle() {
        let first = "cpu5 1 0 0 10 3 0 0 0\ncpu7 0 0 0 0 0 0 0 0\ncpu3 0 0 0 2 0 0 0 0\n";
        let last = "cpu5 3 0 0 12 2 0 0 0\ncpu7 18446744073709551615 1 0 0 0 0 0 0\ncpu3 0 0 0 3 0 0 0 0\n";
        let readings = parse(&framed(first, last)).unwrap();
        assert_eq!(
            readings
                .iter()
                .map(|r| (r.cpu, r.execution_percent))
                .collect::<Vec<_>>(),
            [(3, Some(0.0)), (5, None), (7, None)]
        );
        let unchanged = "cpu0 0 0 0 10 0 0 0 0\n";
        assert!(parse(&framed(unchanged, unchanged)).is_err());
    }

    #[test]
    fn partial_invalid_oversized_and_changed_cpu_sets_never_look_complete() {
        let line = "cpu0 0 0 0 10 0 0 0 0\n";
        let advanced = "cpu0 0 0 0 11 0 0 0 0\n";
        let good = framed(line, advanced);
        for bad in [
            String::new(),
            framed("", ""),
            good.trim_end().to_owned(),
            good.replace(COMPLETE, ""),
            good.replace(AFTER, ""),
            framed(line, &advanced.replace("cpu0", "cpu1")),
            framed(&line.repeat(2), advanced),
            framed(&line.replace("cpu0", "cpu01"), advanced),
            framed(&line.replace("cpu0", "cpu65536"), advanced),
            framed(&line.replace(" 0 10", " 10"), advanced),
            framed(&line.replace(" 0 10", " +0 10"), advanced),
            framed(&line.replace(" 0 10", " 18446744073709551616 10"), advanced),
            framed(&line.replace(" 0 10", " 0 10\t 0 0 0"), advanced),
            framed(&line.replace(" 0 10", " -1 10"), advanced),
            framed(&line.replace(" 0 10", " 0 10x"), advanced),
            framed(&line.replace("cpu0", "cpu0/other"), advanced),
            framed(&format!("{line}intr 123\n"), advanced),
            framed(&format!("{line}procs_running 9\n"), advanced),
            " ".repeat(MAX_BYTES + 1),
        ] {
            assert!(parse(&bad).is_err(), "{:?}", bad.get(..60).unwrap_or(&bad));
        }
        let many: String = (0..=MAX_CPUS)
            .map(|id| format!("cpu{id} 0 0 0 10 0 0 0 0\n"))
            .collect();
        assert!(parse(&framed(&many, &many)).is_err());
    }

    #[test]
    fn maximal_complete_inventory_and_optional_columns() {
        let body = |idle: u32| {
            (0..MAX_CPUS)
                .map(|id| format!("cpu{id} 0 0 0 {idle} 0 0 0 0 0\n"))
                .collect::<String>()
        };
        let first = body(10);
        let last = body(11);
        assert_eq!(parse(&framed(&first, &last)).unwrap().len(), MAX_CPUS);
        let changed = last.replacen("cpu0 0 0 0 11 0 0 0 0 0", "cpu0 0 0 0 11 0 0 0 0", 1);
        assert_eq!(
            parse(&framed(&first, &changed)).unwrap()[0].execution_percent,
            None
        );
        let extra = format!("{last}cpu256 0 0 0 11 0 0 0 0 0\n");
        assert!(parse(&framed(&first, &extra)).is_err());
    }

    #[test]
    fn command_is_fixed_bounded_and_requires_two_successful_reads() {
        let cmd = command();
        assert!(cmd.contains("-v max_cpus=256 -v max_line=256"));
        assert_eq!(cmd.matches("/proc/stat").count(), 1);
        assert_eq!(cmd.matches(" && cpu_snapshot").count(), 2);
        assert!(cmd.contains("&& sleep 1 &&"));
        assert!(!cmd.contains("/proc/uptime"));
        assert!(!cmd.contains("/sys/"));
        assert!(!cmd.contains("sudo"));
    }
}
