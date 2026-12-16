//! One explicitly reviewed one-second I/O sample from one verified SSH
//! process. No process control or other PID enumeration.
use super::machine::{bytes, process_id};
use crate::ssh::{
    RemoteError::{self, Failed},
    Session, scoped,
};
use crate::tasks::{ReviewedTask, hidden};
use std::{sync::Arc, time::Duration};

// The proc cwd stays pinned throughout each command. A disappeared process
// fails rather than resolving a fresh absolute /proc path for its PID.
const SNAPSHOT: &str = r#"
    function decimal(v) { return length(v)<=20 && v ~ /^(0|[1-9][0-9]*)$/ }
    function identity(   line, more, code, tail, f, n, i, uid, fields) {
        code = (getline line < "stat")
        more = (getline tail < "stat")
        close("stat")
        if (code!=1 || more!=0 || length(line)>4096 || index(line,pid " (")!=1) return ""
        tail=line
        sub(/^.*\) /,"",tail)
        if (tail==line || split(tail,f,/ +/)<20 || !decimal(f[20])) return ""
        label=substr(line,length(pid)+3,length(line)-length(tail)-length(pid)-4)
        gsub(/[[:cntrl:]]/," ",label)
        if (label=="" || length(label)>64) return ""
        # stat field 22 is the start time; the suffix starts at field 3.
        start=f[20]
        while ((code=(getline line < "status"))==1) {
            if (++n>256 || length(line)>8192) { close("status"); return "" }
            if (line !~ /^Uid:[ \t]+/) continue
            if (uid!="" || split(line,fields,/[ \t]+/)!=5) { close("status"); return "" }
            for (i=2;i<=5;i++) {
                if (!decimal(fields[i]) || length(fields[i])>10) { close("status"); return "" }
                uid=uid ":" fields[i]
            }
        }
        close("status")
        if (code!=0 || uid=="") return ""
        return start uid
    }
    function io(   line, code, n, fields) {
        while ((code=(getline line < "io"))==1) {
            if (++n>32 || length(line)>256) { close("io"); return 0 }
            if (line !~ /^(read_bytes|write_bytes):[ \t]+/) continue
            if (split(line,fields,/[ \t]+/)!=2 || !decimal(fields[2])) { close("io"); return 0 }
            if (fields[1]=="read_bytes:" && rb=="") rb=fields[2]
            else if (fields[1]=="write_bytes:" && wb=="") wb=fields[2]
            else { close("io"); return 0 }
        }
        close("io")
        return code==0 && rb!="" && wb!=""
    }
    BEGIN {
        before=identity(); name=label
        if (before=="" || expected!="" && expected!=before) exit 1
        if (expected!="") {
            if (!io()) exit 1
            code=(getline line < "/proc/uptime")
            close("/proc/uptime")
            if (code!=1 || length(line)>64 || split(line,times,/ +/)!=2) exit 1
        }
        if (identity()!=before || label!=name) exit 1
        if (expected=="") printf "%s\t%s\t%s\n",pid,before,name
        else printf "%s\t%s\t%s\t%s\t%s\t%s\n",pid,before,times[1],rb,wb,name
        exit
    }
"#;

#[derive(Debug, PartialEq, Eq)]
struct Identity {
    pid: u32,
    start: u64,
    uids: [u32; 4],
    name: String,
}

fn decimal(value: &str) -> Option<u64> {
    let n = value.parse::<u64>().ok()?;
    (n.to_string() == value).then_some(n)
}

impl Identity {
    fn read(pid: &str, marker: &str, name: &str) -> Option<Self> {
        let mut fields = marker.split(':');
        let start = decimal(fields.next()?)?;
        let mut uids = [0; 4];
        for uid in &mut uids {
            *uid = decimal(fields.next()?)?.try_into().ok()?;
        }
        if fields.next().is_some()
            || name.len() > 64
            || name.trim().is_empty()
            || name.chars().any(char::is_control)
        {
            return None;
        }
        Some(Self {
            pid: process_id(pid)?,
            start,
            uids,
            name: name.into(),
        })
    }

    fn marker(&self) -> String {
        let [real, effective, saved, fs] = self.uids;
        format!("{}:{real}:{effective}:{saved}:{fs}", self.start)
    }
}

fn query(pid: u32, identity: Option<&Identity>) -> String {
    let expected = identity.map(Identity::marker).unwrap_or_default();
    let mut command = format!(
        r#"CDPATH= cd /proc/{pid} || exit 1
snapshot() {{
    LC_ALL=C awk -v pid={pid} -v expected='{expected}' '{SNAPSHOT}' </dev/null
}}
snapshot"#
    );
    if identity.is_some() {
        command.push_str(" && sleep 1 && snapshot");
    }
    command
}

fn identity(text: &str, selected: u32) -> Option<Identity> {
    let mut lines = text.lines();
    let mut fields = lines.next()?.split('\t');
    let result = Identity::read(fields.next()?, fields.next()?, fields.next()?)?;
    (text.len() <= 512
        && lines.next().is_none()
        && fields.next().is_none()
        && result.pid == selected)
        .then_some(result)
}

fn centiseconds(value: &str) -> Option<u64> {
    let (whole, part) = value.split_once('.')?;
    if part.len() != 2 || !part.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    decimal(whole)?
        .checked_mul(100)?
        .checked_add(part.parse().ok()?)
}

fn reading(line: &str, expected: &Identity) -> Option<(u64, u64, u64)> {
    let mut fields = line.split('\t');
    let pid = fields.next()?;
    let marker = fields.next()?;
    let time = centiseconds(fields.next()?)?;
    let read = decimal(fields.next()?)?;
    let write = decimal(fields.next()?)?;
    let found = Identity::read(pid, marker, fields.next()?)?;
    (fields.next().is_none() && found == *expected).then_some((time, read, write))
}

#[derive(uniffi::Record)]
pub struct ProcessIoSample {
    pub read_rate: String,
    pub write_rate: String,
    pub elapsed_ms: u32,
}

fn sample(text: &str, expected: &Identity) -> Option<ProcessIoSample> {
    if text.len() > 1024 {
        return None;
    }
    let mut lines = text.lines();
    let (a, r0, w0) = reading(lines.next()?, expected)?;
    let (b, r1, w1) = reading(lines.next()?, expected)?;
    let elapsed = b.checked_sub(a)?;
    if lines.next().is_some() || !(80..=250).contains(&elapsed) {
        return None;
    }
    let rate = |end: u64, start: u64| {
        let delta = u128::from(end.checked_sub(start)?);
        let rate: u64 = (delta * 100 / u128::from(elapsed)).try_into().ok()?;
        Some(if delta > 0 && rate == 0 {
            "<1 B/s".into()
        } else {
            format!("{}/s", bytes(rate))
        })
    };
    Some(ProcessIoSample {
        read_rate: rate(r1, r0)?,
        write_rate: rate(w1, w0)?,
        elapsed_ms: elapsed as u32 * 10,
    })
}

/// Stable process identity, one Session and the existing one-use native gate.
#[derive(uniffi::Object)]
pub struct ProcessIoReview {
    task: Arc<ReviewedTask>,
    current: Identity,
}

#[uniffi::export]
impl Session {
    pub async fn prepare_process_io_rate(
        self: Arc<Self>,
        selected_pid: String,
    ) -> Result<Arc<ProcessIoReview>, RemoteError> {
        let pid = process_id(&selected_pid).ok_or(Failed)?;
        let answer = self.clone().read_streams(query(pid, None)).await?;
        if answer.truncated || !answer.stderr.is_empty() {
            return Err(Failed);
        }
        let current = identity(&answer.stdout, pid).ok_or(Failed)?;
        let task = self
            .review(query(pid, Some(&current)), None)
            .ok_or(Failed)?;
        Ok(Arc::new(ProcessIoReview { task, current }))
    }
}

#[uniffi::export]
impl ProcessIoReview {
    pub fn identity(&self) -> String {
        let Identity {
            pid,
            start,
            uids: [real, effective, saved, fs],
            name,
        } = &self.current;
        format!(
            "{}\nPID {pid}\nUIDs (real / effective / saved / filesystem): {real} / {effective} / {saved} / {fs}\nStart: {start} ticks since host boot",
            name.replace(hidden, "�")
        )
    }

    pub async fn measure(self: Arc<Self>) -> Result<ProcessIoSample, RemoteError> {
        scoped(async move {
            let result = tokio::time::timeout(Duration::from_secs(8), self.task.clone().run())
                .await
                .map_err(|_| Failed)??
                .checked()?;
            if result.truncated || !result.stderr.is_empty() {
                return Err(Failed);
            }
            sample(&result.stdout, &self.current).ok_or(Failed)
        })
        .await
        .map_err(|_| Failed)?
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn samples_need_the_reviewed_process_and_real_time() {
        let process = identity("27\t81:1000:1000:1000:1000\tworker) test\n", 27).unwrap();
        let sample_line = |marker: &str, time: &str, read: u64, write: u64| {
            format!("27\t{marker}\t{time}\t{read}\t{write}\tworker) test\n")
        };
        let marker = process.marker();
        let first = sample_line(&marker, "100.10", 20, 30);
        let second = sample_line(&marker, "101.35", 1270, 30);
        let rates = sample(&format!("{first}{second}"), &process).unwrap();
        assert_eq!(rates.elapsed_ms, 1250);
        assert_eq!(rates.read_rate, "1000 B/s");
        assert_eq!(rates.write_rate, "0 B/s"); // A verified unchanged counter, not missing data.
        let tiny = sample(
            &format!("{first}{}", sample_line(&marker, "101.35", 21, 30)),
            &process,
        )
        .unwrap();
        assert_eq!(tiny.read_rate, "<1 B/s");
        for bad in [
            sample_line("82:1000:1000:1000:1000", "101.35", 1270, 30),
            sample_line("81:1000:1001:1000:1000", "101.35", 1270, 30),
            sample_line(&marker, "100.31", 1210, 30),
            sample_line(&marker, "103.31", 1210, 30),
            sample_line(&marker, "101.35", 19, 30),
            sample_line(&marker, "101.35", 1210, 29),
            sample_line(&marker, "100.90", u64::MAX, 30),
            second.replace("worker) test", "replaced"),
            second.replace("27\t", "28\t"),
            second.replace("\t30\t", "\t\t"),
            second.replace("\t1270\t", "\t+1270\t"),
            second.replace("101.35", "18446744073709551615.00"),
        ] {
            assert!(
                sample(&format!("{first}{bad}"), &process).is_none(),
                "{bad:?}"
            );
        }
        assert!(sample(&first, &process).is_none());
        assert!(identity("27\t81:1000:1000:1000:1000\tworker\n", 28).is_none());
        assert!(identity("27\t81:1000:1000:0:4294967296\tworker\n", 27).is_none());
        assert!(identity("27\t81:1000:1000:0:0\tone\ttwo\n", 27).is_none());
    }

    #[test]
    fn only_one_pinned_process_is_read() {
        let expected = identity("27\t81:1000:1000:1000:1000\tread only\n", 27).unwrap();
        let command = query(27, Some(&expected));
        assert!(command.starts_with("CDPATH= cd /proc/27 || exit 1"));
        assert!(command.contains("expected='81:1000:1000:1000:1000'"));
        assert_eq!(command.matches("sleep 1").count(), 1);
        for denied in [
            "cmdline", "environ", "/proc/*", "/mem", "/fd", "sudo", "kill ", "ps ",
        ] {
            assert!(!command.contains(denied), "{denied}");
        }
        assert!(!query(27, None).contains("sleep"));
    }
}
