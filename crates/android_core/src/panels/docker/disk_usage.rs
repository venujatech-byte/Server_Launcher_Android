//! Typed report for the fixed, read-only Docker CLI summary used by the Linux app.
//! Amounts are rounded by the CLI; categories can overlap and are not filesystem usage.
use super::{ENGINE, access};
use crate::ssh::{RemoteError, RemoteError::Failed, Session};
use serde::Deserialize;
use serde_json::Value;
use std::sync::Arc;
use std::time::Duration;

pub(super) const SUFFIX: &str = "system df --format '{{json .}}'";
// Match the Linux application's generic Docker read allowance for system df.
const DISK_DEADLINE: Duration = Duration::from_secs(20);

pub(super) fn deadline(command: &str) -> Option<Duration> {
    (command
        .strip_prefix(ENGINE)
        .and_then(|tail| tail.strip_prefix(' '))
        == Some(SUFFIX))
    .then_some(DISK_DEADLINE)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize, uniffi::Enum)]
pub enum DockerDiskCategory {
    Images,
    Containers,
    #[serde(rename = "Local Volumes")]
    LocalVolumes,
    #[serde(rename = "Build Cache")]
    BuildCache,
}

#[derive(Debug, uniffi::Record)]
pub struct DockerDiskEntry {
    pub category: DockerDiskCategory,
    pub total_count: Option<u64>,
    pub active: Option<u64>,
    pub used_bytes: Option<u64>,
    pub reclaimable_bytes: Option<u64>,
}

#[derive(Debug, uniffi::Record)]
pub struct DockerDiskReport {
    pub entries: Vec<DockerDiskEntry>,
    pub used_bytes: Option<u64>,
    pub reclaimable_bytes: Option<u64>,
}

#[derive(Deserialize)]
#[serde(rename_all = "PascalCase")]
struct DiskLine {
    #[serde(rename = "Type")]
    category: DockerDiskCategory,
    total_count: Option<Value>,
    active: Option<Value>,
    size: Option<String>,
    reclaimable: Option<String>,
}

fn count(value: Option<Value>) -> Option<u64> {
    match value? {
        Value::Number(n) => n.as_u64(),
        Value::String(s) if s.len() <= 20 && s.bytes().all(|b| b.is_ascii_digit()) => {
            s.parse().ok()
        }
        _ => None,
    }
}

fn amount(value: &str) -> Option<u64> {
    if value.len() > 32 || !value.is_ascii() {
        return None;
    }
    // Docker go-units can emit a small scientific-notation number at a display
    // boundary. Only a finite nonnegative CLI estimate fitting Android Long is usable.
    for (unit, scale) in [
        ("EB", 1e18),
        ("PB", 1e15),
        ("TB", 1e12),
        ("GB", 1e9),
        ("MB", 1e6),
        ("kB", 1e3),
        ("KB", 1e3),
        ("B", 1.0),
    ] {
        if let Some(number) = value.strip_suffix(unit) {
            let number = number.strip_suffix(' ').unwrap_or(number);
            if !number.starts_with(|c: char| c.is_ascii_digit())
                || !number
                    .bytes()
                    .all(|b| b.is_ascii_digit() || b".eE+-".contains(&b))
            {
                return None;
            }
            let bytes: f64 = number.parse::<f64>().ok()? * scale;
            return (bytes.is_finite() && bytes >= 0.0 && bytes.round() < i64::MAX as f64)
                .then(|| bytes.round() as u64);
        }
    }
    None
}

fn reclaimable(value: &str) -> Option<u64> {
    // Some Docker releases report bytes alone (notably Build Cache).
    let amount_text = match value.split_once(" (") {
        Some((size, suffix)) => {
            let percent = suffix.strip_suffix("%)")?;
            if percent.len() > 3
                || !percent.bytes().all(|b| b.is_ascii_digit())
                || percent.parse::<u16>().ok()? > 100
            {
                return None;
            }
            size
        }
        None => value,
    };
    amount(amount_text)
}

fn report(text: &str) -> Result<DockerDiskReport, RemoteError> {
    let categories = [
        DockerDiskCategory::Images,
        DockerDiskCategory::Containers,
        DockerDiskCategory::LocalVolumes,
        DockerDiskCategory::BuildCache,
    ];
    let mut entries = Vec::<DockerDiskEntry>::new();
    if text.len() > 4096 {
        return Err(Failed);
    }
    for line in text.lines().filter(|line| !line.trim().is_empty()) {
        let DiskLine {
            category,
            total_count,
            active,
            size,
            reclaimable: free,
        } = serde_json::from_str(line).map_err(|_| Failed)?;
        if entries.iter().any(|previous| previous.category == category) {
            return Err(Failed);
        }
        let total_count = count(total_count);
        let active = count(active).filter(|n| total_count.is_none_or(|total| *n <= total));
        entries.push(DockerDiskEntry {
            category,
            total_count,
            active,
            used_bytes: size.as_deref().and_then(amount),
            reclaimable_bytes: free.as_deref().and_then(reclaimable),
        });
    }
    if entries.is_empty() {
        return Err(Failed);
    }
    entries.sort_by_key(|entry| {
        categories
            .iter()
            .position(|category| *category == entry.category)
    });
    let total = |read: fn(&DockerDiskEntry) -> Option<u64>| {
        (entries.len() == categories.len()).then_some(())?;
        entries
            .iter()
            .try_fold(0_u64, |sum, row| sum.checked_add(read(row)?))
            .filter(|bytes| *bytes <= i64::MAX as u64)
    };
    Ok(DockerDiskReport {
        used_bytes: total(|row| row.used_bytes),
        reclaimable_bytes: total(|row| row.reclaimable_bytes),
        entries,
    })
}

#[uniffi::export]
impl Session {
    pub async fn docker_disk_report(self: Arc<Self>) -> Result<DockerDiskReport, RemoteError> {
        let output = access::read(self, format!("{ENGINE} {SUFFIX}"), true).await?;
        report(&output.stdout)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const REPORT: &str = concat!(
        "{\"Type\":\"Images\",\"TotalCount\":\"12\",\"Active\":\"2\",\"Size\":\"1.52GB\",\"Reclaimable\":\"76MB (5%)\"}\n",
        "{\"Type\":\"Containers\",\"TotalCount\":\"6\",\"Active\":\"3\",\"Size\":\"69.63kB\",\"Reclaimable\":\"0B (0%)\"}\n",
        "{\"Type\":\"Local Volumes\",\"TotalCount\":\"4\",\"Active\":\"1\",\"Size\":\"89.14MB\",\"Reclaimable\":\"0B (0%)\"}\n",
        "{\"Type\":\"Build Cache\",\"TotalCount\":\"0\",\"Active\":\"0\",\"Size\":\"0B\",\"Reclaimable\":\"0B\"}\n",
    );

    #[test]
    fn only_the_exact_read_summary_receives_the_longer_deadline() {
        assert_eq!(
            deadline(&format!("{ENGINE} {SUFFIX}")).unwrap().as_secs(),
            20
        );
        for other in [
            format!("{ENGINE} {SUFFIX} --verbose"),
            format!("{ENGINE} version"),
            SUFFIX.into(),
            format!("{ENGINE} system prune -f"),
        ] {
            assert!(deadline(&other).is_none(), "{other}");
        }
    }

    #[test]
    fn accepts_real_cli_decimal_and_percent_shapes_including_zero_cache() {
        let usage = report(REPORT).unwrap();
        assert_eq!(usage.entries.len(), 4);
        assert_eq!(usage.entries[0].category, DockerDiskCategory::Images);
        assert_eq!(usage.entries[0].total_count, Some(12));
        assert_eq!(usage.entries[1].used_bytes, Some(69_630));
        assert_eq!(usage.entries[3].used_bytes, Some(0));
        assert_eq!(usage.used_bytes, Some(1_609_209_630));
        assert_eq!(usage.reclaimable_bytes, Some(76_000_000));
        let empty = report(
            &REPORT
                .replace("1.52GB", "0B")
                .replace("76MB (5%)", "0B")
                .replace("69.63kB", "0B")
                .replace("89.14MB", "0B"),
        )
        .unwrap();
        assert_eq!(empty.used_bytes, Some(0));
        assert_eq!(empty.reclaimable_bytes, Some(0));
    }

    #[test]
    fn rejects_unreadable_duplicate_or_unknown_rows_without_inventing_zero() {
        assert!(report("").is_err());
        assert!(report(&format!("{REPORT}{}", REPORT.lines().next().unwrap())).is_err());
        assert!(report(&REPORT.replace("Build Cache", "Network")).is_err());
        assert!(report("{\"Type\":\"Images\",\"Type\":\"Images\"}\n").is_err());
        assert!(report(&format!("{REPORT}{{")).is_err());
        let partial = report(REPORT.lines().next().unwrap()).unwrap();
        assert_eq!(partial.entries.len(), 1);
        assert_eq!(partial.used_bytes, None);
        assert_eq!(partial.reclaimable_bytes, None);
    }

    #[test]
    fn malformed_or_unknown_amounts_only_remove_the_affected_total() {
        let report = report(
            &REPORT
                .replace("89.14MB", "-1B")
                .replace("\"Active\":\"2\"", "\"Active\":99")
                .replace("\"TotalCount\":\"12\"", "\"TotalCount\":12"),
        )
        .unwrap();
        assert_eq!(report.entries[0].total_count, Some(12));
        assert_eq!(report.entries[0].active, None);
        assert_eq!(report.entries[2].used_bytes, None);
        assert_eq!(report.used_bytes, None);
        assert_eq!(report.reclaimable_bytes, Some(76_000_000));
        assert_eq!(amount("1e+03kB"), Some(1_000_000));
        assert_eq!(amount("1e999PB"), None);
        assert_eq!(amount("unknown"), None);
        assert_eq!(reclaimable("90.11kB (99%)"), Some(90_110));
        assert_eq!(reclaimable("0B (1000%)"), None);
        assert_eq!(reclaimable("1GB (fake)"), None);
    }
}
