#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod backend;
mod package;

use backend::Backend;
use std::sync::{
    atomic::{AtomicBool, AtomicI32, Ordering},
    Arc, Mutex,
};
use std::thread;
use std::time::Duration;
use tauri::{Manager, RunEvent, WebviewUrl, WebviewWindowBuilder};

#[derive(Default)]
struct State {
    backend: Mutex<Option<Backend>>,
    origin: Mutex<Option<String>>,
    closing: AtomicBool,
    smoke_started: AtomicBool,
    smoke_finished: AtomicBool,
    exit_code: AtomicI32,
}

fn local_navigation(url: &tauri::Url, origin: &Option<String>) -> bool {
    if let Some(origin) = origin {
        url.origin().ascii_serialization() == *origin
            && url.username().is_empty()
            && url.password().is_none()
    } else {
        url.scheme() == "tauri" && url.host_str() == Some("localhost")
            || url.scheme() == "http" && url.host_str() == Some("tauri.localhost")
    }
}

fn message(app: &tauri::AppHandle, text: &str) {
    if let Some(window) = app.get_webview_window("main") {
        let encoded = serde_json::to_string(text).expect("text serialization");
        let _ = window.eval(&format!(
            "document.body.replaceChildren(Object.assign(document.createElement('main'), {{textContent: {encoded}}}));"
        ));
        let _ = window.set_title("EX Pilot — Local service");
    }
}

fn stop_for_exit(handle: &tauri::AppHandle, state: &Arc<State>) {
    if state.closing.swap(true, Ordering::AcqRel) {
        return;
    }
    let state = state.clone();
    let handle = handle.clone();
    thread::spawn(move || {
        let outcome = state
            .backend
            .lock()
            .unwrap()
            .as_mut()
            .map(|backend| backend.shutdown(Duration::from_secs(30)))
            .unwrap_or(Ok(()));
        match outcome {
            Ok(()) => {
                state.backend.lock().unwrap().take();
                handle.exit(state.exit_code.load(Ordering::Acquire));
            }
            Err(error) => {
                state.closing.store(false, Ordering::Release);
                message(&handle, &error);
            }
        }
    });
}

fn main() {
    let arguments: Vec<String> = std::env::args().skip(1).collect();
    let smoke = arguments == ["--smoke-test"];
    let ui_smoke = arguments == ["--ui-smoke-test"];
    if !arguments.is_empty() && !smoke && !ui_smoke {
        eprintln!("EX Pilot desktop accepts no URLs, server paths or arbitrary service arguments.");
        std::process::exit(2);
    }
    let context = tauri::generate_context!();
    if smoke {
        let resources = tauri::utils::platform::resource_dir(
            context.package_info(),
            &tauri::utils::Env::default(),
        )
        .expect("Cannot locate desktop resources")
        .join("resources");
        if let Err(error) = bundle_smoke(&resources) {
            eprintln!("{error}");
            std::process::exit(1);
        }
        return;
    }
    let state = Arc::new(State::default());
    if ui_smoke {
        // Early closure or startup failure cannot count as a successful UI gate.
        state.exit_code.store(1, Ordering::Release);
    }
    let setup_state = state.clone();
    let finish_state = state.clone();
    let app = tauri::Builder::default()
        .setup(move |app| {
            let resources = app.path().resource_dir()?.join("resources");
            let data = if ui_smoke {
                std::env::temp_dir().join(format!("execvori-desktop-smoke-{}", std::process::id()))
            } else {
                app.path().app_data_dir()?
            };
            let navigation_state = setup_state.clone();
            let loaded_state = setup_state.clone();
            let title_state = setup_state.clone();
            let smoke_script = native_smoke_script(&data.to_string_lossy());
            let window = WebviewWindowBuilder::new(app, "main", WebviewUrl::App("index.html".into()));
            // Keep the native drag surface and traffic lights. Overlay would require a
            // JavaScript drag capability for the local HTTP page; appearance grants no IPC.
            #[cfg(target_os = "macos")]
            let window = window
                .title_bar_style(tauri::TitleBarStyle::Transparent)
                .hidden_title(true)
                .initialization_script(r#"
                    if (window === window.top) {
                        const markNativePlatform = () => document.documentElement?.setAttribute('data-native-platform', 'macos');
                        markNativePlatform();
                        document.addEventListener('DOMContentLoaded', markNativePlatform, { once: true });
                    }
                "#);
            window
                .title("EX Pilot")
                .inner_size(1280.0, 850.0)
                .min_inner_size(820.0, 580.0)
                .data_directory(data.join("webview"))
                .devtools(cfg!(debug_assertions))
                .on_navigation(move |url| local_navigation(url, &navigation_state.origin.lock().unwrap()))
                .on_new_window(|_, _| tauri::webview::NewWindowResponse::Deny)
                .on_download(|_, _| false)
                .on_document_title_changed(move |window, title| {
                    if ui_smoke && (title == "EXECVORI_UI_SMOKE_PASS" || title == "EXECVORI_UI_SMOKE_FAIL") {
                        let passed = title == "EXECVORI_UI_SMOKE_PASS";
                        title_state.exit_code.store(if passed { 0 } else { 1 }, Ordering::Release);
                        title_state.smoke_finished.store(true, Ordering::Release);
                        println!("{{\"nativeWebview\":\"{}\",\"checks\":[\"browser-token\",\"same-origin-mutations\",\"stub-run\",\"terminal-sse\"]}}", if passed { "passed" } else { "failed" });
                        window.app_handle().exit(if passed { 0 } else { 1 });
                    }
                })
                .on_page_load(move |window, payload| {
                    if ui_smoke && payload.event() == tauri::webview::PageLoadEvent::Finished
                        && loaded_state.origin.lock().unwrap().as_deref() == Some(&payload.url().origin().ascii_serialization())
                        && !loaded_state.smoke_started.swap(true, Ordering::AcqRel) {
                        if window.eval(&smoke_script).is_err() {
                            loaded_state.exit_code.store(1, Ordering::Release);
                            loaded_state.smoke_finished.store(true, Ordering::Release);
                            window.app_handle().exit(1);
                        }
                    }
                })
                .build()?;
            if ui_smoke {
                let timeout_state = setup_state.clone();
                let timeout_handle = app.handle().clone();
                thread::spawn(move || {
                    thread::sleep(Duration::from_secs(90));
                    if !timeout_state.smoke_finished.load(Ordering::Acquire) {
                        timeout_state.exit_code.store(1, Ordering::Release);
                        eprintln!("Native WebView acceptance did not complete before its deadline");
                        timeout_handle.exit(1);
                    }
                });
            }
            let handle = app.handle().clone();
            let state = setup_state.clone();
            thread::spawn(move || {
                match Backend::start(&resources, &data) {
                    Ok(mut backend) => {
                        let origin = backend.origin();
                        let mut active = state.backend.lock().unwrap();
                        if state.closing.load(Ordering::Acquire) {
                            drop(active);
                            match backend.shutdown(Duration::from_secs(30)) {
                                Ok(()) => handle.exit(state.exit_code.load(Ordering::Acquire)),
                                Err(error) => {
                                    *state.backend.lock().unwrap() = Some(backend);
                                    state.closing.store(false, Ordering::Release);
                                    message(&handle, &error);
                                }
                            }
                            return;
                        }
                        *active = Some(backend);
                        drop(active);
                        *state.origin.lock().unwrap() = Some(origin.clone());
                        if let Some(window) = handle.get_webview_window("main") {
                            if let Err(error) = window.navigate(format!("{origin}/").parse().unwrap()) {
                                message(&handle, &format!("Cannot open the local console: {error}"));
                            }
                        }
                        loop {
                            thread::sleep(Duration::from_secs(1));
                            if state.closing.load(Ordering::Acquire) { return; }
                            let mut active = state.backend.lock().unwrap();
                            if !active.as_mut().is_some_and(|backend| backend.is_running().unwrap_or(false)) {
                                message(&handle, "The local service stopped. Close and reopen EX Pilot to recover retained history. Interrupted workspace guards require reconciliation.");
                                return;
                            }
                        }
                    }
                    Err(error) => {
                        message(&handle, &error);
                        if ui_smoke {
                            state.exit_code.store(1, Ordering::Release);
                            state.smoke_finished.store(true, Ordering::Release);
                            handle.exit(1);
                        }
                    }
                }
            });
            Ok(())
        })
        .build(context)
        .expect("Cannot initialize EX Pilot desktop");
    app.run(move |handle, event| {
        match event {
            RunEvent::WindowEvent {
                label,
                event: tauri::WindowEvent::CloseRequested { api, .. },
                ..
            } if label == "main" => {
                // Keep the actual window alive so a slow/uncertain shutdown remains visible.
                api.prevent_close();
                stop_for_exit(handle, &state);
            }
            RunEvent::ExitRequested { api, .. } if state.backend.lock().unwrap().is_some() => {
                api.prevent_exit();
                stop_for_exit(handle, &state);
            }
            _ => {}
        }
    });
    if ui_smoke {
        let _ = std::fs::remove_dir_all(
            std::env::temp_dir().join(format!("execvori-desktop-smoke-{}", std::process::id())),
        );
    }
    let exit_code = finish_state.exit_code.load(Ordering::Acquire);
    if exit_code != 0 {
        std::process::exit(exit_code);
    }
}

fn bundle_smoke(resources: &std::path::Path) -> Result<(), String> {
    let stamp = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_err(|e| e.to_string())?
        .as_nanos();
    let data = std::env::temp_dir().join(format!(
        "execvori desktop 数据-{}-{stamp}",
        std::process::id()
    ));
    // Atomically claim a new disposable directory; never follow an existing test path.
    std::fs::create_dir(&data).map_err(|e| e.to_string())?;
    eprintln!("Desktop package smoke: start bundled server");
    eprintln!(
        "Desktop package smoke: resource directory {}",
        resources.display()
    );
    let mut backend = Backend::start(resources, &data)?;
    let first_port = backend.port;
    eprintln!("Desktop package smoke: read bundled Web console");
    let check = backend.smoke_check();
    eprintln!("Desktop package smoke: stop first server");
    backend.shutdown(Duration::from_secs(30))?;
    check?;
    eprintln!("Desktop package smoke: reopen the saved origin");
    let mut reopened = Backend::start(resources, &data)?;
    let stable_origin = reopened.port == first_port;
    eprintln!("Desktop package smoke: read reopened Web console");
    let check = reopened.smoke_check();
    eprintln!("Desktop package smoke: stop reopened server");
    reopened.shutdown(Duration::from_secs(30))?;
    if !stable_origin {
        return Err("The desktop origin changed on restart".into());
    }
    check?;
    eprintln!("Desktop package smoke: remove disposable data");
    std::fs::remove_dir_all(data).map_err(|e| e.to_string())?;
    println!("{{\"desktopBundle\":\"passed\",\"loopback\":true,\"bundledJava\":true,\"gracefulStop\":true,\"stableOriginOnRestart\":true}}");
    Ok(())
}

fn native_smoke_script(workspace: &str) -> String {
    // Only injected for the explicit developer smoke flag, into the exact owned loopback page.
    // Native IPC remains unavailable, and the browser must supply its own Origin/Fetch Metadata.
    r#"(async () => {
      const workspace = __WORKSPACE__;
      try {
        const capability = await fetch('/api/v1/browser/session', {headers: {'X-Execvori-Browser':'1'}});
        if (!capability.ok) throw new Error('Browser capability rejected: ' + capability.status);
        const {token} = await capability.json();
        const request = async (path, body) => {
          const response = await fetch('/api/v1' + path, {
            method: body ? 'POST' : 'GET',
            headers: body ? {'Content-Type':'application/json','X-Execvori-Browser':'1','X-Execvori-Token':token} : {},
            body: body ? JSON.stringify(body) : undefined
          });
          if (!response.ok) throw new Error(path + ': ' + response.status);
          return response.json();
        };
        const project = await request('/projects', {name:'Native WebView acceptance',workspace});
        const session = await request('/sessions', {projectId:project.id,runtimeId:'stub'});
        let run = await request('/runs', {sessionId:session.id,prompt:'Native browser capability and SSE acceptance',scenario:'normal'});
        const deadline = Date.now() + 15000;
        while (run.run.state !== 'SUCCEEDED' && Date.now() < deadline) {
          await new Promise(resolve => setTimeout(resolve,100));
          run = await request('/runs/' + run.run.id);
        }
        if (run.run.state !== 'SUCCEEDED') throw new Error('Stub did not succeed');
        const stream = await fetch('/api/v1/runs/' + run.run.id + '/events/stream');
        if (!stream.ok || !(stream.headers.get('Content-Type') || '').includes('text/event-stream')) throw new Error('SSE unavailable');
        const replay = await stream.text();
        if (!replay.includes('SUCCEEDED') || !replay.includes('id:')) throw new Error('SSE replay incomplete');
        document.title = 'EXECVORI_UI_SMOKE_PASS';
      } catch (error) {
        document.body.replaceChildren(Object.assign(document.createElement('pre'), {textContent:String(error)}));
        document.title = 'EXECVORI_UI_SMOKE_FAIL';
      }
    })();"#.replace("__WORKSPACE__", &serde_json::to_string(workspace).expect("workspace serialization"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn native_navigation_is_limited_to_the_owned_origin() {
        let origin = Some("http://127.0.0.1:41001".into());
        assert!(local_navigation(
            &"http://127.0.0.1:41001/#session".parse().unwrap(),
            &origin
        ));
        for url in [
            "http://127.0.0.1:41002/",
            "https://127.0.0.1:41001/",
            "https://example.org/",
            "file:///etc/passwd",
            "http://user@127.0.0.1:41001/",
            "http://localhost:41001/",
        ] {
            assert!(!local_navigation(&url.parse().unwrap(), &origin), "{url}");
        }
        assert!(local_navigation(
            &"tauri://localhost/index.html".parse().unwrap(),
            &None
        ));
        assert!(!local_navigation(
            &"http://127.0.0.1:41001/".parse().unwrap(),
            &None
        ));
    }
}
