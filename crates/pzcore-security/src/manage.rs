//! User-initiated actions on mod jars.
//!
//! Disabling renames a jar to `<name>.disabled`, which every scanner in this
//! workspace ignores because it only matches `.jar`. Quarantine moves a jar out
//! of the mods tree entirely, onto a collision-free name.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};

pub const DISABLED_SUFFIX: &str = ".disabled";

/// Whether a path is a disabled jar (`*.jar.disabled`).
pub fn is_disabled(path: &Path) -> bool {
    path.file_name()
        .map(|name| name.to_string_lossy().ends_with(DISABLED_SUFFIX))
        .unwrap_or(false)
}

/// Renames a jar to its disabled name. Already-disabled paths are returned as is.
pub fn disable(jar: &Path) -> io::Result<PathBuf> {
    require_file(jar)?;
    if is_disabled(jar) {
        return Ok(jar.to_path_buf());
    }
    let target = disabled_path(jar)?;
    if target.exists() {
        return Err(io::Error::new(
            io::ErrorKind::AlreadyExists,
            format!("{} already exists", target.display()),
        ));
    }
    fs::rename(jar, &target)?;
    Ok(target)
}

/// Renames a disabled jar back to its enabled name.
pub fn enable(disabled: &Path) -> io::Result<PathBuf> {
    require_file(disabled)?;
    if !is_disabled(disabled) {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            format!("{} is not disabled", disabled.display()),
        ));
    }
    let name = disabled.file_name().unwrap().to_string_lossy();
    let target = disabled.with_file_name(name.trim_end_matches(DISABLED_SUFFIX));
    if target.exists() {
        return Err(io::Error::new(
            io::ErrorKind::AlreadyExists,
            format!("{} already exists", target.display()),
        ));
    }
    fs::rename(disabled, &target)?;
    Ok(target)
}

/// Moves a jar into the quarantine directory, never overwriting an existing file.
pub fn quarantine(jar: &Path, quarantine: &Path) -> io::Result<PathBuf> {
    require_file(jar)?;
    fs::create_dir_all(quarantine)?;
    let name = jar.file_name().ok_or_else(|| {
        io::Error::new(io::ErrorKind::InvalidInput, format!("{} has no file name", jar.display()))
    })?;
    let target = unique(quarantine, name);
    fs::rename(jar, &target)?;
    Ok(target)
}

fn disabled_path(jar: &Path) -> io::Result<PathBuf> {
    let name = jar.file_name().ok_or_else(|| {
        io::Error::new(io::ErrorKind::InvalidInput, format!("{} has no file name", jar.display()))
    })?;
    Ok(jar.with_file_name(format!("{}{DISABLED_SUFFIX}", name.to_string_lossy())))
}

fn unique(directory: &Path, name: &std::ffi::OsStr) -> PathBuf {
    let candidate = directory.join(name);
    if !candidate.exists() {
        return candidate;
    }
    let base = Path::new(name);
    for index in 1.. {
        let candidate = directory.join(format!(
            "{}-{index}{}",
            base.file_stem().unwrap_or_default().to_string_lossy(),
            base.extension()
                .map(|extension| format!(".{}", extension.to_string_lossy()))
                .unwrap_or_default()
        ));
        if !candidate.exists() {
            return candidate;
        }
    }
    unreachable!()
}

fn require_file(path: &Path) -> io::Result<()> {
    if path.is_file() {
        Ok(())
    } else {
        Err(io::Error::new(
            io::ErrorKind::NotFound,
            format!("{} does not exist", path.display()),
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::{disable, enable, is_disabled, quarantine};
    use std::fs;
    use std::path::{Path, PathBuf};

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(name: &str) -> Self {
            let path = std::env::temp_dir().join(format!("pzcore-manage-{name}-{}", std::process::id()));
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
    fn disable_and_enable_round_trip() {
        let temp = TempDir::new("round-trip");
        let path = jar(temp.path(), "client.jar");

        let disabled = disable(&path).unwrap();

        assert_eq!(disabled, temp.path().join("client.jar.disabled"));
        assert!(is_disabled(&disabled));
        assert!(!path.exists());

        let enabled = enable(&disabled).unwrap();

        assert_eq!(enabled, path);
        assert!(path.exists());
        assert!(!disabled.exists());
    }

    #[test]
    fn disable_is_idempotent() {
        let temp = TempDir::new("idempotent");
        let path = jar(temp.path(), "client.jar");

        let disabled = disable(&path).unwrap();
        let again = disable(&disabled).unwrap();

        assert_eq!(again, disabled);
    }

    #[test]
    fn enable_requires_disabled_name() {
        let temp = TempDir::new("enable-requires");
        let path = jar(temp.path(), "client.jar");

        let error = enable(&path).unwrap_err();

        assert_eq!(error.kind(), std::io::ErrorKind::InvalidInput);
    }

    #[test]
    fn enable_refuses_to_overwrite() {
        let temp = TempDir::new("enable-overwrite");
        let path = jar(temp.path(), "client.jar");
        let disabled = disable(&path).unwrap();
        fs::write(&path, b"new").unwrap();

        let error = enable(&disabled).unwrap_err();

        assert_eq!(error.kind(), std::io::ErrorKind::AlreadyExists);
    }

    #[test]
    fn quarantine_moves_to_unique_names() {
        let temp = TempDir::new("quarantine");
        let quarantine_dir = temp.path().join("quarantine");
        let first = jar(temp.path(), "suspicious.jar");

        let moved = quarantine(&first, &quarantine_dir).unwrap();

        assert_eq!(moved, quarantine_dir.join("suspicious.jar"));
        assert!(moved.exists());

        let second = jar(temp.path(), "suspicious.jar");
        let moved_again = quarantine(&second, &quarantine_dir).unwrap();

        assert_eq!(moved_again, quarantine_dir.join("suspicious-1.jar"));
        assert!(moved_again.exists());
    }

    #[test]
    fn missing_files_are_reported() {
        let temp = TempDir::new("missing");
        let missing = temp.path().join("nope.jar");

        assert_eq!(disable(&missing).unwrap_err().kind(), std::io::ErrorKind::NotFound);
        assert_eq!(
            enable(&missing).unwrap_err().kind(),
            std::io::ErrorKind::NotFound
        );
        assert_eq!(
            quarantine(&missing, &temp.path().join("q")).unwrap_err().kind(),
            std::io::ErrorKind::NotFound
        );
    }
}
