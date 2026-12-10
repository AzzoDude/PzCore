//! Locating a Project Zomboid install and turning its launcher config into a
//! ready-to-run Java command.

use serde::Deserialize;
use std::env;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::process::Command;

const GAME_JAR: &str = "projectzomboid.jar";
const LAUNCHER_CONFIG: &str = "ProjectZomboid64.json";
const AGENT_FLAG: &str = "-javaagent:";

/// A directory that looks like a Project Zomboid install.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GameInstall {
    dir: PathBuf,
}

/// The parts of `ProjectZomboid64.json` needed to launch the game.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LaunchConfig {
    pub main_class: String,
    #[serde(default)]
    pub classpath: Vec<String>,
    #[serde(default)]
    pub vm_args: Vec<String>,
}

impl GameInstall {
    /// Finds an install: explicit directory, then `PZ_GAME_DIR`, then the
    /// default Steam locations. A registry lookup is not done here; callers
    /// that have one can pass the resolved directory explicitly.
    pub fn find(override_dir: Option<&Path>) -> Option<Self> {
        if let Some(dir) = override_dir {
            return Self::at(dir);
        }
        if let Some(dir) = env::var_os("PZ_GAME_DIR") {
            if let Some(game) = Self::at(Path::new(&dir)) {
                return Some(game);
            }
        }
        for variable in ["ProgramFiles(x86)", "ProgramFiles"] {
            let Some(root) = env::var_os(variable) else {
                continue;
            };
            let candidate = Path::new(&root)
                .join("Steam")
                .join("steamapps")
                .join("common")
                .join("ProjectZomboid");
            if let Some(game) = Self::at(&candidate) {
                return Some(game);
            }
        }
        None
    }

    pub fn at(dir: &Path) -> Option<Self> {
        if is_game_dir(dir) {
            Some(Self {
                dir: dir.to_path_buf(),
            })
        } else {
            None
        }
    }

    pub fn dir(&self) -> &Path {
        &self.dir
    }

    pub fn launch_config(&self) -> io::Result<LaunchConfig> {
        LaunchConfig::read(&self.dir.join(LAUNCHER_CONFIG))
    }

    /// Builds the Java command for this install, optionally attaching the agent.
    /// The game is launched through its bundled `jre64`, directly from Java, so
    /// no launcher process sits in between.
    pub fn command(&self, agent: Option<&Path>) -> io::Result<Command> {
        let config = self.launch_config()?;
        let java = self
            .dir
            .join("jre64")
            .join("bin")
            .join(if cfg!(windows) { "java.exe" } else { "java" });
        let mut command = Command::new(java);
        command.current_dir(&self.dir);
        command.args(&config.vm_args);
        if let Some(agent) = agent {
            let flag = format!("{AGENT_FLAG}{}", agent.display());
            if !config.vm_args.iter().any(|arg| arg == &flag) {
                command.arg(flag);
            }
        }
        command.arg("-cp").arg(classpath(&config.classpath));
        command.arg(config.main_class.replace('/', "."));
        Ok(command)
    }
}

impl LaunchConfig {
    pub fn read(path: &Path) -> io::Result<Self> {
        let text = fs::read_to_string(path)?;
        Self::parse(&text).map_err(|error| io::Error::new(io::ErrorKind::InvalidData, error))
    }

    pub fn parse(text: &str) -> Result<Self, serde_json::Error> {
        serde_json::from_str(text)
    }
}

/// A directory is an install when both the game jar and the launcher config exist.
pub fn is_game_dir(dir: &Path) -> bool {
    dir.join(GAME_JAR).is_file() && dir.join(LAUNCHER_CONFIG).is_file()
}

fn classpath(entries: &[String]) -> String {
    let separator = if cfg!(windows) { ";" } else { ":" };
    entries.join(separator)
}

#[cfg(test)]
mod tests {
    use super::{GameInstall, LaunchConfig, classpath, is_game_dir};
    use std::fs;
    use std::path::{Path, PathBuf};

    const CONFIG: &str = r#"{
        "mainClass": "zombie/gameStates/MainScreenState",
        "classpath": [".", "projectzomboid.jar"],
        "vmArgs": ["-Djava.awt.headless=true", "-Djava.library.path=win64/;."],
        "windows": {
            "10.0.17134": {
                "vmArgs": ["-XX:+UseZGC"]
            }
        }
    }"#;

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(name: &str) -> Self {
            let path = std::env::temp_dir().join(format!("pzcore-{name}-{}", std::process::id()));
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

    #[test]
    fn parses_launcher_config() {
        let config = LaunchConfig::parse(CONFIG).unwrap();

        assert_eq!(config.main_class, "zombie/gameStates/MainScreenState");
        assert_eq!(config.classpath, vec![".", "projectzomboid.jar"]);
        assert_eq!(config.vm_args, vec!["-Djava.awt.headless=true", "-Djava.library.path=win64/;."]);
    }

    #[test]
    fn rejects_missing_main_class() {
        assert!(LaunchConfig::parse(r#"{"classpath": []}"#).is_err());
    }

    #[test]
    fn detects_game_directory() {
        let temp = TempDir::new("game");
        assert!(!is_game_dir(temp.path()));

        fs::write(temp.path().join("projectzomboid.jar"), []).unwrap();
        assert!(!is_game_dir(temp.path()));

        fs::write(temp.path().join("ProjectZomboid64.json"), CONFIG).unwrap();
        assert!(is_game_dir(temp.path()));
        assert!(GameInstall::at(temp.path()).is_some());
    }

    #[test]
    fn builds_java_command_with_agent() {
        let temp = TempDir::new("command");
        fs::write(temp.path().join("projectzomboid.jar"), []).unwrap();
        fs::write(temp.path().join("ProjectZomboid64.json"), CONFIG).unwrap();
        let game = GameInstall::at(temp.path()).unwrap();
        let agent = temp.path().join("pz-agent.jar");

        let command = game.command(Some(&agent)).unwrap();
        let args: Vec<String> = command
            .get_args()
            .map(|arg| arg.to_string_lossy().into_owned())
            .collect();

        assert!(command.get_program().to_string_lossy().ends_with("java.exe")
            || command.get_program().to_string_lossy().ends_with("java"));
        assert_eq!(command.get_current_dir(), Some(temp.path()));
        assert_eq!(args[0], "-Djava.awt.headless=true");
        assert!(args.contains(&format!("-javaagent:{}", agent.display())));
        assert_eq!(args[args.len() - 2], classpath(&[".", "projectzomboid.jar"].map(str::to_string)));
        assert_eq!(args[args.len() - 1], "zombie.gameStates.MainScreenState");
    }

    #[test]
    fn does_not_duplicate_agent_flag() {
        let temp = TempDir::new("duplicate");
        fs::write(temp.path().join("projectzomboid.jar"), []).unwrap();
        let agent = temp.path().join("pz-agent.jar");
        let config = serde_json::json!({
            "mainClass": "zombie/gameStates/MainScreenState",
            "vmArgs": [format!("-javaagent:{}", agent.display())]
        })
        .to_string();
        fs::write(temp.path().join("ProjectZomboid64.json"), config).unwrap();
        let game = GameInstall::at(temp.path()).unwrap();

        let command = game.command(Some(&agent)).unwrap();
        let count = command
            .get_args()
            .filter(|arg| arg.to_string_lossy().starts_with("-javaagent:"))
            .count();

        assert_eq!(count, 1);
    }

    #[test]
    fn classpath_uses_platform_separator() {
        let joined = classpath(&["a".to_string(), "b".to_string()]);

        assert_eq!(joined, if cfg!(windows) { "a;b" } else { "a:b" });
    }
}
