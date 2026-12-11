//! Named mod profiles: a saved set of disabled jars plus a launch mode.
//!
//! A profile is stored as JSON under `<Zomboid home>\PzCore\profiles\<name>.json`.
//! Applying a profile synchronizes the mods tree to it: listed jars are
//! disabled, disabled jars not listed are enabled again.

use crate::manage;
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

pub const PROFILES_DIR: &str = "profiles";

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum LaunchMode {
    #[default]
    Normal,
    Hardened,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Profile {
    pub name: String,
    #[serde(default)]
    pub mode: LaunchMode,
    #[serde(default)]
    pub disabled: BTreeSet<String>,
}

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct Applied {
    pub disabled: usize,
    pub enabled: usize,
    pub failed: usize,
}

/// Directory holding profile files for a Zomboid home.
pub fn profiles_dir(zomboid_home: &Path) -> PathBuf {
    zomboid_home.join("PzCore").join(PROFILES_DIR)
}

impl Profile {
    pub fn new(name: impl Into<String>) -> Self {
        Self {
            name: name.into(),
            mode: LaunchMode::Normal,
            disabled: BTreeSet::new(),
        }
    }

    pub fn load(path: &Path) -> io::Result<Self> {
        let text = fs::read_to_string(path)?;
        serde_json::from_str(&text).map_err(|error| io::Error::new(io::ErrorKind::InvalidData, error))
    }

    pub fn save(&self, path: &Path) -> io::Result<()> {
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)?;
        }
        let text = serde_json::to_string_pretty(self)
            .map_err(|error| io::Error::new(io::ErrorKind::InvalidData, error))?;
        fs::write(path, text)
    }

    pub fn disable(&mut self, jar: &Path) {
        self.disabled.insert(key(jar));
    }

    pub fn enable(&mut self, jar: &Path) {
        self.disabled.remove(&key(jar));
    }

    pub fn is_disabled(&self, jar: &Path) -> bool {
        self.disabled.contains(&key(jar))
    }

    /// Makes the mods tree match this profile. Per-jar failures are counted, not fatal.
    pub fn apply(&self, mods_root: &Path) -> io::Result<Applied> {
        let mut files = Vec::new();
        collect(mods_root, &mut files)?;
        let mut applied = Applied::default();
        for path in files {
            let name = path.file_name().unwrap_or_default().to_string_lossy().into_owned();
            let is_disabled = name.ends_with(manage::DISABLED_SUFFIX);
            let is_jar = if is_disabled {
                name[..name.len() - manage::DISABLED_SUFFIX.len()]
                    .to_ascii_lowercase()
                    .ends_with(".jar")
            } else {
                name.to_ascii_lowercase().ends_with(".jar")
            };
            if !is_jar {
                continue;
            }

            let canonical = path.clone();
            let enabled_path = if is_disabled {
                canonical.with_file_name(
                    name[..name.len() - manage::DISABLED_SUFFIX.len()].to_string(),
                )
            } else {
                canonical
            };
            let wanted = !self.disabled.contains(&key(&enabled_path));

            let outcome = match (wanted, is_disabled) {
                (true, true) => manage::enable(&path).map(|_| applied.enabled += 1),
                (false, false) => manage::disable(&path).map(|_| applied.disabled += 1),
                _ => Ok(()),
            };
            if outcome.is_err() {
                applied.failed += 1;
            }
        }
        Ok(applied)
    }
}

fn key(jar: &Path) -> String {
    std::path::absolute(jar)
        .unwrap_or_else(|_| jar.to_path_buf())
        .to_string_lossy()
        .into_owned()
}

fn collect(directory: &Path, files: &mut Vec<PathBuf>) -> io::Result<()> {
    if !directory.is_dir() {
        return Ok(());
    }
    for entry in fs::read_dir(directory)? {
        let entry = entry?;
        let path = entry.path();
        if entry.file_type()?.is_dir() {
            collect(&path, files)?;
        } else {
            files.push(path);
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::{Applied, LaunchMode, Profile, profiles_dir};
    use crate::manage;
    use std::fs;
    use std::path::{Path, PathBuf};

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(name: &str) -> Self {
            let path = std::env::temp_dir().join(format!("pzcore-profile-{name}-{}", std::process::id()));
            let _ = fs::remove_dir_all(&path);
            fs::create_dir_all(&path).unwrap();
            Self(path)
        }

        fn path(&self) -> &Path {
            &self.0
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    fn jar(directory: &Path, name: &str) -> PathBuf {
        fs::create_dir_all(directory).unwrap();
        let path = directory.join(name);
        fs::write(&path, b"jar").unwrap();
        path
    }

    #[test]
    fn saves_and_loads() {
        let temp = TempDir::new("round-trip");
        let path = temp.path().join("default.json");
        let mut profile = Profile::new("Default");
        profile.mode = LaunchMode::Hardened;
        profile.disable(&jar(temp.path(), "a.jar"));

        profile.save(&path).unwrap();
        let loaded = Profile::load(&path).unwrap();

        assert_eq!(loaded, profile);
        assert_eq!(loaded.mode, LaunchMode::Hardened);
    }

    #[test]
    fn rejects_corrupt_file() {
        let temp = TempDir::new("corrupt");
        let path = temp.path().join("broken.json");
        fs::write(&path, "{ not json").unwrap();

        assert_eq!(Profile::load(&path).unwrap_err().kind(), std::io::ErrorKind::InvalidData);
    }

    #[test]
    fn apply_disables_and_enables() {
        let temp = TempDir::new("apply");
        let mods = temp.path().join("mods");
        let a = jar(&mods, "a.jar");
        let b = jar(&mods, "b.jar");
        let mut profile = Profile::new("P");
        profile.disable(&a);

        assert_eq!(
            profile.apply(&mods).unwrap(),
            Applied {
                disabled: 1,
                enabled: 0,
                failed: 0
            }
        );
        assert!(manage::is_disabled(&mods.join("a.jar.disabled")));
        assert!(b.exists());

        profile.enable(&a);
        assert_eq!(
            profile.apply(&mods).unwrap(),
            Applied {
                disabled: 0,
                enabled: 1,
                failed: 0
            }
        );
        assert!(a.exists());
    }

    #[test]
    fn apply_reenables_jars_not_in_profile() {
        let temp = TempDir::new("sync");
        let mods = temp.path().join("mods");
        let b = jar(&mods, "b.jar");
        manage::disable(&b).unwrap();
        let profile = Profile::new("Empty");

        assert_eq!(profile.apply(&mods).unwrap().enabled, 1);
        assert!(b.exists());
    }

    #[test]
    fn profiles_dir_is_under_zomboid() {
        assert_eq!(
            profiles_dir(Path::new(r"C:\Users\me\Zomboid")),
            Path::new(r"C:\Users\me\Zomboid\PzCore\profiles")
        );
    }
}
