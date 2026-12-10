//! Local, content-free usage statistics. Only counts are stored, never text.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::path::Path;

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct Stats {
    /// AI runs per mode.
    pub runs: BTreeMap<String, u64>,
    /// Suggestions pasted back into an app.
    pub replacements: u64,
    /// Words in selections that were rewritten and accepted.
    pub words_improved: u64,
    /// Accepted replacements per day (YYYY-MM-DD), last 30 days.
    pub daily: BTreeMap<String, u64>,
    /// Accepted replacements per app label.
    pub apps: BTreeMap<String, u64>,
}

impl Stats {
    pub fn load(path: &Path) -> Stats {
        std::fs::read_to_string(path).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default()
    }
    pub fn save(&self, path: &Path) {
        if let Some(d) = path.parent() {
            let _ = std::fs::create_dir_all(d);
        }
        let _ = std::fs::write(path, serde_json::to_vec(self).unwrap_or_default());
    }
    pub fn record_run(&mut self, mode: &str) {
        *self.runs.entry(mode.to_string()).or_default() += 1;
    }
    pub fn record_replacement(&mut self, words: usize, app: &str, day: String) {
        self.replacements += 1;
        self.words_improved += words as u64;
        *self.daily.entry(day).or_default() += 1;
        if !app.is_empty() {
            *self.apps.entry(app.to_string()).or_default() += 1;
        }
        while self.daily.len() > 30 {
            let first = self.daily.keys().next().cloned().unwrap();
            self.daily.remove(&first);
        }
    }
}

/// Today's date as YYYY-MM-DD (UTC) without pulling in a date crate.
pub fn today() -> String {
    let secs = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
    civil_from_days((secs / 86_400) as i64)
}

/// Howard Hinnant's days-to-civil algorithm.
fn civil_from_days(z: i64) -> String {
    let z = z + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    format!("{:04}-{:02}-{:02}", if m <= 2 { y + 1 } else { y }, m, d)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn dates() {
        assert_eq!(civil_from_days(0), "1970-01-01");
        assert_eq!(civil_from_days(20_797), "2026-12-10");
    }
    #[test]
    fn keeps_30_days() {
        let mut s = Stats::default();
        for i in 0..40 {
            s.record_replacement(3, "Slack", civil_from_days(20_000 + i));
        }
        assert_eq!(s.daily.len(), 30);
        assert_eq!(s.replacements, 40);
        assert_eq!(s.words_improved, 120);
        assert_eq!(s.apps["Slack"], 40);
    }
}
