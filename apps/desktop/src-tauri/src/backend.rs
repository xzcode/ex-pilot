use serde::Deserialize;
use std::ffi::OsString;
use std::fs::{self, OpenOptions};
use std::io::{BufReader, Read, Write};
use std::net::{Ipv4Addr, SocketAddrV4, TcpStream};
use std::path::Path;
use std::process::{Child, Command, Stdio};
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

const READY_PREFIX: &[u8] = b"EXECVORI_DESKTOP_READY=";

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Ready {
    port: u16,
    pid: u32,
}

pub struct Backend {
    child: Child,
    pub port: u16,
}

impl Backend {
    pub fn start(resources: &Path, data: &Path) -> Result<Self, String> {
        crate::package::verify(resources)?;
        fs::create_dir_all(data)
            .map_err(|e| format!("Cannot create the desktop data directory: {e}"))?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(data, fs::Permissions::from_mode(0o700))
                .map_err(|e| format!("Cannot protect the desktop data directory: {e}"))?;
        }
        let java = resources.join(if cfg!(windows) {
            "runtime/bin/java.exe"
        } else {
            "runtime/bin/java"
        });
        let jar = resources.join("server/execvori-server.jar");
        if !java.is_file() || !jar.is_file() {
            return Err(
                "The application bundle is incomplete. Reinstall a complete desktop package."
                    .into(),
            );
        }
        let database = data.join("execvori.db");
        let mut database_argument = OsString::from("--execvori.database.path=");
        database_argument.push(jvm_path(&database)?);
        let preferred = saved_port(data)?;
        let mut command = Command::new(jvm_path(&java)?);
        command
            .arg("-jar")
            .arg(jvm_path(&jar)?)
            .arg("--server.address=127.0.0.1")
            .arg(format!("--server.port={}", preferred.unwrap_or(0)))
            .arg("--execvori.desktop.enabled=true")
            .arg(database_argument)
            .arg("--spring.main.banner-mode=off")
            .arg("--logging.level.root=ERROR")
            .current_dir(jvm_path(data)?)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null());
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            command.creation_flags(0x08000000); // CREATE_NO_WINDOW, without a detached process.
        }
        let child = command
            .spawn()
            .map_err(|e| format!("Cannot start the bundled Java runtime: {e}"))?;
        let mut backend = Self { child, port: 0 };
        let output = backend
            .child
            .stdout
            .take()
            .ok_or("The local service has no readiness pipe")?;
        let (sender, receiver) = mpsc::sync_channel(1);
        let pid = backend.child.id();
        thread::spawn(move || {
            let mut line = Vec::with_capacity(512);
            let mut oversized = false;
            let mut published = false;
            // Drain every line, but retain at most 8 KiB. Runtime output is not a log artifact.
            for byte in BufReader::new(output).bytes() {
                let Ok(byte) = byte else { break };
                if byte == b'\n' {
                    if !published && !oversized {
                        if let Some(port) = ready_port(&line, pid) {
                            let _ = sender.send(port);
                            published = true;
                        }
                    }
                    line.clear();
                    oversized = false;
                } else if line.len() < 8192 {
                    line.push(byte);
                } else {
                    oversized = true;
                }
            }
        });
        match receiver.recv_timeout(Duration::from_secs(60)) {
            Ok(port) => {
                if preferred.is_some_and(|expected| expected != port) {
                    return Err("The local service changed its assigned desktop origin".into());
                }
                backend.port = port;
                if !backend.is_running()? {
                    return Err("The local service stopped during startup. Another window may already own its database.".into());
                }
                retain_port(data, port)?;
                Ok(backend)
            }
            Err(_) => {
                let _ = backend.shutdown(Duration::from_secs(5));
                Err("The local service could not start. Another process may own its database or saved loopback port, or the installation is incomplete.".into())
            }
        }
    }

    pub fn origin(&self) -> String {
        format!("http://127.0.0.1:{}", self.port)
    }

    pub fn is_running(&mut self) -> Result<bool, String> {
        self.child
            .try_wait()
            .map(|status| status.is_none())
            .map_err(|e| e.to_string())
    }

    pub fn shutdown(&mut self, timeout: Duration) -> Result<(), String> {
        // Closing only our pipe lets Spring shut down runtimes, preserve guards, and close SQLite.
        // Do not force-kill a provider or claim its uncertain cleanup succeeded.
        self.child.stdin.take();
        let deadline = Instant::now() + timeout;
        loop {
            if !self.is_running()? {
                return Ok(());
            }
            if Instant::now() >= deadline {
                return Err("The local service is still stopping. Wait, then close again. Interrupted workspace guards remain preserved.".into());
            }
            thread::sleep(Duration::from_millis(100));
        }
    }

    pub fn smoke_check(&self) -> Result<(), String> {
        let mut stream = TcpStream::connect_timeout(
            &SocketAddrV4::new(Ipv4Addr::LOCALHOST, self.port).into(),
            Duration::from_secs(5),
        )
        .map_err(|e| e.to_string())?;
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .map_err(|e| e.to_string())?;
        stream
            .write_all(
                format!(
                    "GET / HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n",
                    self.port
                )
                .as_bytes(),
            )
            .map_err(|e| e.to_string())?;
        let mut bytes = Vec::new();
        stream
            .take(1_048_576)
            .read_to_end(&mut bytes)
            .map_err(|e| e.to_string())?;
        let response = String::from_utf8_lossy(&bytes);
        if !response.starts_with("HTTP/1.1 200") || !response.contains("<div id=\"app\">") {
            return Err("The bundled server did not return the Vue console".into());
        }
        Ok(())
    }
}

fn jvm_path(path: &Path) -> Result<&Path, String> {
    #[cfg(windows)]
    {
        use std::os::windows::ffi::OsStrExt;
        use std::path::{Component, Prefix};
        // Windows HotSpot can crash in jimage startup when java.exe has a verbatim prefix.
        // Strip it only when the entire path retains exactly the same Windows semantics.
        let compatible = dunce::simplified(path);
        if compatible.is_absolute()
            && compatible.as_os_str().encode_wide().count() < 260
            && matches!(compatible.components().next(), Some(Component::Prefix(prefix))
                if matches!(prefix.kind(), Prefix::Disk(_)))
        {
            Ok(compatible)
        } else {
            Err("This Windows path is unsupported by the bundled Java runtime. Use a shorter local installation and application-data path without reserved names or device prefixes.".into())
        }
    }
    #[cfg(not(windows))]
    {
        Ok(path)
    }
}

fn saved_port(data: &Path) -> Result<Option<u16>, String> {
    let path = data.join("server.port");
    match fs::symlink_metadata(&path) {
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Ok(metadata) if metadata.is_file() && metadata.len() <= 8 => {
            let text = fs::read_to_string(path).map_err(|e| e.to_string())?;
            let port: u16 = text
                .trim()
                .parse()
                .map_err(|_| "Invalid saved desktop port")?;
            if port < 1024 {
                return Err("Invalid saved desktop port".into());
            }
            Ok(Some(port))
        }
        _ => Err("The saved desktop port is not a regular, bounded port file".into()),
    }
}

fn retain_port(data: &Path, port: u16) -> Result<(), String> {
    let mut options = OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    match options.open(data.join("server.port")) {
        Ok(mut file) => {
            writeln!(file, "{port}").map_err(|e| e.to_string())?;
            file.sync_all().map_err(|e| e.to_string())
        }
        Err(error) if error.kind() == std::io::ErrorKind::AlreadyExists => {
            if saved_port(data)? == Some(port) {
                Ok(())
            } else {
                Err("The desktop origin changed during startup".into())
            }
        }
        Err(error) => Err(format!("Cannot retain the desktop origin: {error}")),
    }
}

impl Drop for Backend {
    fn drop(&mut self) {
        self.child.stdin.take();
    }
}

fn ready_port(line: &[u8], pid: u32) -> Option<u16> {
    let ready: Ready = serde_json::from_slice(line.strip_prefix(READY_PREFIX)?).ok()?;
    (ready.pid == pid && ready.port > 0).then_some(ready.port)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(windows)]
    #[test]
    fn jvm_paths_preserve_spaces_unicode_and_complete_file_names() {
        for (original, expected) in [
            (
                r"\\?\C:\Execvori EX\开发者\resources\runtime\bin\java.exe",
                r"C:\Execvori EX\开发者\resources\runtime\bin\java.exe",
            ),
            (
                r"\\?\C:\Execvori EX\开发者\resources\server\execvori-server.jar",
                r"C:\Execvori EX\开发者\resources\server\execvori-server.jar",
            ),
            (
                r"\\?\C:\Users\开发者\AppData\Local\Execvori EX\execvori.db",
                r"C:\Users\开发者\AppData\Local\Execvori EX\execvori.db",
            ),
            (
                r"C:\Execvori EX\resources\runtime\bin\java.exe",
                r"C:\Execvori EX\resources\runtime\bin\java.exe",
            ),
        ] {
            assert_eq!(jvm_path(Path::new(original)).unwrap(), Path::new(expected));
        }
        // Windows counts UTF-16 units, not UTF-8 bytes, for the ordinary-path limit.
        let unicode = format!(r"C:\{}execvori.db", "开发目录\\".repeat(35));
        assert!(unicode.len() > 260);
        assert_eq!(jvm_path(Path::new(&unicode)).unwrap(), Path::new(&unicode));
    }

    #[cfg(windows)]
    #[test]
    fn unsupported_windows_jvm_paths_fail_before_launch_instead_of_changing_meaning() {
        for original in [
            r"\\?\UNC\server\share\runtime\bin\java.exe",
            r"\\.\C:\runtime\bin\java.exe",
            r"\\?\C:\Execvori.\runtime\bin\java.exe",
            r"\\?\C:\Execvori \runtime\bin\java.exe",
            r"\\?\C:\NUL\runtime\bin\java.exe",
            r"C:runtime\bin\java.exe",
            r"runtime\bin\java.exe",
        ] {
            assert!(jvm_path(Path::new(original)).is_err(), "{original}");
        }
        // Each component is ordinary; only the full Windows path exceeds the safe boundary.
        let long = format!(
            r"C:\{}runtime\bin\java.exe",
            "Execvori directory\\".repeat(16)
        );
        assert!(jvm_path(Path::new(&long)).is_err());
        assert!(jvm_path(Path::new(&format!(r"\\?\{long}"))).is_err());
    }

    #[test]
    fn readiness_must_belong_to_the_owned_process_and_an_ephemeral_local_port() {
        assert_eq!(
            ready_port(b"EXECVORI_DESKTOP_READY={\"port\":41001,\"pid\":51}", 51),
            Some(41001)
        );
        for line in [
            "EXECVORI_DESKTOP_READY={\"port\":0,\"pid\":51}",
            "EXECVORI_DESKTOP_READY={\"port\":41001,\"pid\":99}",
            "EXECVORI_DESKTOP_READY={\"port\":41001,\"pid\":51,\"url\":\"https://example.org\"}",
            "http://127.0.0.1:41001",
            "EXECVORI_DESKTOP_READY={\"port\":70000,\"pid\":51}",
        ] {
            assert_eq!(ready_port(line.as_bytes(), 51), None);
        }
    }

    #[test]
    fn saved_origin_is_stable_and_cannot_be_overwritten_by_another_instance() {
        let stamp = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let data =
            std::env::temp_dir().join(format!("execvori-port-{}-{stamp}", std::process::id()));
        fs::create_dir(&data).unwrap();
        assert_eq!(saved_port(&data).unwrap(), None);
        retain_port(&data, 41001).unwrap();
        assert_eq!(saved_port(&data).unwrap(), Some(41001));
        retain_port(&data, 41001).unwrap();
        assert!(retain_port(&data, 41002).is_err());
        fs::write(data.join("server.port"), "0").unwrap();
        assert!(saved_port(&data).is_err());
        fs::remove_dir_all(data).unwrap();
    }
}
