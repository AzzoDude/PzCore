//! One-time installation of the agent into the game's launch configuration.
//!
//! The launch config (`ProjectZomboid64.json`) is read by the Steam launcher,
//! so patching it makes the agent run for Steam launches too. A direct launch
//! through `PzCore.exe` passes the same agent explicitly. The original config
//! is kept as `<config>.pzcore.bak` and can be restored with [`uninstall`].

use crate::game::GameInstall;
use serde_json::Value;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

const AGENT_NAME: &str = "pz-agent.jar";
const CONFIG_NAME: &str = "ProjectZomboid64.json";
const AGENT_FLAG: &str = "-javaagent:";
const AGENT_MARKER: &str = "pz-agent.jar";
const BACKUP_SUFFIX: &str = ".pzcore.bak";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct InstallReport {
    pub agent: PathBuf,
    pub config: PathBuf,
    pub backup: Option<PathBuf>,
    pub changed: bool,
}

/// Copies the agent into `<zomboid home>\PzCore` and adds it to the launch
/// config. Idempotent: a second run with the same agent changes nothing.
pub fn install(game: &GameInstall, agent_source: &Path, zomboid_home: &Path) -> io::Result<InstallReport> {
    let home = zomboid_home.join("PzCore");
    fs::create_dir_all(home.join("mods"))?;
    let agent = home.join(AGENT_NAME);
    fs::copy(agent_source, &agent)?;

    let config = game.dir().join(CONFIG_NAME);
    let mut value = read(&config)?;
    let flag = format!("{AGENT_FLAG}{}", agent.display());

    let args = value
        .get_mut("vmArgs")
        .and_then(Value::as_array_mut)
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "launch config has no vmArgs array"))?;
    let existing: Vec<&str> = args
        .iter()
        .filter_map(Value::as_str)
        .filter(|text| text.starts_with(AGENT_FLAG) && text.ends_with(AGENT_MARKER))
        .collect();
    let changed = !(existing.len() == 1 && existing[0] == flag);
    if changed {
        args.retain(|arg| {
            !arg.as_str()
                .is_some_and(|text| text.starts_with(AGENT_FLAG) && text.ends_with(AGENT_MARKER))
        });
        args.push(Value::String(flag));
    }

    let backup = if changed {
        Some(backup(&config)?)
    } else {
        None
    };
    if changed {
        write(&config, &value)?;
    }

    Ok(InstallReport {
        agent,
        config,
        backup,
        changed,
    })
}

/// Restores the launch config from the backup, if one exists.
pub fn uninstall(game: &GameInstall) -> io::Result<bool> {
    let config = game.dir().join(CONFIG_NAME);
    let backup = backup_path(&config);
    if !backup.is_file() {
        return Ok(false);
    }
    fs::copy(&backup, &config)?;
    fs::remove_file(&backup)?;
    Ok(true)
}

fn backup(config: &Path) -> io::Result<PathBuf> {
    let backup = backup_path(config);
    if !backup.exists() {
        fs::copy(config, &backup)?;
    }
    Ok(backup)
}

fn backup_path(config: &Path) -> PathBuf {
    let name = config.file_name().unwrap_or_default().to_string_lossy();
    config.with_file_name(format!("{name}{BACKUP_SUFFIX}"))
}

fn read(path: &Path) -> io::Result<Value> {
    let text = fs::read_to_string(path)?;
    serde_json::from_str(&text).map_err(|error| io::Error::new(io::ErrorKind::InvalidData, error))
}

fn write(path: &Path, value: &Value) -> io::Result<()> {
    let text = serde_json::to_string_pretty(value)
        .map_err(|error| io::Error::new(io::ErrorKind::InvalidData, error))?;
    fs::write(path, text)
}

#[cfg(test)]
mod tests {
    use super::{install, uninstall};
    use crate::game::GameInstall;
    use serde_json::Value;
    use std::fs;
    use std::path::{Path, PathBuf};

    const CONFIG: &str = r#"{
        "mainClass": "zombie/gameStates/MainScreenState",
        "classpath": [".", "projectzomboid.jar"],
        "vmArgs": ["-Djava.awt.headless=true", "-Xmx3072m"]
    }"#;

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(name: &str) -> Self {
            let path = std::env::temp_dir().join(format!("pzcore-install-{name}-{}", std::process::id()));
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

    fn game(temp: &Path) -> GameInstall {
        fs::write(temp.join("projectzomboid.jar"), []).unwrap();
        fs::write(temp.join("ProjectZomboid64.json"), CONFIG).unwrap();
        GameInstall::at(temp).unwrap()
    }

    fn agent_source(temp: &Path) -> PathBuf {
        let agent = temp.join("source-agent.jar");
        fs::write(&agent, b"agent").unwrap();
        agent
    }

    fn vm_args(config: &Path) -> Vec<String> {
        let value: Value = serde_json::from_str(&fs::read_to_string(config).unwrap()).unwrap();
        value["vmArgs"]
            .as_array()
            .unwrap()
            .iter()
            .map(|value| value.as_str().unwrap().to_string())
            .collect()
    }

    #[test]
    fn installs_agent_and_patches_config() {
        let temp = TempDir::new("install");
        let game = game(temp.path());
        let source = agent_source(temp.path());
        let home = temp.path().join("Zomboid");

        let report = install(&game, &source, &home).unwrap();

        assert!(report.changed);
        assert!(report.agent.is_file());
        assert!(home.join("PzCore").join("mods").is_dir());
        assert!(report.backup.unwrap().is_file());
        let args = vm_args(&game.dir().join("ProjectZomboid64.json"));
        assert_eq!(args.len(), 3);
        assert_eq!(args[0], "-Djava.awt.headless=true");
        assert!(args[2].starts_with("-javaagent:"));
        assert!(args[2].ends_with("pz-agent.jar"));
    }

    #[test]
    fn install_is_idempotent() {
        let temp = TempDir::new("idempotent");
        let game = game(temp.path());
        let source = agent_source(temp.path());
        let home = temp.path().join("Zomboid");
        install(&game, &source, &home).unwrap();

        let second = install(&game, &source, &home).unwrap();

        assert!(!second.changed);
        assert_eq!(vm_args(&game.dir().join("ProjectZomboid64.json")).len(), 3);
    }

    #[test]
    fn replaces_agent_from_another_path() {
        let temp = TempDir::new("replace");
        let game = game(temp.path());
        let source = agent_source(temp.path());
        let home = temp.path().join("Zomboid");
        install(&game, &source, &home).unwrap();

        let config = game.dir().join("ProjectZomboid64.json");
        let mut value: Value = serde_json::from_str(&fs::read_to_string(&config).unwrap()).unwrap();
        value["vmArgs"]
            .as_array_mut()
            .unwrap()
            .push(Value::String("-javaagent:C:\\other\\pz-agent.jar".into()));
        fs::write(&config, value.to_string()).unwrap();

        install(&game, &source, &home).unwrap();

        let agents = vm_args(&config)
            .into_iter()
            .filter(|arg| arg.starts_with("-javaagent:"))
            .count();
        assert_eq!(agents, 1);
    }

    #[test]
    fn uninstall_restores_backup() {
        let temp = TempDir::new("uninstall");
        let game = game(temp.path());
        let source = agent_source(temp.path());
        let home = temp.path().join("Zomboid");
        install(&game, &source, &home).unwrap();

        assert!(uninstall(&game).unwrap());
        let restored: Value =
            serde_json::from_str(&fs::read_to_string(game.dir().join("ProjectZomboid64.json")).unwrap()).unwrap();
        let original: Value = serde_json::from_str(CONFIG).unwrap();
        assert_eq!(restored, original);
        assert!(!uninstall(&game).unwrap());
    }

    #[test]
    fn rejects_config_without_vm_args() {
        let temp = TempDir::new("no-vmargs");
        fs::write(temp.path().join("projectzomboid.jar"), []).unwrap();
        fs::write(
            temp.path().join("ProjectZomboid64.json"),
            r#"{"mainClass": "zombie/gameStates/MainScreenState"}"#,
        )
        .unwrap();
        let game = GameInstall::at(temp.path()).unwrap();

        let error = install(&game, &agent_source(temp.path()), &temp.path().join("Zomboid")).unwrap_err();

        assert_eq!(error.kind(), std::io::ErrorKind::InvalidData);
    }
}
