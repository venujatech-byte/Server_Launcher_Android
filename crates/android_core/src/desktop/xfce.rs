//! Standard XFCE X11 markers visible to one already verified SSH account.
//! Never read either file, execute the launcher, or infer a working login.
use crate::ssh::{RemoteError, Session};
use std::sync::Arc;

const CHECK: &str = r#"entry=0
launcher=0
if [ -f /usr/share/xsessions/xfce.desktop ] && [ -r /usr/share/xsessions/xfce.desktop ]; then entry=1; fi
if [ -f /usr/bin/xfce4-session ] && [ -x /usr/bin/xfce4-session ]; then launcher=1; fi
printf 'xfce/1 %s %s\n' "$entry" "$launcher""#;

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Record)]
pub struct XfceSessionVisibility {
    pub entry_visible: bool,
    pub launcher_executable: bool,
}

fn parse(result: &str) -> Result<XfceSessionVisibility, RemoteError> {
    let (entry_visible, launcher_executable) = match result {
        "xfce/1 0 0\n" => (false, false),
        "xfce/1 0 1\n" => (false, true),
        "xfce/1 1 0\n" => (true, false),
        "xfce/1 1 1\n" => (true, true),
        _ => return Err(RemoteError::Failed),
    };
    Ok(XfceSessionVisibility {
        entry_visible,
        launcher_executable,
    })
}

#[uniffi::export]
impl Session {
    pub async fn xfce_session_visibility(
        self: Arc<Self>,
    ) -> Result<XfceSessionVisibility, RemoteError> {
        parse(&self.exec(CHECK).await?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn each_marker_is_independent_and_a_complete_negative_is_not_an_error() {
        for (text, entry_visible, launcher_executable) in [
            ("xfce/1 0 0\n", false, false),
            ("xfce/1 0 1\n", false, true),
            ("xfce/1 1 0\n", true, false),
            ("xfce/1 1 1\n", true, true),
        ] {
            assert_eq!(
                parse(text).unwrap(),
                XfceSessionVisibility {
                    entry_visible,
                    launcher_executable
                }
            );
        }
        for bad in [
            "",
            "xfce/1 0 0",
            "xfce/1 0\n",
            "xfce/2 1 1\n",
            "xfce/1 0 2\n",
            "xfce/1 1 1\nxfce/1 1 1\n",
            "welcome\nxfce/1 0 0\n",
        ] {
            assert!(parse(bad).is_err());
        }
    }

    #[test]
    fn fixed_query_has_only_the_two_requested_metadata_paths() {
        assert!(CHECK.contains("[ -f /usr/share/xsessions/xfce.desktop ] && [ -r "));
        assert!(CHECK.contains("[ -f /usr/bin/xfce4-session ] && [ -x "));
        assert_eq!(
            CHECK.matches("/usr/share/xsessions/xfce.desktop").count(),
            2
        );
        assert_eq!(CHECK.matches("/usr/bin/xfce4-session").count(), 2);
        for denied in [
            "sudo",
            "$HOME",
            "exec ",
            "cat ",
            "xsessionrc",
            "ss ",
            "find ",
            "curl ",
        ] {
            assert!(!CHECK.contains(denied));
        }
    }
}
