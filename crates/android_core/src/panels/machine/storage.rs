use super::{PanelRow, row};

fn token<'a>(line: &mut &'a str) -> Option<&'a str> {
    let tail = line.trim_start_matches(|c: char| c.is_ascii_whitespace());
    if tail.is_empty() {
        return None;
    }
    let end = tail
        .find(|c: char| c.is_ascii_whitespace())
        .unwrap_or(tail.len());
    let (field, rest) = tail.split_at(end);
    *line = rest;
    Some(field)
}

fn bytes(raw: &str) -> Option<u64> {
    raw.parse::<u64>().ok()?.checked_mul(1024)
}

/// Closed Storage row contract: mount in id/title, exact "used total available"
/// byte counts in subtitle, and the reported source in detail. A dash means
/// that the available value is not trustworthy; it never becomes a zero.
pub(super) fn mount(mut line: &str) -> Option<PanelRow> {
    let source = token(&mut line)?;
    let total = bytes(token(&mut line)?)?;
    let used = bytes(token(&mut line)?)?;
    let unused = total.checked_sub(used)?;
    let reported = token(&mut line)?;
    let available = if let Some(debt) = reported.strip_prefix('-') {
        debt.parse::<u64>().ok()?;
        None
    } else {
        Some(bytes(reported)?).filter(|value| *value <= unused)
    };
    // df's own percentage can use used+available rather than total capacity.
    // It locates the next field; it is not our plotted fraction.
    let percentage = token(&mut line)?;
    if percentage != "-" {
        percentage.strip_suffix('%')?.parse::<u64>().ok()?;
    }
    let mount = line.trim_start_matches(|c: char| c.is_ascii_whitespace());
    if !mount.starts_with('/') {
        return None;
    }
    let available = available.map_or_else(|| "-".to_string(), |value| value.to_string());
    Some(row(
        mount,
        mount,
        format!("{used} {total} {available}"),
        source,
        "",
    ))
}

#[cfg(test)]
mod tests {
    use super::mount;

    #[test]
    fn mount_rows_keep_exact_kibibytes_and_reserved_space() {
        let reading = mount("/dev/root 1024 512 384 58% /").unwrap();
        assert_eq!(reading.id, "/");
        assert_eq!(reading.title, "/");
        assert_eq!(reading.subtitle, "524288 1048576 393216");
        assert_eq!(reading.detail, "/dev/root");
        assert!(reading.state.is_empty());
        assert_eq!(mount("tmpfs 1 0 1 0% /a  dir").unwrap().title, "/a  dir");
        assert_eq!(
            mount("overlay 1 1 0 100% /full").unwrap().subtitle,
            "1024 1024 0"
        );
    }

    #[test]
    fn unknown_available_is_not_zero_but_measured_zero_is_preserved() {
        for line in ["dev 10 9 -1 113% /debt", "dev 10 9 2 82% /inconsistent"] {
            assert_eq!(mount(line).unwrap().subtitle, "9216 10240 -");
        }
        assert_eq!(mount("dev 0 0 0 - /empty").unwrap().subtitle, "0 0 0");
    }

    #[test]
    fn malformed_or_overflowing_rows_do_not_become_measurements() {
        for line in [
            "",
            "Filesystem 1024-blocks Used Available Capacity Mounted on",
            "dev 10 11 0 100% /too-large",
            "dev 18014398509481984 0 0 0% /overflow",
            "dev 10 9 -unknown 90% /bad",
            "dev 10 9 1 -90% /bad",
            "dev 10 9 1 90 relative/path",
            "dev 10 9 1 90% relative/path",
        ] {
            assert!(mount(line).is_none(), "{line}");
        }
    }
}
