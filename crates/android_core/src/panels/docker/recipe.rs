//! A small Vite/npm subset of desktop shared/docker/dockerize/templates.
//! Previewing or writing source files never installs packages or runs a build.
use super::plans::{in_home, tagged};
use crate::{ssh::Session, tasks::ReviewedTask};
use std::sync::Arc;

#[derive(uniffi::Record)]
pub struct DockerRecipe {
    pub dockerfile: String,
    pub ignore: String,
    pub compose: String,
}

#[uniffi::export]
pub fn docker_recipe(image: String, port: u16, development: bool) -> Option<DockerRecipe> {
    if !tagged(&image) || port == 0 {
        return None;
    }
    let setup = "FROM node:24-bookworm-slim AS build\nWORKDIR /app\nRUN chown node:node /app\nUSER node\nCOPY --chown=node:node . .\nRUN npm ci\n";
    let (steps, target) = if development {
        (
            "EXPOSE 5173\nCMD [\"npm\",\"run\",\"dev\",\"--\",\"--host\",\"0.0.0.0\",\"--port\",\"5173\",\"--strictPort\"]\n",
            5173,
        )
    } else {
        (
            "RUN npm run build && test -s dist/index.html\nFROM nginx:alpine\nCOPY --from=build /app/dist/ /usr/share/nginx/html/\nRUN printf '%s\\n' 'server { listen 80; root /usr/share/nginx/html; location / { try_files $uri $uri/ /index.html; } }' > /etc/nginx/conf.d/default.conf\nEXPOSE 80\n",
            80,
        )
    };
    Some(DockerRecipe {
        dockerfile: format!("{setup}{steps}"),
        ignore: include_str!("application.dockerignore").into(),
        compose: format!(
            "services:\n  app:\n    image: \"{image}\"\n    ports:\n      - \"127.0.0.1:{port}:{target}\"\n"
        ),
    })
}

fn create(directory: &str, recipe: DockerRecipe) -> Option<String> {
    if directory == "." {
        return None;
    }
    let mut command = in_home(directory)?;
    // Refuse existing files (also dangling symlinks). Hard links preserve that rule
    // even after the preflight. Publish ignore first and Dockerfile last on purpose.
    command.push_str(
        r#"set -eu
umask 077
for f in package.json package-lock.json; do
  test -f "$f" && test ! -L "$f" || exit 1
done
for f in .dockerignore compose.yaml Dockerfile Dockerfile.dockerignore; do
  test ! -e "$f" && test ! -L "$f" || exit 1
done
d=$(mktemp -d ./.launcher.XXXXXXXX)
trap 'rm -f -- "$d"/.dockerignore "$d"/compose.yaml "$d"/Dockerfile; rmdir -- "$d"' EXIT
"#,
    );
    for (name, text) in [
        (".dockerignore", recipe.ignore),
        ("compose.yaml", recipe.compose),
        ("Dockerfile", recipe.dockerfile),
    ] {
        command.push_str(&format!(
            "cat > \"$d/{name}\" <<'LAUNCHER_END'\n{}\nLAUNCHER_END\nln -T -- \"$d/{name}\" ./{name}\n",
            text.trim_end()
        ));
    }
    Some(command)
}

#[uniffi::export]
impl Session {
    pub fn prepare_docker_recipe(
        self: Arc<Self>,
        directory: String,
        image: String,
        port: u16,
        development: bool,
    ) -> Option<Arc<ReviewedTask>> {
        let files = docker_recipe(image, port, development)?;
        self.review(create(&directory, files)?, None)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recipes_only_publish_on_loopback() {
        for tag in ["name", "a:v\nimage: evil", "a:$HOME", "a:1\""] {
            assert!(docker_recipe(tag.into(), 8080, false).is_none());
        }
        assert!(docker_recipe("web:v1".into(), 0, false).is_none());
        let dev = docker_recipe("me/web:dev".into(), 8080, true).unwrap();
        assert!(dev.dockerfile.contains("USER node"));
        assert!(dev.compose.contains("127.0.0.1:8080:5173"));
        assert!(dev.ignore.contains("**/.env*"));
        assert!(create("../app", dev).is_none());
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn publishes_reviewed_bytes_without_replacing_existing_files() {
        use std::{fs, process::Command};
        let home = tempfile::tempdir().unwrap();
        let dir = home.path().join("web");
        fs::create_dir(&dir).unwrap();
        let recipe = || docker_recipe("web:v1".into(), 8080, false).unwrap();
        let plan = create("web", recipe()).unwrap();
        let run = || {
            Command::new("sh")
                .env_clear()
                .env("PATH", "/usr/bin:/bin")
                .env("HOME", home.path())
                .args(["-c", &plan])
                .status()
                .unwrap()
                .success()
        };
        assert!(!run());
        for f in ["package.json", "package-lock.json"] {
            fs::write(dir.join(f), "{}").unwrap();
        }
        let target = dir.join("Dockerfile");
        std::os::unix::fs::symlink("missing", &target).unwrap();
        assert!(!run());
        assert!(!dir.join(".dockerignore").exists());
        fs::remove_file(&target).unwrap();
        assert!(run());
        assert_eq!(fs::read_to_string(&target).unwrap(), recipe().dockerfile);
        assert_eq!(
            fs::read_to_string(dir.join("compose.yaml")).unwrap(),
            recipe().compose
        );
        fs::write(&target, "preserve").unwrap();
        assert!(!run());
        assert_eq!(fs::read_to_string(target).unwrap(), "preserve");
    }
}
