//! Exact system-unit action. A reply confirms a queued job, never its completion.
use super::{
    UnitAction, action_command,
    reload_sudo::{AUTH_REQUIRED, Offer},
    valid_unit,
};
use crate::{
    ssh::{RemoteError, Session},
    store::project_epoch,
    tasks::{ReviewedTask, TaskResult, literal},
};
use std::{
    fmt::Write,
    sync::{Arc, Weak},
};

const BUS: &str = "unix:path=/run/dbus/system_bus_socket";
const ENV: &str = "/usr/bin/env -i PATH=/usr/bin:/bin LC_ALL=C SYSTEMD_COLORS=0 SYSTEMD_URLIFY=0";
const SYSTEMCTL: &str = "/usr/bin/systemctl --system --no-pager --no-ask-password";
const MARK: &str = "systemd-unit-op/1";
const LEGACY_MARK: &str = "systemd-unit-op/1 legacy\n";
const GDBUS: &str = "/usr/bin/gdbus";

#[derive(Clone)]
struct Target {
    name: String,
    action: UnitAction,
}

impl Target {
    fn new(name: String, action: UnitAction) -> Option<Self> {
        let base = name.strip_suffix(".service")?;
        (matches!(action, UnitAction::Stop | UnitAction::Restart)
            && valid_unit(&name)
            && base.as_bytes().first().is_some_and(u8::is_ascii_alphabetic)
            && base
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b)))
        .then_some(Self { name, action })
    }

    fn path(&self) -> String {
        // systemd v252 src/basic/bus-label.c: the admitted initial ASCII
        // letter passes through, and non-alphanumeric bytes are escaped.
        let mut path = "/org/freedesktop/systemd1/unit/".to_owned();
        for b in self.name.bytes() {
            if b.is_ascii_alphanumeric() {
                path.push(char::from(b));
            } else {
                let _ = write!(path, "_{b:02x}");
            }
        }
        path
    }

    fn marker(&self) -> String {
        format!("{MARK} {} {} ", self.action.verb(), self.name)
    }

    fn dbus(&self, elevated: bool) -> String {
        let method = match self.action {
            UnitAction::Stop => "Stop",
            UnitAction::Restart => "Restart",
            _ => unreachable!("review construction accepts only Stop and Restart"),
        };
        let sudo = if elevated {
            "/usr/bin/sudo -k -n -u root -- "
        } else {
            ""
        };
        // A single explicit GVariant string even without introspection.
        format!(
            "{ENV} {sudo}{GDBUS} call --address {BUS} --timeout 45 --dest org.freedesktop.systemd1 \
                --object-path {} --method org.freedesktop.systemd1.Unit.{method} {}",
            literal(&self.path()),
            literal("'fail'")
        )
    }

    fn command(&self, invocation: Option<&str>) -> String {
        format!("exec /bin/sh -c {}", literal(&self.script(invocation)))
    }

    fn script(&self, invocation: Option<&str>) -> String {
        let guard = format!(
            r#"read_instance() (
expected_unit={}
snapshot=$({ENV} {SYSTEMCTL} show --property=Id,LoadState,ActiveState,Transient,InvocationID -- "$expected_unit" 2>/dev/null) || exit 75
[ "${{#snapshot}}" -le 512 ] || exit 75
set -f
IFS='
'
id='' active='' loaded='' permanent='' instance=''
for line in $snapshot; do
    case "$line" in
        Id=*) [ -z "$id" ] && [ "${{line#Id=}}" = "$expected_unit" ] || exit 75; id=yes ;;
        LoadState=loaded) [ -z "$loaded" ] || exit 75; loaded=yes ;;
        ActiveState=active) [ -z "$active" ] || exit 75; active=yes ;;
        Transient=no) [ -z "$permanent" ] || exit 75; permanent=yes ;;
        InvocationID=*) [ -z "$instance" ] || exit 75; instance=${{line#InvocationID=}}; [ -n "$instance" ] || exit 75 ;;
        *) exit 75 ;;
    esac
done
[ "$id$active$loaded$permanent" = yesyesyesyes ] || exit 75
[ "${{#instance}}" -eq 32 ] || exit 75
case "$instance" in *[!0-9a-f]*|00000000000000000000000000000000) exit 75 ;; esac
printf '%s\n' "$instance"
)
"#,
            literal(&self.name)
        );
        let marker = literal(&self.marker());
        let dispatch = |sudo| {
            format!(
                "printf '%s%s\\n' {marker} \"$instance\"\nexec {}",
                self.dbus(sudo)
            )
        };
        match invocation {
            Some(id) => format!(
                "{guard}if ! instance=$(read_instance) || [ \"$instance\" != {} ]; then\n\
                printf '%s\\n' 'The active service instance could not be confirmed. Refresh Status.' >&2\n\
                exit 75\nfi\n{}",
                literal(id),
                dispatch(true)
            ),
            None => {
                // Compatibility paths remain unprivileged. A fallback may run
                // only before a direct D-Bus attempt; its output is never proof.
                let legacy = action_command(false, &self.name, self.action).unwrap();
                format!(
                    "{guard}if [ -x {GDBUS} ] && [ -x /usr/bin/systemctl ] && [ -S /run/dbus/system_bus_socket ] && instance=$(read_instance); then\n\
                         {}\nexit 75\nfi\nprintf '%s' {}\nexec {legacy}",
                    dispatch(false),
                    literal(LEGACY_MARK)
                )
            }
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, uniffi::Enum)]
pub enum SystemUnitOutcome {
    Legacy,
    RefusedBeforeQueue,
    Queued,
    Unconfirmed,
}

fn classified(
    target: &Target,
    result: &TaskResult,
    expected: Option<&str>,
) -> (SystemUnitOutcome, Option<String>) {
    use SystemUnitOutcome::*;
    let marker = target.marker();
    let Some((id, body)) = result
        .stdout
        .strip_prefix(&marker)
        .and_then(|s| s.split_once('\n'))
    else {
        return if expected.is_none() && result.stdout.starts_with(LEGACY_MARK) {
            (Legacy, None)
        } else {
            (Unconfirmed, None)
        };
    };
    if result.truncated
        || id.len() != 32
        || id.bytes().all(|b| b == b'0')
        || !id
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
        || expected.is_some_and(|wanted| wanted != id)
    {
        return (Unconfirmed, None);
    }
    // GDBus prints the final D-Bus call error, not an introspection error.
    // systemd's exact authorization rejection precedes enqueueing.
    if expected.is_none()
        && result.exit_code == 1
        && body.is_empty()
        && result.stderr == AUTH_REQUIRED
    {
        return (RefusedBeforeQueue, Some(id.to_owned()));
    }
    let job_id = body
        .strip_prefix("(objectpath '/org/freedesktop/systemd1/job/")
        .and_then(|rest| rest.strip_suffix("',)\n"))
        .and_then(|value| {
            (!value.is_empty() && value.bytes().all(|b| b.is_ascii_digit()))
                .then(|| value.parse::<u32>().ok())
                .flatten()
        });
    if result.exit_code == 0 && result.stderr.is_empty() && job_id.is_some_and(|id| id > 0) {
        return (Queued, None);
    }
    (Unconfirmed, None)
}

#[derive(uniffi::Object)]
pub struct SystemUnitSudo {
    session: Weak<Session>,
    target: Target,
    invocation: String,
    offer: Offer,
}

#[uniffi::export]
impl SystemUnitSudo {
    pub fn retire(&self) {
        self.offer.retire();
    }

    pub fn prepare(&self) -> Option<Arc<ReviewedSystemService>> {
        let epoch = project_epoch();
        if !self.offer.claim(epoch) {
            return None;
        }
        let session = self.session.upgrade()?;
        let task = session.review_complete_stderr(self.target.command(Some(&self.invocation)))?;
        (epoch == project_epoch()).then(|| {
            Arc::new(ReviewedSystemService {
                session: self.session.clone(),
                epoch,
                target: Some(self.target.clone()),
                invocation: Some(self.invocation.clone()),
                task,
            })
        })
    }
}

#[derive(uniffi::Record)]
pub struct SystemServiceResult {
    pub output: TaskResult,
    pub outcome: SystemUnitOutcome,
    pub sudo: Option<Arc<SystemUnitSudo>>,
}

#[derive(uniffi::Object)]
pub struct ReviewedSystemService {
    session: Weak<Session>,
    epoch: u64,
    target: Option<Target>,
    invocation: Option<String>,
    task: Arc<ReviewedTask>,
}

#[uniffi::export]
impl ReviewedSystemService {
    pub fn preview(&self) -> String {
        self.task.preview()
    }

    pub async fn run(self: Arc<Self>) -> Result<SystemServiceResult, RemoteError> {
        let mut output = self.task.clone().run().await?;
        let (outcome, sudo) = match &self.target {
            None => (SystemUnitOutcome::Legacy, None),
            Some(target) => {
                let (outcome, denied) = classified(target, &output, self.invocation.as_deref());
                let sudo = denied.and_then(|invocation| {
                    let owner = self.session.upgrade()?;
                    (owner.connected() && self.epoch == project_epoch()).then(|| {
                        Arc::new(SystemUnitSudo {
                            session: Arc::downgrade(&owner),
                            target: target.clone(),
                            invocation,
                            offer: Offer::new(self.epoch),
                        })
                    })
                });
                if let Some(raw) = output.stdout.strip_prefix(LEGACY_MARK) {
                    output.stdout = raw.into();
                } else if output.stdout.starts_with(MARK) {
                    output.stdout.clear();
                }
                (outcome, sudo)
            }
        };
        Ok(SystemServiceResult {
            output,
            outcome,
            sudo,
        })
    }
}

#[uniffi::export]
impl Session {
    pub fn prepare_system_service(
        self: Arc<Self>,
        unit: String,
        action: UnitAction,
    ) -> Option<Arc<ReviewedSystemService>> {
        if !matches!(action, UnitAction::Stop | UnitAction::Restart) {
            return None;
        }
        let epoch = project_epoch();
        let target = Target::new(unit.clone(), action);
        let task = if let Some(target) = &target {
            self.review_complete_stderr(target.command(None))?
        } else {
            self.review(action_command(false, &unit, action)?, None)?
        };
        (epoch == project_epoch()).then(|| {
            Arc::new(ReviewedSystemService {
                session: Arc::downgrade(&self),
                epoch,
                target,
                invocation: None,
                task,
            })
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const ID: &str = "da68b91fb021deadbeef1234a01be996";
    fn sample() -> Target {
        Target::new("nginx-web.service".into(), UnitAction::Stop).unwrap()
    }
    fn result(stdout: impl Into<String>, exit_code: u32, stderr: &str) -> TaskResult {
        TaskResult {
            stdout: stdout.into(),
            stderr: stderr.into(),
            exit_code,
            truncated: false,
        }
    }

    #[test]
    fn scope_targets_only_the_canonical_action_with_an_instance_guard() {
        assert!(Target::new("worker@.service".into(), UnitAction::Stop).is_none());
        assert!(Target::new("n\n.service".into(), UnitAction::Restart).is_none());
        assert!(Target::new("nginx.service".into(), UnitAction::Start).is_none());
        let t = sample();
        assert_eq!(
            t.path(),
            "/org/freedesktop/systemd1/unit/nginx_2dweb_2eservice"
        );
        let normal = t.script(None);
        let sudo = t.script(Some(ID));
        assert!(normal.contains("Unit.Stop"));
        assert!(!normal.contains("sudo"));
        assert!(sudo.contains(&format!("[ \"$instance\" != '{ID}' ]")));
        assert!(sudo.contains("/usr/bin/sudo -k -n -u root -- /usr/bin/gdbus"));
        assert!(sudo.contains("Unit.Stop"));
        assert!(!sudo.contains("Unit.Restart"));
        assert!(!sudo.contains("--interactive"));
        assert!(!sudo.contains("exec systemctl"));
        let r = Target::new("nginx-web.service".into(), UnitAction::Restart).unwrap();
        assert!(r.command(Some(ID)).contains("Unit.Restart"));
        assert!(!r.command(Some(ID)).contains("Unit.Stop"));
    }

    #[cfg(unix)]
    #[test]
    fn generated_shell_blocks_changed_instances_and_never_falls_back_after_dispatch() {
        use std::process::Command;

        let target = sample();
        let snapshot = |name: &str, id: &str| {
            format!(
                "Id={name}\nLoadState=loaded\nActiveState=active\nTransient=no\nInvocationID={id}\n"
            )
        };
        let fake_run = |observed: &str, expected: Option<&str>| {
            // Only stdio fixtures and the local shell run. Replace all fixed
            // production tool calls before giving the script to the fixture.
            let script = target
                .script(expected)
                .replace(&format!("{ENV} {SYSTEMCTL} show"), "fake_show")
                .replace("[ -x /usr/bin/gdbus ] && [ -x /usr/bin/systemctl ] && [ -S /run/dbus/system_bus_socket ] && ", "")
                .replace(&format!("exec {}", target.dbus(false)), "fake_normal")
                .replace(&format!("exec {}", target.dbus(true)), "fake_elevated")
                .replace(&format!("exec {}", action_command(false, &target.name, target.action).unwrap()), "fake_legacy");
            assert!(!script.contains("/usr/bin/"));
            assert!(!script.contains("exec "));
            let fake_tools = r#"observed=$1
denial=$2
fake_show() { printf '%s' "$observed"; }
fake_normal() { printf '%s' "$denial" >&2; exit 1; }
fake_elevated() { printf "%s\n" "(objectpath '/org/freedesktop/systemd1/job/31',)"; exit 0; }
fake_legacy() { printf '%s\n' 'legacy command'; exit 0; }
"#;
            let output = Command::new("/bin/sh")
                .args([
                    "-c",
                    &format!("{fake_tools}\n{script}"),
                    "fixture",
                    observed,
                    AUTH_REQUIRED,
                ])
                .env_clear()
                .output()
                .unwrap();
            TaskResult {
                stdout: String::from_utf8(output.stdout).unwrap(),
                stderr: String::from_utf8(output.stderr).unwrap(),
                exit_code: output.status.code().unwrap() as u32,
                truncated: false,
            }
        };

        let exact = snapshot(&target.name, ID);
        let normal = fake_run(&exact, None);
        assert_eq!(
            classified(&target, &normal, None),
            (SystemUnitOutcome::RefusedBeforeQueue, Some(ID.into()))
        );
        assert!(!normal.stdout.contains("legacy command"));
        let sudo = fake_run(&exact, Some(ID));
        assert_eq!(
            classified(&target, &sudo, Some(ID)),
            (SystemUnitOutcome::Queued, None)
        );

        for changed in [
            snapshot("nginx-other.service", ID),
            snapshot(&target.name, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"),
            format!("{exact}InvocationID={ID}\n"),
            exact.replace("ActiveState=active", "ActiveState=deactivating"),
            exact.replace("Transient=no", "Transient=yes"),
        ] {
            let sudo = fake_run(&changed, Some(ID));
            assert!(sudo.stdout.is_empty());
            assert_eq!(sudo.exit_code, 75);
            assert_eq!(
                classified(&target, &sudo, Some(ID)),
                (SystemUnitOutcome::Unconfirmed, None)
            );
        }
        let unsupported = fake_run(&exact.replace("Transient=no", "Transient=yes"), None);
        assert_eq!(
            classified(&target, &unsupported, None),
            (SystemUnitOutcome::Legacy, None)
        );
        assert_eq!(unsupported.stdout, format!("{LEGACY_MARK}legacy command\n"));
    }

    #[test]
    fn only_exact_typed_prequeue_denial_proposes_the_same_invocation() {
        let t = sample();
        let stamp = format!("{}{ID}\n", t.marker());
        let mut exact = result(stamp.clone(), 1, AUTH_REQUIRED);
        assert_eq!(
            classified(&t, &exact, None),
            (SystemUnitOutcome::RefusedBeforeQueue, Some(ID.into()))
        );
        assert_eq!(
            classified(&t, &exact, Some(ID)),
            (SystemUnitOutcome::Unconfirmed, None)
        );
        let fallback = result(format!("{LEGACY_MARK}{stamp}"), 1, AUTH_REQUIRED);
        assert_eq!(
            classified(&t, &fallback, None),
            (SystemUnitOutcome::Legacy, None)
        );
        exact.truncated = true;
        assert_eq!(
            classified(&t, &exact, None),
            (SystemUnitOutcome::Unconfirmed, None)
        );
        for bad in [
            result("", 1, AUTH_REQUIRED),
            result(&stamp, 2, AUTH_REQUIRED),
            result(&stamp, 1, "Timeout was reached\n"),
            result(&stamp, 1, AUTH_REQUIRED.trim_end()),
            result(format!("{stamp}unexpected"), 1, AUTH_REQUIRED),
            result(
                format!("{MARK} restart nginx-web.service {ID}\n"),
                1,
                AUTH_REQUIRED,
            ),
            result(
                format!("{}00000000000000000000000000000000\n", t.marker()),
                1,
                AUTH_REQUIRED,
            ),
        ] {
            assert!(classified(&t, &bad, None).1.is_none());
        }
    }

    #[test]
    fn enqueue_ack_is_not_completion_and_transport_failures_never_offer_retry() {
        let t = sample();
        let stamp = format!("{}{ID}\n", t.marker());
        let queued = result(
            format!("{stamp}(objectpath '/org/freedesktop/systemd1/job/31',)\n"),
            0,
            "",
        );
        assert_eq!(
            classified(&t, &queued, None),
            (SystemUnitOutcome::Queued, None)
        );
        assert_eq!(
            classified(&t, &queued, Some(ID)),
            (SystemUnitOutcome::Queued, None)
        );
        assert_eq!(
            classified(&t, &queued, Some("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")),
            (SystemUnitOutcome::Unconfirmed, None)
        );
        assert_eq!(
            classified(&t, &result(&stamp, 0, ""), None),
            (SystemUnitOutcome::Unconfirmed, None)
        );
        assert_eq!(
            classified(
                &t,
                &result(stamp, 1, "Error: The connection is closed\n"),
                None
            ),
            (SystemUnitOutcome::Unconfirmed, None)
        );
    }
}
