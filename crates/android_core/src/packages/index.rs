//! Parse installed and available packages without retaining a full catalog.
use super::{Failed, PackageRow, RemoteError, name_ok};
use std::collections::BTreeSet;

const CATALOG_LIMIT: usize = 200;
const INSTALLED_LIMIT: usize = 32_768;

pub(super) fn packages(text: &str, catalog: bool) -> Result<Vec<PackageRow>, RemoteError> {
    let mut lines = text.lines();
    let manager = lines
        .next()
        .filter(|m| matches!(*m, "apt" | "dnf" | "pacman" | "apk"))
        .ok_or(Failed)?;
    let row = |name: &str, version: &str, arch: &str| PackageRow {
        name: name.to_owned(),
        manager: manager.to_owned(),
        version: version.to_owned(),
        arch: arch.to_owned(),
    };
    // Keep just the first 200 distinct names in lexical order, including on
    // hosts returning unsorted package indexes. Borrow names until display.
    if catalog {
        let mut names = BTreeSet::new();
        for name in lines.filter_map(|line| line.split_ascii_whitespace().next()) {
            if !name_ok(name)
                || (names.len() == CATALOG_LIMIT && names.last().is_some_and(|&last| name >= last))
            {
                continue;
            }
            names.insert(name);
            if names.len() > CATALOG_LIMIT {
                names.pop_last();
            }
        }
        return Ok(names.into_iter().map(|name| row(name, "", "")).collect());
    }
    let mut rows = Vec::new();
    for line in lines {
        let mut cols = line.split_ascii_whitespace();
        let (name, version, arch) = match manager {
            "apt" | "dnf" => {
                if manager == "apt" && cols.next() != Some("installed") {
                    continue;
                }
                (
                    cols.next().ok_or(Failed)?,
                    cols.next().ok_or(Failed)?,
                    cols.next().ok_or(Failed)?,
                )
            }
            "pacman" => (cols.next().ok_or(Failed)?, cols.next().ok_or(Failed)?, ""),
            "apk" => {
                let Some((base, _)) = line.rsplit_once("-r") else {
                    continue;
                };
                let Some((name, _)) = base.rsplit_once('-') else {
                    continue;
                };
                (name, &line[name.len() + 1..], "")
            }
            _ => return Err(Failed),
        };
        if !name_ok(name)
            || version.len() > 200
            || arch.len() > 64
            || version.contains(char::is_control)
            || arch.contains(char::is_control)
        {
            continue;
        }
        // Do not report a partial inventory if a host returns excessive rows.
        if rows.len() >= INSTALLED_LIMIT {
            return Err(Failed);
        }
        rows.push(row(name, version, arch));
    }
    rows.sort_unstable_by(|a, b| {
        (&a.name, &a.arch, &a.version).cmp(&(&b.name, &b.arch, &b.version))
    });
    rows.dedup_by(|a, b| a.name == b.name && a.version == b.version && a.arch == b.arch);
    Ok(rows)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn installed_and_catalog_fixtures_cover_each_adapter() {
        let rows = packages(
            "apt\ninstalled\tfoo\t1.8.0\tarm64\nconfig-files\ttmp\t1\tall\n",
            false,
        )
        .unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].arch, "arm64");
        assert_eq!(
            packages("apk\nexample-libs-1.2.3-r8", false).unwrap()[0].version,
            "1.2.3-r8"
        );
        assert_eq!(
            packages("pacman\nexample 1.2-1", false).unwrap()[0].name,
            "example"
        );
        assert_eq!(
            packages("dnf\nexample\t1-2\tx86_64", false).unwrap()[0].manager,
            "dnf"
        );
        let rows = packages("apt\nfoo - example\nfoo - other\n--bad\n", true).unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].name, "foo");
        assert!(packages("unknown\nfoo", true).is_err());
    }

    #[test]
    fn index_deduplicates_before_limiting_and_never_silently_clips_inventory() {
        let mut index = String::from("apt\n");
        for i in (0..1000).rev() {
            index.push_str(&format!("lib-{i:04} - A\nlib-{i:04} - B\n"));
        }
        let rows = packages(&index, true).unwrap();
        assert_eq!(rows.len(), CATALOG_LIMIT);
        assert_eq!(rows[0].name, "lib-0000");
        assert_eq!(rows.last().unwrap().name, "lib-0199");
        let excessive = format!("pacman\n{}", "a 1\n".repeat(INSTALLED_LIMIT + 1));
        assert!(packages(&excessive, false).is_err());
    }
}
