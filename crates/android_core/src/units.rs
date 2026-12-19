//! Remote Linux only: a PRoot guest does not imply a running systemd.
//! Mirrors materaudit's shared/systemd service rows and user/system scope.
mod create;
mod installed;
mod main_file;
mod preview;
mod readiness;
mod reload_sudo;
mod service_sudo;

use crate::{
    panels::{MAX_ROWS, bounded_lines},
    ssh::{RemoteError, Session},
    store::{self, SavedServer},
    tasks::{ReviewedTask, literal},
    termux::project_argv,
};
use std::sync::Arc;

#[derive(uniffi::Record)]
pub struct ServiceRow {
    pub name: String,
    pub loaded: String,
    pub active: String,
    pub substate: String,
    pub description: String,
}

#[derive(Clone, Copy, uniffi::Enum)]
pub enum UnitView {
    Status,
    Files,
    Dependencies,
    Journal,
}

#[derive(Clone, Copy, uniffi::Enum)]
pub enum UnitAction {
    Start,
    Stop,
    Restart,
    Enable,
    Disable,
}

impl UnitAction {
    fn verb(self) -> &'static str {
        match self {
            Self::Start => "start",
            Self::Stop => "stop",
            Self::Restart => "restart",
            Self::Enable => "enable",
            Self::Disable => "disable",
        }
    }
}

fn valid_unit(name: &str) -> bool {
    name.len() <= 255
        && name
            .strip_suffix(".service")
            .is_some_and(|base| !base.is_empty() && !base.starts_with('-'))
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b":_-.@\\".contains(&b))
}

fn parse_units(text: &str) -> Result<Vec<ServiceRow>, RemoteError> {
    let rows: Vec<_> = bounded_lines(text, MAX_ROWS)?
        .filter_map(|line| {
            let line = line.trim().trim_start_matches(['●', '*']);
            if line.len() > 8192 || line.chars().any(|c| c.is_control() && c != '\t') {
                return None;
            }
            let mut fields = line.split_ascii_whitespace();
            let name = fields.next()?;
            if !valid_unit(name) {
                return None;
            }
            Some(ServiceRow {
                name: name.into(),
                loaded: fields.next()?.into(),
                active: fields.next()?.into(),
                substate: fields.next()?.into(),
                description: fields.collect::<Vec<_>>().join(" "),
            })
        })
        .collect();
    if rows.is_empty() && !text.trim().is_empty() {
        return Err(RemoteError::Failed);
    }
    Ok(rows)
}

fn systemctl(user: bool) -> &'static str {
    if user {
        "systemctl --user --no-pager --no-ask-password"
    } else {
        "systemctl --system --no-pager --no-ask-password"
    }
}

fn daemon_reload_command(user: bool) -> String {
    format!("{} daemon-reload", systemctl(user))
}

fn details(user: bool, name: &str, view: UnitView) -> Option<String> {
    if !valid_unit(name) {
        return None;
    }
    let unit = literal(name);
    let ctl = systemctl(user);
    Some(match view {
        UnitView::Status => format!(
            "{ctl} show --property=Id,Description,Transient,LoadState,ActiveState,SubState,UnitFileState,MainPID,Result,ExecMainStatus,ActiveEnterTimestamp,MemoryCurrent,CPUUsageNSec,NRestarts -- {unit}"
        ),
        UnitView::Files => {
            format!("{ctl} show --property=FragmentPath,SourcePath,DropInPaths -- {unit}")
        }
        UnitView::Dependencies => format!(
            "{ctl} show --property=Id,LoadState,Requires,Wants,RequiredBy,WantedBy,Before,After,Conflicts,PartOf,BindsTo -- {unit}"
        ),
        UnitView::Journal => {
            let scope = if user { "--user --user-unit" } else { "--unit" };
            format!("journalctl --no-pager -n 300 --output=short-iso {scope}={unit}")
        }
    })
}

fn action_command(user: bool, name: &str, action: UnitAction) -> Option<String> {
    if name.ends_with("@.service") {
        return None; // A template is not a specific instance.
    }
    valid_unit(name).then(|| format!("{} {} -- {}", systemctl(user), action.verb(), literal(name)))
}

#[derive(Clone, Copy)]
struct LaunchOptions {
    restart_on_failure: bool,
    restart_delay: u32,
    stop_timeout: u32,
}

impl LaunchOptions {
    fn properties(self) -> Option<String> {
        if !(1..=60).contains(&self.restart_delay) || !(1..=120).contains(&self.stop_timeout) {
            return None;
        }
        let mut props = format!(" --property=TimeoutStopSec={}s", self.stop_timeout);
        if self.restart_on_failure {
            props.push_str(&format!(
                " --property=Restart=on-failure --property=RestartSec={}s --property=StartLimitIntervalSec=300s --property=StartLimitBurst=5",
                self.restart_delay
            ));
        } else {
            props.push_str(" --property=Restart=no");
        }
        Some(props)
    }
}

fn project_identity(server: &SavedServer, key: &str) -> Option<(String, String)> {
    if !server.valid()
        || key.len() != 32
        || !key
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
    {
        return None;
    }
    let unit = format!("server-launcher-{key}.service");
    let marker = literal(&format!("Server Launcher {key}"));
    Some((unit, marker))
}

fn project_guard(unit: &str, marker: &str) -> String {
    let ctl = systemctl(true);
    format!(
        "test \"$({ctl} show --property=Transient --value -- {unit})\" = yes && test \"$({ctl} show --property=Description --value -- {unit})\" = {marker}"
    )
}

fn project_command(
    server: &SavedServer,
    key: &str,
    action: UnitAction,
    options: Option<LaunchOptions>,
) -> Option<String> {
    if options.is_some() && !matches!(action, UnitAction::Start) {
        return None;
    }
    let (unit, marker) = project_identity(server, key)?;
    match action {
        UnitAction::Start => {
            let (program, argv) = project_argv(server)?;
            let args = argv.into_iter().map(literal).collect::<Vec<_>>().join(" ");
            let cwd = literal(&server.cwd);
            let properties = match options {
                Some(policy) => policy.properties()?,
                None => String::new(),
            };
            Some(format!(
                "systemd-run --user --no-ask-password --collect --property=Type=exec{properties} --unit={unit} --description={marker} --working-directory=\"$HOME\"/{cwd} -- {program} {args}"
            ))
        }
        UnitAction::Stop | UnitAction::Restart => {
            // A listening socket is not proof of process ownership. Never signal
            // a PID, target a port, or stop a persistent service with this shortcut.
            let guard = project_guard(&unit, &marker);
            let command = action_command(true, &unit, action)?;
            Some(format!("{guard} && {command}"))
        }
        UnitAction::Enable | UnitAction::Disable => None,
    }
}

#[uniffi::export]
impl Session {
    pub async fn units(self: Arc<Self>, user: bool) -> Result<Vec<ServiceRow>, RemoteError> {
        let command = format!(
            "{} list-units --type=service --all --plain --no-legend --full",
            systemctl(user)
        );
        parse_units(&self.exec(command).await?)
    }

    pub async fn unit_details(
        self: Arc<Self>,
        user: bool,
        name: String,
        view: UnitView,
    ) -> Result<String, RemoteError> {
        self.exec(details(user, &name, view).ok_or(RemoteError::Failed)?)
            .await
    }

    pub fn prepare_unit(
        self: Arc<Self>,
        user: bool,
        name: String,
        action: UnitAction,
    ) -> Option<Arc<ReviewedTask>> {
        self.review(action_command(user, &name, action)?, None)
    }

    /// Reload only the selected manager, with its existing SSH user's permissions.
    /// No unit name, credential, shell input or fallback is accepted in this review.
    pub fn prepare_unit_manager_reload(self: Arc<Self>, user: bool) -> Option<Arc<ReviewedTask>> {
        self.review(daemon_reload_command(user), None)
    }

    pub fn prepare_project(self: Arc<Self>, server: SavedServer) -> Option<Arc<ReviewedTask>> {
        self.prepare_project_action(server, UnitAction::Start)
    }

    pub fn prepare_project_action(
        self: Arc<Self>,
        server: SavedServer,
        action: UnitAction,
    ) -> Option<Arc<ReviewedTask>> {
        self.review_project(server, action, None)
    }

    pub fn prepare_project_preview(
        self: Arc<Self>,
        server: SavedServer,
    ) -> Option<Arc<ReviewedTask>> {
        self.review_saved(server, preview::command)
    }

    /// Manual start only. Does not install a persistent unit or enable boot.
    pub fn prepare_project_with_options(
        self: Arc<Self>,
        server: SavedServer,
        restart_on_failure: bool,
        restart_delay: u32,
        stop_timeout: u32,
    ) -> Option<Arc<ReviewedTask>> {
        self.review_project(
            server,
            UnitAction::Start,
            Some(LaunchOptions {
                restart_on_failure,
                restart_delay,
                stop_timeout,
            }),
        )
    }
}

impl Session {
    fn review_project(
        self: Arc<Self>,
        server: SavedServer,
        action: UnitAction,
        options: Option<LaunchOptions>,
    ) -> Option<Arc<ReviewedTask>> {
        self.review_saved(server, |project, key| {
            project_command(project, key, action, options)
        })
    }

    fn review_saved(
        self: Arc<Self>,
        server: SavedServer,
        plan: impl FnOnce(&SavedServer, &str) -> Option<String>,
    ) -> Option<Arc<ReviewedTask>> {
        let epoch = store::project_epoch();
        let key = store::saved_project(&self.workspace, &server)?;
        let review = self.review(plan(&server, &key)?, None)?;
        (store::project_epoch() == epoch).then_some(review)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn manager_reload_command_has_only_scope_and_the_fixed_verb() {
        assert_eq!(
            daemon_reload_command(false),
            "systemctl --system --no-pager --no-ask-password daemon-reload"
        );
        assert_eq!(
            daemon_reload_command(true),
            "systemctl --user --no-pager --no-ask-password daemon-reload"
        );
    }

    #[test]
    fn systemd_rows_keep_scope_description_and_substate() {
        let rows = parse_units(
            "● demo.service loaded failed failed Utility for docs\nserver@10.service loaded active running API\nhome.mount loaded active mounted Home\nbad.service loaded\n",
        ).unwrap();
        assert!(parse_units(&"x.service loaded active running\n".repeat(MAX_ROWS + 1)).is_err());
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].description, "Utility for docs");
        assert_eq!(rows[1].substate, "running");
        assert!(
            details(true, &rows[1].name, UnitView::Journal)
                .unwrap()
                .ends_with("--user --user-unit='server@10.service'")
        );
        assert!(
            details(false, "demo.service", UnitView::Files)
                .unwrap()
                .contains("FragmentPath")
        );
        assert!(
            action_command(true, "demo.service", UnitAction::Restart)
                .unwrap()
                .ends_with("restart -- 'demo.service'")
        );
        for bad in [
            "*.service",
            "name",
            "--bad.service",
            "a';true.service",
            "a/b.service",
            "x\n.service",
            ".service",
        ] {
            assert!(action_command(false, bad, UnitAction::Disable).is_none());
            assert!(details(true, bad, UnitView::Dependencies).is_none());
        }
        assert!(action_command(true, "job@.service", UnitAction::Start).is_none());
        assert!(action_command(true, "job@demo.service", UnitAction::Start).is_some());
    }

    #[test]
    fn project_status_can_distinguish_transient_services_without_reading_secrets() {
        let cmd = details(true, "demo.service", UnitView::Status).unwrap();
        assert!(cmd.contains("--user"));
        assert!(cmd.contains("Id,Description,Transient,LoadState,ActiveState"));
        assert!(!cmd.contains("Environment"));
        assert!(!cmd.contains("ExecStart"));
    }

    #[test]
    fn managed_project_never_signals_an_arbitrary_listener() {
        let mut server = SavedServer {
            name: "Docs".into(),
            cwd: "dev/docs".into(),
            port: 8888,
            command: "npm run dev".into(),
        };
        let id = "b".repeat(32);
        let launch = project_command(&server, &id, UnitAction::Start, None).unwrap();
        assert!(launch.contains("--property=Type=exec"));
        assert!(launch.ends_with("--working-directory=\"$HOME\"/'dev/docs' -- npm 'run' 'dev'"));
        for action in [UnitAction::Stop, UnitAction::Restart] {
            let cmd = project_command(&server, &id, action, None).unwrap();
            assert!(cmd.contains("--property=Transient"));
            assert!(cmd.contains(&format!("= 'Server Launcher {id}' &&")));
            assert!(!cmd.contains("8888"));
            assert!(cmd.ends_with(&format!(
                "{} -- 'server-launcher-{id}.service'",
                action.verb()
            )));
        }
        assert!(project_command(&server, &id, UnitAction::Enable, None).is_none());
        assert!(project_command(&server, "bad", UnitAction::Stop, None).is_none());
        server.command = "npm start; something".into();
        assert!(project_command(&server, &id, UnitAction::Start, None).is_none());
    }

    #[test]
    fn manual_start_options_are_bounded_and_user_scoped() {
        let server = SavedServer {
            name: "Docs".into(),
            cwd: "demo".into(),
            port: 8800,
            command: "npm start".into(),
        };
        let id = "c".repeat(32);
        let policy = LaunchOptions {
            restart_on_failure: true,
            restart_delay: 60,
            stop_timeout: 120,
        };
        let command = project_command(&server, &id, UnitAction::Start, Some(policy)).unwrap();
        for expected in [
            "systemd-run --user",
            "--property=Restart=on-failure",
            "--property=RestartSec=60s",
            "--property=TimeoutStopSec=120s",
            "--property=StartLimitBurst=5",
            "--property=StartLimitIntervalSec=300s",
        ] {
            assert!(command.contains(expected));
        }
        for bad in ["sudo", " enable ", "--system", "--on-boot"] {
            assert!(!command.contains(bad));
        }
        for action in [
            UnitAction::Stop,
            UnitAction::Restart,
            UnitAction::Enable,
            UnitAction::Disable,
        ] {
            assert!(project_command(&server, &id, action, Some(policy)).is_none());
        }
        for (restart_delay, stop_timeout) in
            [(0, 1), (61, 1), (1, 0), (1, 121), (u32::MAX, u32::MAX)]
        {
            let bad = LaunchOptions {
                restart_delay,
                stop_timeout,
                ..policy
            };
            assert!(project_command(&server, &id, UnitAction::Start, Some(bad)).is_none());
        }
        let manual = LaunchOptions {
            restart_on_failure: false,
            restart_delay: 1,
            stop_timeout: 1,
        };
        let no_restart = project_command(&server, &id, UnitAction::Start, Some(manual)).unwrap();
        assert!(no_restart.contains("Restart=no"));
        assert!(!no_restart.contains("RestartSec"));
        let default = project_command(&server, &id, UnitAction::Start, None).unwrap();
        assert!(!default.contains("Restart=") && !default.contains("TimeoutStopSec"));
    }
}
