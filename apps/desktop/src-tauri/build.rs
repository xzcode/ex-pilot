fn main() {
    println!("cargo:rerun-if-env-changed=EXECVORI_BUILD_REVISION");
    let revision = std::env::var("EXECVORI_BUILD_REVISION").unwrap_or_else(|_| "unknown".into());
    assert!(revision == "unknown" || (revision.len() == 40
        && revision.bytes().all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))),
        "EXECVORI_BUILD_REVISION must be an actual Git SHA or unknown");
    println!("cargo:rustc-env=EXECVORI_BUILD_REVISION={revision}");
    tauri_build::try_build(tauri_build::Attributes::new().app_manifest(
        tauri_build::AppManifest::new().commands(&["pick_workspace_folder", "pick_agent_executable"])
    )).expect("desktop build configuration")
}
