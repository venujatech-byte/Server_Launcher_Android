//! A probe receipt is narrower than the shared inventory-row parser.

#[derive(serde::Deserialize)]
struct VersionReceipt {
    #[serde(rename = "Version")]
    version: String,
}

pub(super) fn has_server_version(text: &str) -> bool {
    // Serde can also decode a struct from an array. The fixed Docker template emits an object.
    text.trim_start().starts_with('{')
        && serde_json::from_str::<VersionReceipt>(text)
            .is_ok_and(|receipt| !receipt.version.trim().is_empty())
}

#[test]
fn requires_one_nonempty_string_version_in_the_fixed_probe_receipt() {
    assert!(has_server_version(
        "{\"Version\":\"29.1.2\",\"Os\":\"linux\",\"Arch\":\"amd64\",\"APIVersion\":\"1.52\",\"GoVersion\":\"go1.25.5\"}\n"
    ));
    assert!(has_server_version("{\"Version\":\"25.0.3+vendor.1\"}\n"));
    for incomplete in [
        "",
        "{}\n",
        "{\"Status\":\"running\"}\n",
        "{\"Os\":\"linux\",\"Arch\":\"amd64\"}\n",
        "{\"Version\":\"\"}\n",
        "{\"Version\":\" \\t\"}\n",
        "{\"Version\":null}\n",
        "{\"Version\":29}\n",
        "{\"Version\":\"29.1.2\",\"Version\":\"29.1.3\"}\n",
        "{\"Version\":\"29.1.2\"}\n{\"Status\":\"running\"}\n",
        "[{\"Version\":\"29.1.2\"}]\n",
        "[\"29.1.2\"]\n",
        "{\"Version\":\"29.1.2\"\n",
    ] {
        assert!(!has_server_version(incomplete), "{incomplete:?}");
    }
}
