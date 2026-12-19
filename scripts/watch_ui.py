"""监听面板资源，通过本地调试通道刷新本次启动的隔离 WebView。"""
import argparse
from contextlib import contextmanager, ExitStack
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import time

from dev import ROOT, SSH, Windows, output, run, wait_for

FILES = ("index.html", "main.js", "panel.css", "style.css", "theme.css")


@contextmanager
def mac_preview():
    run("cargo", "build", "--locked", "-p", "baton-gui", "-p", "baton-cli")
    binaries = Path(os.getenv("CARGO_TARGET_DIR", "target")).resolve() / "debug"
    if Path("/tmp/io_github_rossettaylm_deskbaton_panel_lab_si.sock").exists():
        raise RuntimeError("已有 Mac 测试面板在运行")
    with tempfile.TemporaryDirectory() as tmp:
        env = dict(os.environ, HOME=tmp, TMPDIR=tmp + "/")
        active = Path(tmp) / "Library/Application Support/DeskBaton/lab/active"
        panel = subprocess.Popen([binaries / "deskbaton-gui", "--lab", "--watch-ui"],
                                 env=env, start_new_session=True)
        path = binaries / f"watch-{panel.pid}.json"

        def debug(*args):
            return json.loads(output(binaries / "deskbaton-cli", "debug", "--lab",
                                     *args, env=env, timeout=12))

        def refresh(data):
            if panel.poll() is not None:
                raise RuntimeError("Mac 预览已退出")
            path.write_bytes(data)
            return debug("reload", str(panel.pid))

        try:
            wait_for(lambda: active.exists() or panel.poll() is not None, 15, "Mac 预览启动超时")
            if panel.poll() is not None or debug("status")["pid"] != panel.pid:
                raise RuntimeError("Mac 预览实例不匹配")
            debug("show")
            yield refresh
        finally:
            path.unlink(missing_ok=True)
            if panel.poll() is None:
                panel.terminate()
                panel.wait(timeout=12)


@contextmanager
def win_preview():
    host = Windows().host
    reply = json.loads(output("scripts/windows-dev.sh", "watch"))
    pid, slot = int(reply["pid"]), reply["slot"]
    if slot not in ("A", "B") or pid <= 0:
        raise RuntimeError("Windows 预览实例不匹配")
    directory = f"DeskBatonDev/slots/{slot}"

    def refresh(data):
        with tempfile.NamedTemporaryFile() as file:
            file.write(data)
            file.flush()
            run("scp", "-q", *SSH, file.name, f"{host}:{directory}/watch-{pid}.json", timeout=10)
        cmd = f"DeskBatonDev\\slots\\{slot}\\deskbaton-cli.exe debug --lab reload {pid}"
        return json.loads(output("ssh", *SSH, host, cmd, timeout=12))

    try:
        yield refresh
    finally:
        run("ssh", *SSH, host, r"powershell.exe -NoProfile -NonInteractive -File "
            rf"DeskBatonDev\windows-dev.ps1 -Action stop-watch -WatchId {pid}", timeout=25)


def read_ui(root):
    files = {}
    for name in FILES:
        path = root / name
        if path.is_symlink() or not path.is_file():
            raise ValueError(f"热更新只接受普通文件 {name}")
        files[name] = path.read_text(encoding="utf-8")
    return json.dumps(files, ensure_ascii=False).encode()


def watch(scope, root):
    with ExitStack() as stack:
        panels = {}
        if scope in ("mac", "all"):
            panels["mac"] = stack.enter_context(mac_preview())
        if scope in ("win", "all"):
            panels["win"] = stack.enter_context(win_preview())
        pool = stack.enter_context(ThreadPoolExecutor(max_workers=2))
        previous = None
        print("正在预览，按 Ctrl+C 退出本次测试面板", flush=True)
        while True:
            time.sleep(0.15)
            try:
                data = read_ui(root)
            except (OSError, ValueError):
                continue
            if data == previous:
                continue
            previous = data
            start = time.monotonic()
            jobs = {key: pool.submit(refresh, data) for key, refresh in panels.items()}
            for name, job in jobs.items():
                try:
                    result = job.result()
                    mode = "CSS" if result["css"] else "WebView"
                    print(f'{name}  PID {result["pid"]}  {mode} #{result["revision"]} 已生效，'
                          f'{time.monotonic() - start:.2f} 秒', flush=True)
                except (subprocess.SubprocessError, ValueError, OSError) as exc:
                    print(f"{name} 更新失败，下次保存重试，{exc}", file=sys.stderr)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scope", choices=["mac", "win", "all"], default="mac", nargs="?")
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    try:
        watch(parser.parse_args().scope, ROOT / "crates/baton-gui/ui")
    except KeyboardInterrupt:
        print("预览已结束")
    except (RuntimeError, OSError, subprocess.SubprocessError, ValueError) as error:
        sys.exit(str(error))
