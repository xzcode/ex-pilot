use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::collections::HashSet;
use std::fs::{self, File};
use std::io::Read;
use std::path::{Component, Path};

const MAX_MANIFEST: u64 = 4 * 1024 * 1024;
const MAX_FILE: u64 = 1024 * 1024 * 1024;
const MAX_TOTAL: u64 = 8 * MAX_FILE;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Manifest {
    format_version: u32,
    product: String,
    version: String,
    build_revision: String,
    jdk: String,
    os: String,
    arch: String,
    files: Vec<Entry>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Entry {
    path: String,
    size: u64,
    sha256: String,
}

/// Detect incomplete, mixed-version or corrupted installations before executing bundled Java.
/// The inventory is unsigned: this is not publisher authentication or protection from the host owner.
pub fn verify(resources: &Path) -> Result<(), String> {
    let base = resources.canonicalize().map_err(|_| "Cannot locate the application resources")?;
    let manifest_path = base.join("manifest.json");
    let info = fs::symlink_metadata(&manifest_path).map_err(|_| "The package inventory is missing")?;
    if !info.is_file() || info.len() > MAX_MANIFEST {
        return Err("The package inventory must be a bounded regular file".into());
    }
    let mut bytes = Vec::new();
    File::open(&manifest_path)
        .map_err(|_| "Cannot open the package inventory")?
        .take(MAX_MANIFEST + 1)
        .read_to_end(&mut bytes)
        .map_err(|_| "Cannot read the package inventory")?;
    if bytes.len() as u64 > MAX_MANIFEST {
        return Err("The package inventory exceeds its size limit".into());
    }
    let manifest: Manifest = serde_json::from_slice(&bytes)
        .map_err(|_| "The package inventory has an unsupported format")?;
    if manifest.format_version != 1 || manifest.product != "Execvori EX"
        || manifest.version != env!("CARGO_PKG_VERSION")
        || manifest.os != std::env::consts::OS || manifest.arch != std::env::consts::ARCH
        || manifest.build_revision != env!("EXECVORI_BUILD_REVISION")
        || !(manifest.jdk == "21" || manifest.jdk.starts_with("21."))
        || !(manifest.build_revision == "unknown"
            || (manifest.build_revision.len() == 40
                && manifest.build_revision.bytes().all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))))
    {
        return Err("The desktop shell and bundled service/runtime belong to different or unsupported packages. Reinstall one complete package.".into());
    }
    if manifest.files.is_empty() || manifest.files.len() > 10_000 {
        return Err("The package inventory has an invalid file count".into());
    }
    let mut names = HashSet::new();
    let mut total = 0u64;
    for entry in &manifest.files {
        let relative = Path::new(&entry.path);
        if entry.path.is_empty() || entry.path.len() > 1024 || entry.path.contains('\\') || entry.path.contains(':')
            || relative.components().any(|part| !matches!(part, Component::Normal(_)))
            || entry.path.split('/').any(|part| part.is_empty() || part == "." || part == "..")
            || !names.insert(entry.path.to_lowercase())
            || entry.size > MAX_FILE || entry.sha256.len() != 64
            || !entry.sha256.bytes().all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
        {
            return Err("The package inventory contains an unsafe, repeated or malformed file entry".into());
        }
        total = total.checked_add(entry.size).ok_or("The package inventory size is invalid")?;
        if total > MAX_TOTAL {
            return Err("The package inventory exceeds its total size limit".into());
        }
        let path = base.join(relative).canonicalize()
            .map_err(|_| format!("A bundled file is missing: {}", entry.path))?;
        if !path.starts_with(&base) {
            return Err("A bundled file resolves outside this installation".into());
        }
        let info = fs::metadata(&path).map_err(|_| "Cannot inspect a bundled file")?;
        if !info.is_file() || info.len() != entry.size {
            return Err(format!("A bundled file has changed size: {}", entry.path));
        }
        let mut file = File::open(&path).map_err(|_| "Cannot read a bundled file")?.take(entry.size + 1);
        let mut hasher = Sha256::new();
        let mut buffer = [0u8; 64 * 1024];
        let mut count = 0u64;
        loop {
            let read = file.read(&mut buffer).map_err(|_| "Cannot hash a bundled file")?;
            if read == 0 { break; }
            count += read as u64;
            hasher.update(&buffer[..read]);
        }
        let actual = hasher.finalize().iter().map(|byte| format!("{byte:02x}")).collect::<String>();
        if count != entry.size || actual != entry.sha256 {
            return Err(format!("A bundled file failed its checksum: {}. Reinstall one complete package.", entry.path));
        }
    }
    let java = if cfg!(windows) { "runtime/bin/java.exe" } else { "runtime/bin/java" };
    for required in [java, "runtime/lib/modules", "runtime/release", "cli/execvori-cli.jar", "server/execvori-server.jar"] {
        if !names.contains(required) {
            return Err("The package inventory omits a required runtime/service file".into());
        }
    }
    let mut actual = HashSet::new();
    inventory(&base, &base, 0, &mut 0usize, &mut actual)?;
    if names != actual {
        return Err("The package contains missing or unlisted files. Reinstall one complete package.".into());
    }
    Ok(())
}

fn inventory(base: &Path, directory: &Path, depth: usize, visited: &mut usize,
             names: &mut HashSet<String>) -> Result<(), String> {
    if depth > 64 { return Err("The package directory layout exceeds its limit".into()); }
    for entry in fs::read_dir(directory).map_err(|_| "Cannot inspect the package directory")? {
        let entry = entry.map_err(|_| "Cannot inspect a package entry")?;
        *visited += 1;
        if *visited > 20_000 { return Err("The package directory inventory exceeds its limit".into()); }
        let path = entry.path();
        let kind = entry.file_type().map_err(|_| "Cannot inspect the package file type")?;
        if kind.is_dir() {
            inventory(base, &path, depth + 1, visited, names)?;
        } else if kind.is_file() || (kind.is_symlink() && path.is_file()) {
            let relative = path.strip_prefix(base).map_err(|_| "Invalid package file scope")?
                .to_str().ok_or("Package file names must be valid Unicode")?.replace('\\', "/");
            if relative != "manifest.json" && !names.insert(relative.to_lowercase()) {
                return Err("The package has ambiguous file names".into());
            }
        } else {
            return Err("The package contains an unsupported file or directory link".into());
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};
    use std::sync::atomic::{AtomicU64, Ordering};

    static NEXT: AtomicU64 = AtomicU64::new(0);

    struct Package { root: std::path::PathBuf, manifest: Value }

    impl Package {
        fn new() -> Self {
            let root = std::env::temp_dir().join(format!("execvori-package-{}-{}", std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed)));
            fs::create_dir(&root).unwrap();
            let java = if cfg!(windows) { "runtime/bin/java.exe" } else { "runtime/bin/java" };
            let mut entries = Vec::new();
            for name in [java, "runtime/lib/modules", "runtime/release", "cli/execvori-cli.jar", "server/execvori-server.jar"] {
                let path = root.join(name);
                fs::create_dir_all(path.parent().unwrap()).unwrap();
                let data = format!("fixture {name}");
                fs::write(path, &data).unwrap();
                let digest = Sha256::digest(data.as_bytes()).iter().map(|byte| format!("{byte:02x}")).collect::<String>();
                entries.push(json!({"path": name, "size": data.len(), "sha256": digest}));
            }
            let manifest = json!({"formatVersion": 1, "product": "Execvori EX", "version": env!("CARGO_PKG_VERSION"),
                "buildRevision": env!("EXECVORI_BUILD_REVISION"), "jdk": "21.0.1", "os": std::env::consts::OS,
                "arch": std::env::consts::ARCH, "files": entries});
            let package = Self { root, manifest };
            package.save();
            package
        }
        fn save(&self) { fs::write(self.root.join("manifest.json"), serde_json::to_vec(&self.manifest).unwrap()).unwrap(); }
    }

    impl Drop for Package { fn drop(&mut self) { let _ = fs::remove_dir_all(&self.root); } }

    #[test]
    fn valid_inventory_accepts_one_complete_matching_package() {
        let package = Package::new();
        verify(&package.root).unwrap();
    }

    #[test]
    fn corruption_is_rejected_even_when_the_file_size_is_unchanged() {
        let package = Package::new();
        let path = package.root.join("server/execvori-server.jar");
        let mut bytes = fs::read(&path).unwrap(); bytes[0] ^= 1; fs::write(path, bytes).unwrap();
        assert!(verify(&package.root).unwrap_err().contains("checksum"));
    }

    #[test]
    fn wrong_version_architecture_and_missing_runtime_are_rejected() {
        for (field, value) in [("version", "0.0.0"), ("arch", "unsupported"), ("jdk", "17.0.1"),
                               ("buildRevision", "0000000000000000000000000000000000000000")] {
            let mut package = Package::new(); package.manifest[field] = json!(value); package.save();
            assert!(verify(&package.root).is_err());
        }
        let mut package = Package::new(); package.manifest["files"].as_array_mut().unwrap().pop(); package.save();
        assert!(verify(&package.root).unwrap_err().contains("omits"));
    }

    #[test]
    fn extra_runtime_files_and_omitted_inventory_entries_are_rejected() {
        let package = Package::new();
        fs::write(package.root.join("runtime/lib/extra-library"), b"unlisted").unwrap();
        assert!(verify(&package.root).unwrap_err().contains("unlisted"));
        let mut package = Package::new();
        let path = package.root.join("runtime/legal.txt");
        fs::write(path, b"not in inventory").unwrap();
        package.manifest["files"].as_array_mut().unwrap().push(json!({
            "path": "runtime/absent-file", "size": 0, "sha256": "0".repeat(64)
        }));
        package.save();
        assert!(verify(&package.root).is_err());
    }

    #[test]
    fn traversal_duplicate_and_unbounded_entries_are_rejected() {
        for path in ["../outside", "/outside", "runtime/../outside", "runtime//outside", "C:/outside", "runtime\\outside"] {
            let mut package = Package::new(); package.manifest["files"][0]["path"] = json!(path); package.save();
            assert!(verify(&package.root).is_err());
        }
        let mut package = Package::new();
        let duplicate = package.manifest["files"][0].clone();
        package.manifest["files"].as_array_mut().unwrap().push(duplicate); package.save();
        assert!(verify(&package.root).is_err());
        let mut package = Package::new(); package.manifest["files"][0]["size"] = json!(MAX_FILE + 1); package.save();
        assert!(verify(&package.root).is_err());
    }

    #[cfg(unix)]
    #[test]
    fn link_outside_the_bundle_is_rejected() {
        let package = Package::new();
        let other = Package::new();
        let entry = package.root.join("runtime/lib/modules");
        fs::remove_file(&entry).unwrap();
        std::os::unix::fs::symlink(other.root.join("runtime/lib/modules"), &entry).unwrap();
        assert!(verify(&package.root).unwrap_err().contains("outside"));
    }
}
