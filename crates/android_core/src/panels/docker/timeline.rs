//! Group BuildKit --progress=plain by numeric vertex ID, not by caption:
//! parallel stages can have identical names. Adapted from materaudit's
//! shared/docker/jobs/build_steps.rs. Keep diagnostics in a separate group
//! instead of assigning an unnumbered failure to whichever vertex was last.
use super::super::visible;
use std::collections::HashMap;

const VERTEX_LIMIT: usize = 2048;

#[derive(Debug, uniffi::Record)]
pub struct DockerStep {
    pub id: String,
    pub title: String,
    pub group: String,
    pub number: String,
    pub state: String,
    pub elapsed: String,
    pub output: String,
}

fn label(text: &str) -> (&'static str, &str, &str) {
    if let Some((prefix, name)) = text.strip_prefix('[').and_then(|s| s.split_once("] ")) {
        if matches!(prefix, "internal" | "auth") {
            return ("Setup", "", name);
        }
        if let Some(number) = prefix.split_whitespace().last()
            && let Some((step, count)) = number.split_once('/')
            && let (Ok(step), Ok(count)) = (step.parse::<u32>(), count.parse::<u32>())
            && step > 0
            && step <= count
        {
            return ("Dockerfile", number, name);
        }
    }
    ("Output", "", text)
}

impl DockerStep {
    fn new(id: String, text: &str) -> Self {
        let (group, number, title) = label(text);
        Self {
            id,
            title: visible(title.to_owned()),
            number: number.into(),
            group: group.into(),
            state: "Running".into(),
            elapsed: String::new(),
            output: String::new(),
        }
    }

    fn append(&mut self, text: &str) {
        if !self.output.is_empty() {
            self.output.push('\n');
        }
        self.output.push_str(text);
    }

    fn event(&mut self, text: &str) {
        if text == "DONE" || text.starts_with("DONE ") {
            if self.state == "Running" {
                self.state = "Done".into();
            }
            self.elapsed = text.strip_prefix("DONE ").unwrap_or_default().to_owned();
        } else if text == "CACHED" {
            self.state = "Cached".into();
        } else if text == "SKIPPED" {
            self.state = "Skipped".into();
        } else if text.starts_with("ERROR:") {
            self.state = "Failed".into();
        } else if matches!(text, "CANCELED" | "CANCELLED") {
            self.state = "Canceled".into();
        }
    }
}

fn numbered(line: &str) -> Option<(&str, &str)> {
    let (id, text) = line.strip_prefix('#')?.split_once(' ')?;
    // BuildKit's plain printer reserves #0 for the builder description.
    if id.is_empty()
        || id.starts_with('0')
        || id.len() > 10
        || !id.bytes().all(|c| c.is_ascii_digit())
    {
        return None;
    }
    Some((id, text))
}

#[uniffi::export]
pub fn docker_build_steps(output: String, finished: bool) -> Vec<DockerStep> {
    // Two bounded task streams can expand 3x when invalid UTF-8 is replaced.
    if output.len() > 6 * 1024 * 1024 + 128 {
        return Vec::new();
    }
    let mut ids = HashMap::<&str, usize>::new();
    let mut rows = Vec::<DockerStep>::new();
    let mut extra = DockerStep::new("other".into(), "Build messages");
    extra.state = "Log".into();
    for line in output.lines() {
        let Some((id, text)) = numbered(line) else {
            extra.append(line);
            continue;
        };
        if let Some(&index) = ids.get(id) {
            let step = &mut rows[index];
            step.event(text);
            step.append(line);
        } else if rows.len() < VERTEX_LIMIT {
            let mut step = DockerStep::new(format!("#{id}"), text);
            step.event(text);
            // Title and terminal messages can be the same for a clipped stream.
            if step.state != "Running" {
                step.title = format!("Step #{id}");
                step.append(line);
            }
            ids.insert(id, rows.len());
            rows.push(step);
        } else {
            extra.append(line);
        }
    }
    if !extra.output.is_empty() {
        rows.push(extra);
    }
    for row in &mut rows {
        if finished && row.state == "Running" {
            row.state = "Incomplete".into();
        }
        row.output = visible(std::mem::take(&mut row.output));
        row.elapsed = visible(std::mem::take(&mut row.elapsed));
    }
    rows
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parallel_steps_do_not_steal_duplicate_titles_or_failures() {
        let text = concat!(
            "#1 [internal] load Dockerfile\n#1 DONE 0.1s\n",
            "#2 [builder 2/4] RUN npm ci\n#3 [stage 2/4] RUN npm ci\n",
            "#2 0.5 downloading\n#3 CACHED\n#2 ERROR: fixture failed\n",
            "------\nunattributed detail\n#4 [stage 3/4] COPY . .\n"
        );
        let rows = docker_build_steps(text.into(), true);
        assert_eq!(rows.len(), 5);
        assert_eq!(rows[0].group, "Setup");
        assert_eq!(rows[0].elapsed, "0.1s");
        assert_eq!(rows[1].title, rows[2].title);
        assert_eq!(rows[1].number, "2/4");
        assert_eq!(rows[1].state, "Failed");
        assert_eq!(
            rows[1].output,
            "#2 0.5 downloading\n#2 ERROR: fixture failed"
        );
        assert_eq!(rows[2].state, "Cached");
        assert_eq!(rows[3].state, "Incomplete");
        assert_eq!(rows[4].output, "------\nunattributed detail");
    }

    #[test]
    fn builder_header_and_skipped_vertices_do_not_invent_work() {
        let plain = "#0 building with local driver\n#1 [1/2] FROM base\n#1 CACHED\n#2 [2/2] RUN test\n#2 SKIPPED";
        for finished in [false, true] {
            let rows = docker_build_steps(plain.into(), finished);
            assert_eq!(rows.len(), 3);
            assert_eq!(rows[0].state, "Cached");
            assert_eq!(rows[1].state, "Skipped");
            assert_eq!(rows[1].output, "#2 SKIPPED");
            assert_eq!(rows[2].state, "Log");
            assert_eq!(rows[2].output, "#0 building with local driver");
        }
    }

    #[test]
    fn preserve_unknown_raw_lines_and_never_guess_completion() {
        let text = "#0 building with default builder\n#2 [1/3] FROM alpine\n#2 CANCELED\r\n#xyz raw\n#3 DONE 0.1s";
        let steps = docker_build_steps(text.into(), false);
        assert_eq!(steps[0].state, "Canceled");
        assert_eq!(steps[1].output, "#3 DONE 0.1s");
        assert_eq!(steps[2].state, "Log");
        assert_eq!(
            steps[2].output,
            "#0 building with default builder\n#xyz raw"
        );
        let noisy = (0..2200).map(|id| format!("#{id} item\n")).collect();
        let rows = docker_build_steps(noisy, true);
        assert_eq!(rows.len(), VERTEX_LIMIT + 1);
        assert!(rows.last().unwrap().output.contains("#2199 item"));
    }
}
