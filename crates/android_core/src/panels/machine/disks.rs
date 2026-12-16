//! Internal Linux whole-disk names and three sysfs attributes only. This
//! is not a partition scan, device-node open, filesystem probe or usage total.
use super::{Failed, PanelRow, RemoteError, bytes, row};
use std::collections::BTreeMap;

const MAX_NAMES: usize = 256;
const MAX_DISKS: usize = 64;
const MAX_MODEL: usize = 96;
const MAX_BYTES: usize = 12 * 1024;
const HEADER: &str = "whole-disks:v1";
const PARTIAL: &str = "whole-disks:partial";

const READ: &str = r#"
    function whole(name) {
        return length(name) <= 32 && (name ~ /^(sd|hd|vd|xvd)[a-z]+$/ ||
            name ~ /^nvme[0-9]+n[0-9]+$/ || name ~ /^mmcblk[0-9]+$/)
    }
    function read_field(path, limit,   v, status) {
        status = (getline v < path)
        close(path)
        return status == 1 && length(v) <= limit ? v : ""
    }
    BEGIN {
        print "whole-disks:v1"
        for (i=1; i<ARGC; i++) {
            if (i>max_names) { partial=1; break }
            if (substr(ARGV[i], 1, length(root)) != root) continue
            name=substr(ARGV[i], length(root)+1)
            if (!whole(name)) continue
            if (count>=max_disks) { partial=1; break }
            dir=root name
            size=read_field(dir "/size", 20)
            if (size !~ /^[0-9]+$/ || size ~ /^0+$/) size=""
            rota=read_field(dir "/queue/rotational", 1)
            if (rota != "0" && rota != "1") rota=""
            model=read_field(dir "/device/model", max_model)
            gsub(/[[:cntrl:]]/, " ", model)
            sub(/^[ \t]+/, "", model); sub(/[ \t]+$/, "", model)
            if (size == "" && rota == "" && model == "") { partial=1; continue }
            printf "%s\t%s\t%s\t%s\n",name,size,rota,model
            count++
        }
        print partial ? "partial" : "complete"
        exit
    }
"#;

pub(super) fn query() -> String {
    format!(
        r#"root=/sys/block
[ -d "$root" ] && [ -r "$root" ] && [ -x "$root" ] || exit 1
LC_ALL=C awk -v root="$root/" -v max_names={MAX_NAMES} -v max_disks={MAX_DISKS} -v max_model={MAX_MODEL} '{READ}' "$root"/*"#
    )
}

fn whole(name: &str) -> bool {
    fn digits(text: &str) -> bool {
        !text.is_empty() && text.bytes().all(|b| b.is_ascii_digit())
    }
    name.len() <= 32
        && (["sd", "hd", "vd", "xvd"].iter().any(|&prefix| {
            name.strip_prefix(prefix).is_some_and(|part| {
                !part.is_empty() && part.bytes().all(|b| b.is_ascii_lowercase())
            })
        }) || name
            .strip_prefix("nvme")
            .and_then(|part| part.split_once('n'))
            .is_some_and(|(controller, namespace)| digits(controller) && digits(namespace))
            || name.strip_prefix("mmcblk").is_some_and(digits))
}

fn disk(line: &str) -> Option<PanelRow> {
    let mut fields = line.splitn(4, '\t');
    let name = fields.next()?;
    if !whole(name) {
        return None;
    }
    // sysfs's disk size is in 512-byte sectors; never assume a 4K physical
    // sector size or silently saturate an invalid/overflowing count.
    let sectors = fields.next()?;
    let size = (sectors.len() <= 20 && sectors.bytes().all(|b| b.is_ascii_digit()))
        .then(|| sectors.parse::<u64>().ok())
        .flatten()
        .and_then(|count| count.checked_mul(512))
        .filter(|&count| count > 0)
        .map(bytes)
        .unwrap_or_default();
    let rotation = match fields.next()? {
        "1" => "Rotational",
        "0" => "Non-rotational",
        _ => "",
    };
    let raw = fields.next()?;
    let model = if raw.len() <= MAX_MODEL && !raw.chars().any(char::is_control) {
        raw.trim()
    } else {
        ""
    };
    if size.is_empty() && rotation.is_empty() && model.is_empty() {
        return None;
    }
    Some(row(name, name, size, model, rotation))
}

pub(super) fn parse(text: &str) -> Result<Vec<PanelRow>, RemoteError> {
    if text.len() > MAX_BYTES {
        return Err(Failed);
    }
    let mut lines = super::super::bounded_lines(text, MAX_DISKS + 2)?;
    if lines.next() != Some(HEADER) {
        return Err(Failed);
    }
    let partial = match lines.next_back() {
        Some("complete") => false,
        Some("partial") => true,
        _ => return Err(Failed),
    };
    let mut rows = BTreeMap::new();
    for line in lines {
        let row = disk(line).ok_or(Failed)?;
        if rows.insert(row.id.clone(), row).is_some() {
            return Err(Failed);
        }
    }
    if partial && rows.is_empty() {
        return Err(Failed);
    }
    let mut rows: Vec<_> = rows.into_values().collect();
    if partial {
        rows.push(row(PARTIAL, "", "", "", ""));
    }
    Ok(rows)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn whole_disks_keep_only_the_reported_fields() {
        let rows = parse(concat!(
            "whole-disks:v1\n",
            "vda\t2048\t0\tVirtual disk\n",
            "nvme0n1\t\t\tExample\n",
            "mmcblk1\t18446744073709551615\t?\tCard\n",
            "sdz\t+22\t1\t\n",
            "complete\n",
        ))
        .unwrap();
        assert_eq!(
            rows.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(),
            ["mmcblk1", "nvme0n1", "sdz", "vda"]
        );
        assert!(rows[0].subtitle.is_empty() && rows[0].state.is_empty());
        assert!(rows[1].subtitle.is_empty() && rows[1].state.is_empty());
        assert_eq!(rows[1].detail, "Example");
        assert_eq!(rows[2].state, "Rotational");
        assert!(rows[2].subtitle.is_empty());
        assert_eq!(rows[3].subtitle, "1.0 MiB");
        assert_eq!(rows[3].detail, "Virtual disk");
        assert_eq!(rows[3].state, "Non-rotational");
        for name in [
            "sda1",
            "nvme1n2p1",
            "nvme0c0n1",
            "mmcblk1boot0",
            "dm-0",
            "md0",
            "ram1",
            "loop2",
            "/dev/sda",
            "a/../sda",
            "sd",
            "SDA",
        ] {
            assert!(!whole(name), "{name}");
        }
    }

    #[test]
    fn incomplete_is_not_an_empty_inventory() {
        assert!(parse("whole-disks:v1\ncomplete\n").unwrap().is_empty());
        assert!(parse("whole-disks:v1\npartial\n").is_err());
        assert!(parse("").is_err());
        assert!(parse("whole-disks:v1\nsda\t0\t\t\ncomplete\n").is_err());
        assert_eq!(
            parse("whole-disks:v1\nsda\t\t\tSSD\npartial\n").unwrap()[1].id,
            PARTIAL
        );
        assert!(parse("whole-disks:v1\nsda\t1\t1\t\n").is_err());
        assert!(parse("whole-disks:v1\nsda\t1\t1\t\nsda\t1\t1\t\ncomplete\n").is_err());
        assert!(
            parse(&format!(
                "whole-disks:v1\n{}complete\n",
                "x\n".repeat(MAX_DISKS + 1)
            ))
            .is_err()
        );
        assert!(parse(&"x".repeat(MAX_BYTES + 1)).is_err());
    }

    #[test]
    fn route_and_paths_are_fixed() {
        let command = query();
        assert!(command.contains("root=/sys/block"));
        assert!(command.contains("max_names=256 -v max_disks=64 -v max_model=96"));
        assert!(command.contains("dir \"/size\""));
        assert!(command.contains("dir \"/queue/rotational\""));
        assert!(command.contains("dir \"/device/model\""));
        assert_eq!(command.matches("getline").count(), 1);
        assert_eq!(command.matches("=read_field(dir").count(), 3);
        for key in [
            "/dev/", "serial", "wwn", "uuid", "lsblk", "lshw", "find ", "sudo",
        ] {
            assert!(!command.contains(key), "{key}");
        }
        assert!(super::super::query(super::super::WholeDisks, "../../dev/sda").is_none());
        assert_ne!(
            super::super::query(super::super::Storage, "").unwrap(),
            command
        );
    }
}
