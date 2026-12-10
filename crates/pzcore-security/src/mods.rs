//! Inventory of Project Zomboid mods and a static risk classification per mod.
//!
//! A mod is any directory containing `mod.info`; its jars are everything under
//! that directory. Jars are inspected through their central directory only:
//! signature files (`META-INF/*.SF`) and native payloads are recorded, nothing
//! is decompressed or executed.

use std::collections::BTreeSet;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

const MOD_INFO: &str = "mod.info";
const MAX_JAR_BYTES: u64 = 64 << 20;
const MAX_JAR_ENTRIES: usize = 4096;
const NATIVE_SUFFIXES: [&str; 6] = [".dll", ".exe", ".so", ".dylib", ".node", ".sys"];

/// Static risk of a mod, from the jars only.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub enum Risk {
    Low,
    Medium,
    High,
}

/// Whether a jar carries JAR signature files. Verification is not done here.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Signature {
    Unsigned,
    Signed,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Jar {
    pub path: PathBuf,
    pub size: u64,
    pub entries: usize,
    pub signature: Signature,
    pub native_entries: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Mod {
    pub root: PathBuf,
    pub name: String,
    pub jars: Vec<Jar>,
}

impl Mod {
    /// High when a jar ships native code or cannot be inspected within the
    /// limits; medium when a jar is unsigned; low otherwise.
    pub fn risk(&self) -> Risk {
        let uninspectable = self
            .jars
            .iter()
            .any(|jar| jar.size > MAX_JAR_BYTES || jar.entries > MAX_JAR_ENTRIES);
        if uninspectable || self.jars.iter().any(|jar| !jar.native_entries.is_empty()) {
            return Risk::High;
        }
        if self.jars.iter().any(|jar| jar.signature == Signature::Unsigned) {
            return Risk::Medium;
        }
        Risk::Low
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Mods {
    mods: Vec<Mod>,
}

impl Mods {
    pub fn scan(root: &Path) -> io::Result<Self> {
        Self::scan_many(std::slice::from_ref(&root.to_path_buf()))
    }

    pub fn scan_many(roots: &[PathBuf]) -> io::Result<Self> {
        let mut mods = Vec::new();
        let mut seen = BTreeSet::new();
        for root in roots {
            collect(root, &mut mods, &mut seen)?;
        }
        Ok(Self { mods })
    }

    pub fn entries(&self) -> &[Mod] {
        &self.mods
    }

    pub fn at_risk(&self, minimum: Risk) -> impl Iterator<Item = &Mod> {
        self.mods.iter().filter(move |entry| entry.risk() >= minimum)
    }
}

fn collect(root: &Path, mods: &mut Vec<Mod>, seen: &mut BTreeSet<PathBuf>) -> io::Result<()> {
    if !root.is_dir() {
        return Ok(());
    }
    if root.join(MOD_INFO).is_file() {
        let canonical = root.canonicalize().unwrap_or_else(|_| root.to_path_buf());
        if seen.insert(canonical.clone()) {
            mods.push(Mod {
                name: mod_name(&canonical.join(MOD_INFO)).unwrap_or_else(|| folder_name(&canonical)),
                jars: jars(&canonical)?,
                root: canonical,
            });
        }
        return Ok(());
    }
    for entry in fs::read_dir(root)? {
        let entry = entry?;
        if entry.file_type()?.is_dir() {
            collect(&entry.path(), mods, seen)?;
        }
    }
    Ok(())
}

fn folder_name(path: &Path) -> String {
    path.file_name()
        .map(|name| name.to_string_lossy().into_owned())
        .unwrap_or_else(|| path.display().to_string())
}

fn mod_name(file: &Path) -> Option<String> {
    let text = fs::read_to_string(file).ok()?;
    for line in text.lines() {
        let line = line.trim();
        if line.len() > 5 && line[..5].eq_ignore_ascii_case("name=") {
            let value = line[5..].trim();
            if !value.is_empty() {
                return Some(value.to_string());
            }
        }
    }
    None
}

fn jars(root: &Path) -> io::Result<Vec<Jar>> {
    let mut paths = Vec::new();
    collect_jars(root, &mut paths)?;
    paths.sort();
    let mut result = Vec::new();
    for path in paths {
        match inspect(&path) {
            Ok(jar) => result.push(jar),
            Err(error) => {
                eprintln!("warning: cannot inspect {}: {error}", path.display());
            }
        }
    }
    Ok(result)
}

fn collect_jars(directory: &Path, paths: &mut Vec<PathBuf>) -> io::Result<()> {
    for entry in fs::read_dir(directory)? {
        let entry = entry?;
        let path = entry.path();
        if entry.file_type()?.is_dir() {
            collect_jars(&path, paths)?;
        } else if path
            .extension()
            .is_some_and(|extension| extension.eq_ignore_ascii_case("jar"))
        {
            paths.push(path);
        }
    }
    Ok(())
}

fn inspect(path: &Path) -> io::Result<Jar> {
    let size = fs::metadata(path)?.len();
    if size > MAX_JAR_BYTES {
        return Ok(Jar {
            path: path.to_path_buf(),
            size,
            entries: 0,
            signature: Signature::Unsigned,
            native_entries: Vec::new(),
        });
    }

    let file = fs::File::open(path)?;
    let mut archive = zip::ZipArchive::new(file)
        .map_err(|error| io::Error::new(io::ErrorKind::InvalidData, error))?;
    let entries = archive.len();
    let mut signature = Signature::Unsigned;
    let mut native_entries = Vec::new();
    for index in 0..entries.min(MAX_JAR_ENTRIES) {
        let entry = archive
            .by_index(index)
            .map_err(|error| io::Error::new(io::ErrorKind::InvalidData, error))?;
        let name = entry.name().to_string();
        if name.starts_with("META-INF/") && name.ends_with(".SF") {
            signature = Signature::Signed;
        }
        if is_native(&name) {
            native_entries.push(name);
        }
    }
    native_entries.sort();

    Ok(Jar {
        path: path.to_path_buf(),
        size,
        entries,
        signature,
        native_entries,
    })
}

fn is_native(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    NATIVE_SUFFIXES.iter().any(|suffix| lower.ends_with(suffix))
}

#[cfg(test)]
mod tests {
    use super::{Mods, Risk, Signature};
    use std::fs;
    use std::io::Write;
    use std::path::{Path, PathBuf};

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(name: &str) -> Self {
            let path = std::env::temp_dir().join(format!("pzcore-mods-{name}-{}", std::process::id()));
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

    fn write_jar(path: &Path, entries: &[&str]) {
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        let mut writer = zip::ZipWriter::new(fs::File::create(path).unwrap());
        let options = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
        for name in entries {
            writer.start_file(*name, options).unwrap();
            writer.write_all(b"test").unwrap();
        }
        writer.finish().unwrap();
    }

    #[test]
    fn classifies_mods_by_their_jars() {
        let temp = TempDir::new("classify");
        let mods = temp.path().join("mods");

        let alpha = mods.join("Alpha").join("42");
        fs::create_dir_all(&alpha).unwrap();
        fs::write(alpha.join("mod.info"), "name=Alpha Mod\n").unwrap();
        write_jar(
            &alpha.join("media/java/client.jar"),
            &["META-INF/TEST.SF", "com/example/Hook.class"],
        );

        let beta = mods.join("Beta").join("42");
        fs::create_dir_all(&beta).unwrap();
        fs::write(beta.join("mod.info"), "id=Beta\n").unwrap();
        write_jar(&beta.join("media/java/native.jar"), &["windows/x64/payload.dll"]);

        let inventory = Mods::scan(&mods).unwrap();
        let entries = inventory.entries();

        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0].name, "Alpha Mod");
        assert_eq!(entries[0].risk(), Risk::Low);
        assert_eq!(entries[0].jars[0].signature, Signature::Signed);
        assert_eq!(entries[1].name, "42");
        assert_eq!(entries[1].risk(), Risk::High);
        assert_eq!(entries[1].jars[0].native_entries, vec!["windows/x64/payload.dll"]);
    }

    #[test]
    fn unsigned_jar_is_medium() {
        let temp = TempDir::new("unsigned");
        let root = temp.path().join("mod");
        fs::create_dir_all(&root).unwrap();
        fs::write(root.join("mod.info"), "name=Unsigned\n").unwrap();
        write_jar(&root.join("media/java/a.jar"), &["com/example/Hook.class"]);

        let inventory = Mods::scan(temp.path()).unwrap();

        assert_eq!(inventory.entries()[0].risk(), Risk::Medium);
    }

    #[test]
    fn deduplicates_roots() {
        let temp = TempDir::new("dedupe");
        let root = temp.path().join("mod");
        fs::create_dir_all(&root).unwrap();
        fs::write(root.join("mod.info"), "name=Once\n").unwrap();
        write_jar(&root.join("media/java/a.jar"), &["META-INF/TEST.SF"]);

        let roots = vec![temp.path().to_path_buf(), temp.path().to_path_buf()];
        let inventory = Mods::scan_many(&roots).unwrap();

        assert_eq!(inventory.entries().len(), 1);
    }

    #[test]
    fn oversized_jar_is_high_risk() {
        let temp = TempDir::new("oversize");
        let root = temp.path().join("mod");
        fs::create_dir_all(root.join("media/java")).unwrap();
        fs::write(root.join("mod.info"), "name=Huge\n").unwrap();
        let jar = root.join("media/java/huge.jar");
        let file = fs::File::create(&jar).unwrap();
        file.set_len((64 << 20) + 1).unwrap();
        drop(file);

        let inventory = Mods::scan(temp.path()).unwrap();

        assert_eq!(inventory.entries()[0].risk(), Risk::High);
    }

    #[test]
    fn empty_directory_has_no_mods() {
        let temp = TempDir::new("empty");

        assert!(Mods::scan(temp.path()).unwrap().entries().is_empty());
        assert!(Mods::scan(&temp.path().join("missing")).unwrap().entries().is_empty());
    }
}
