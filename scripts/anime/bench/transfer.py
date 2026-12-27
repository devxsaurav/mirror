"""Run test-only variants against a private copy of the real Rust engine."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[3]
with tempfile.TemporaryDirectory() as tmp:
    dst = Path(tmp)
    manifest = (root / "Cargo.toml").read_text()
    (dst / "Cargo.toml").write_text(manifest[:manifest.index("members =")] +
        'members = ["crates/mirror-core"]\n' + manifest[manifest.index("resolver ="):])
    shutil.copy(root / "Cargo.lock", dst)
    shutil.copytree(root / "crates/mirror-core", dst / "crates/mirror-core")
    (dst / "android-app").symlink_to(root / "android-app")
    src = dst / "crates/mirror-core/src/downloader"
    engine = src / "engine.rs"
    code = engine.read_text()
    marker = "let limit = pacer.target();"
    assert code.count(marker) == 1
    engine.write_text(code.replace(marker, "let limit = crate::downloader::tests_transfer::RANGES.load(Ordering::Relaxed);"))
    anime = src / "anime.rs"
    code = anime.read_text()
    start = code.index("    let (result, ready) = {")
    end = code.index("    match result {", start)
    production = code[start:end].strip().removeprefix("let (result, ready) = ").removesuffix(";")
    anime.write_text(code[:start] + """
    let (result, ready) = if crate::downloader::tests_transfer::OVERLAP.load(std::sync::atomic::Ordering::Relaxed) """ + production + """ else {
        let result = download_hls(mgr, plan, opts, rec_task, slot, ctrl_rx).await;
        (result, None)
    };
""" + code[end:])
    with (src / "tests_transfer.rs").open("a") as out:
        out.write(Path(__file__).with_name("transfer.rs").read_text())
    subprocess.run(["cargo", "test", "--offline", "-p", "mirror-core", "bench_anime_transfer",
                    "--", "--ignored", "--nocapture", "--test-threads=1"],
                   cwd=dst, env={**os.environ, "CARGO_TARGET_DIR": str(root / "target")}, check=True)
