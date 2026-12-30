fn main() {
    println!("cargo:rerun-if-changed=assets/icon.ico");
    println!("cargo:rerun-if-changed=assets/app.rc");
    #[cfg(target_os = "windows")]
    embed_windows_icon();
}

#[cfg(target_os = "windows")]
fn embed_windows_icon() {
    use std::path::{Path, PathBuf};
    use std::process::Command;

    let manifest_dir = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap());
    let assets = manifest_dir.join("assets");
    let out_dir = PathBuf::from(std::env::var("OUT_DIR").unwrap());
    let res_path = out_dir.join("app_icon.res");

    let mut candidates: Vec<PathBuf> = Vec::new();
    if let Ok(rc) = std::env::var("RC") {
        if !rc.trim().is_empty() {
            candidates.push(PathBuf::from(rc));
        }
    }
    candidates.push(PathBuf::from("rc.exe"));
    for var in ["ProgramFiles(x86)", "ProgramFiles"] {
        if let Ok(base) = std::env::var(var) {
            let kits = Path::new(&base).join("Windows Kits").join("10").join("bin");
            if let Ok(entries) = std::fs::read_dir(&kits) {
                let mut versions: Vec<PathBuf> = entries
                    .filter_map(|e| e.ok().map(|e| e.path()))
                    .filter(|p| p.is_dir())
                    .collect();
                versions.sort();
                versions.reverse();
                for version in versions {
                    let rc = version.join("x64").join("rc.exe");
                    if rc.is_file() {
                        candidates.push(rc);
                    }
                }
            }
        }
    }

    let rc = candidates.into_iter().find(|candidate| {
        if candidate.components().count() > 1 {
            candidate.is_file()
        } else {
            Command::new(candidate)
                .arg("/?")
                .stdout(std::process::Stdio::null())
                .stderr(std::process::Stdio::null())
                .status()
                .is_ok()
        }
    });
    let Some(rc) = rc else {
        println!("cargo:warning=rc.exe not found; Windows executable icon was not embedded");
        return;
    };

    let status = Command::new(&rc)
        .current_dir(&assets)
        .arg("/nologo")
        .arg("/fo")
        .arg(&res_path)
        .arg("app.rc")
        .status();
    match status {
        Ok(status) if status.success() && res_path.is_file() => {
            println!("cargo:rustc-link-arg-bins={}", res_path.display());
        }
        Ok(status) => {
            println!(
                "cargo:warning=rc.exe failed with {status}; Windows executable icon was not embedded"
            );
        }
        Err(error) => {
            println!(
                "cargo:warning=failed to run rc.exe ({error}); Windows executable icon was not embedded"
            );
        }
    }
}
