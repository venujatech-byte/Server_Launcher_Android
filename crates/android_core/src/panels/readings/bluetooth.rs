//! Opt-in, read-only kernel-object sample, separate from periodic rfkill.
use super::super::{PanelRow, row};
use crate::tasks::literal;

const SAMPLE: &str = include_str!("bluetooth_links.py");

pub(super) fn query() -> String {
    format!(
        "if [ -x /usr/bin/python3 ]; then exec /usr/bin/python3 -I -S -c {} 2>/dev/null; fi",
        literal(SAMPLE)
    )
}

pub(super) fn parse(text: &str) -> Option<Vec<PanelRow>> {
    if !text.is_empty() && !text.ends_with('\n') {
        return None;
    }
    let mut result = Vec::new();
    for line in text.lines() {
        let (name, count) = line.split_once('\t')?;
        let raw = name.strip_prefix("hci")?;
        let index = raw.parse::<i32>().ok()?;
        if index < 0
            || index.to_string() != raw
            || result.len() == 16
            || result.iter().any(|known: &PanelRow| known.id == name)
        {
            return None;
        }
        if count != "-" {
            let value: u8 = count.parse().ok()?;
            if value > 128 || value.to_string() != count {
                return None;
            }
        }
        result.push(row(name, name, count, "Bluetooth kernel link objects", ""));
    }
    Some(result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_a_complete_canonical_controller_sample_is_accepted() {
        let sample = parse("hci0\t0\nhci9\t128\nhci10\t-\n").unwrap();
        assert_eq!(sample[0].subtitle, "0");
        assert_eq!(sample[2].subtitle, "-");
        for invalid in [
            "hci0\t0",
            "hci01\t0\n",
            "hci-1\t0\n",
            "hci2147483648\t0\n",
            "hci0:2\t0\n",
            "rfkill0\t0\n",
            "hci0\t129\n",
            "hci0\t01\n",
            "hci0\t0\textra\n",
            "hci0\t0\nhci0\t1\n",
        ] {
            assert!(parse(invalid).is_none(), "{invalid}");
        }
        let overflow = (0..17).map(|i| format!("hci{i}\t0\n")).collect::<String>();
        assert!(parse(&overflow).is_none());
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn exact_sampler_on_bounded_synthetic_sysfs() {
        use std::{path::Path, process::Command};
        let python = "/usr/bin/python3";
        if !Path::new(python).is_file() {
            eprintln!("Bluetooth sysfs fixture needs /usr/bin/python3");
            return;
        }
        let output = Command::new(python)
            .args([
                "-B",
                "-I",
                "-S",
                "-c",
                include_str!("bluetooth_links_test.py"),
                SAMPLE,
            ])
            .env_clear()
            .output()
            .unwrap();
        let stderr = String::from_utf8_lossy(&output.stderr);
        assert!(
            output.status.success() && stderr.contains("Ran 7 tests"),
            "{stderr}"
        );
    }
}
