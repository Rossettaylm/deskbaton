"""在 Mac 上更新已安装的 DeskBaton，保留可恢复的程序快照。"""
import argparse
import ctypes
from concurrent.futures import ThreadPoolExecutor
import fcntl
import hashlib
import json
import os
from pathlib import Path
import plistlib
import re
import shutil
import signal
import subprocess
import sys
import tarfile
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
DATA = Path.home() / "Library/Application Support/DeskBaton/dev"
APP = Path("/Applications/DeskBaton.app")
GUI = "deskbaton-gui"
CLI = "deskbaton"
BINS = Path("Contents/MacOS")
SSH = ["-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=yes", "-o", "ConnectTimeout=8"]
REMOTE = "DeskBatonDev/daily"


def run(*args, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def output(*args, **kwargs):
    return run(*args, stdout=subprocess.PIPE, **kwargs).stdout.decode("utf-8-sig").strip()


def digest(path):
    sha = hashlib.sha256()
    with path.open("rb") as file:
        for block in iter(lambda: file.read(1024 * 1024), b""):
            sha.update(block)
    return sha.hexdigest()


def checked_id(value):
    if not re.fullmatch("[0-9a-f]{64}", value):
        raise ValueError("版本摘要无效")
    return value


def wait_for(check, seconds, message):
    deadline = time.monotonic() + seconds
    while not check():
        if time.monotonic() >= deadline:
            raise RuntimeError(message)
        time.sleep(0.3)


def snapshot(app):
    return hashlib.sha256("".join(digest(app / BINS / n) for n in (GUI, CLI)).encode()).hexdigest()


def verify(app):
    with (app / "Contents/Info.plist").open("rb") as file:
        info = plistlib.load(file)
    if (info["CFBundleIdentifier"] != "io.github.rossettaylm.deskbaton.panel"
            or info["CFBundleExecutable"] != GUI or app.is_symlink()
            or any(p.is_symlink() for p in app.rglob("*"))):
        raise RuntimeError("安装包标识或路径异常")
    run("bash", "scripts/check-sleep-helper.sh", app, stdout=subprocess.DEVNULL)


def mac_pid():
    exe = str(APP / BINS / GUI)
    ids = []
    for line in output("ps", "-U", str(os.getuid()), "-o", "pid=,comm=").splitlines():
        fields = line.strip().split(None, 1)
        if len(fields) == 2 and fields[1] == exe:
            pid = fields[0]
            ids.append(int(pid))
    if len(ids) > 1:
        raise RuntimeError("检测到多个日常面板")
    return ids[0] if ids else None


class Mac:
    name = "mac"

    def build(self):
        run("cargo", "build", "--locked", "-p", "baton-gui", "-p", "baton-agent")
        return Path(os.getenv("CARGO_TARGET_DIR", "target")) / "debug"

    def status(self):
        pid = mac_pid()
        if not pid:
            raise RuntimeError("Mac 日常面板未运行")
        peers = json.loads(output(APP / BINS / CLI, "devices", "--json", timeout=4))
        return dict(id=snapshot(APP), pid=pid, peers=peers)

    def saved(self, version):
        return DATA / checked_id(version) / "DeskBaton.app"

    def prepare(self, build, previous):
        verify(APP)
        current = self.status()
        backup = self.saved(current["id"])
        if not backup.exists():
            backup.parent.mkdir(exist_ok=True)
            with tempfile.TemporaryDirectory(dir=DATA) as tmp:
                copy = Path(tmp) / APP.name
                run("ditto", APP, copy)
                copy.rename(backup)
        verify(backup)
        if snapshot(backup) != current["id"]:
            raise RuntimeError("Mac 备份校验失败")
        if build:
            with tempfile.TemporaryDirectory(dir=DATA) as tmp:
                stage = Path(tmp) / APP.name
                run("ditto", APP, stage)
                for name in (GUI, CLI):
                    binary = stage / BINS / name
                    binary.unlink()
                    shutil.copy2(build / name, binary)
                run("sips", "-s", "format", "icns", ROOT / "crates/baton-gui/icons/icon.png",
                    "--out", stage / "Contents/Resources/DeskBaton.icns", stdout=subprocess.DEVNULL)
                run("codesign", "--force", "--options", "runtime", "--sign", "-", stage / BINS / CLI)
                run("codesign", "--force", "--options", "runtime", "--sign", "-", stage)
                verify(stage)
                target = snapshot(stage)
                dest = self.saved(target)
                if not dest.exists():
                    dest.parent.mkdir(exist_ok=True)
                    stage.rename(dest)
                    (dest.parent / ".dev-build").touch()
        else:
            target = previous
        verify(self.saved(target))
        if snapshot(self.saved(target)) != target:
            raise RuntimeError("Mac 目标校验失败")
        return current, target

    def prune(self, before, after):
        for marker in DATA.glob("*/.dev-build"):
            folder = marker.parent
            if folder.name in (before, after) or folder.is_symlink():
                continue
            if re.fullmatch("[0-9a-f]{64}", folder.name):
                bundle = folder / APP.name
                if bundle.is_dir() and not bundle.is_symlink() and snapshot(bundle) == folder.name:
                    shutil.rmtree(bundle)
                    marker.unlink()
                    folder.rmdir()

    def apply(self, expected, target):
        current = snapshot(APP)
        if current not in (expected, target):
            raise RuntimeError("Mac 安装已改变，停止覆盖")
        if current == target and mac_pid():
            return
        source = self.saved(target)
        verify(source)
        if snapshot(source) != target:
            raise RuntimeError("Mac 还原点已改变")
        with tempfile.TemporaryDirectory(dir=DATA) as tmp:
            stage = Path(tmp) / APP.name
            run("ditto", source, stage)
            verify(stage)
            if APP.stat().st_dev != stage.stat().st_dev:
                raise RuntimeError("Mac 安装和快照必须在同一卷")
            pid = mac_pid()
            if pid:
                os.kill(pid, signal.SIGTERM)
                wait_for(lambda: not mac_pid(), 12, "Mac 日常面板无法正常退出")
            # 同卷原子交换，保留已注册的 .app 根目录。
            swap = ctypes.CDLL(None, use_errno=True).renamex_np
            swap.argtypes = [ctypes.c_char_p, ctypes.c_char_p, ctypes.c_uint]
            rename_swap = 0x00000002
            if swap(os.fsencode(APP / "Contents"), os.fsencode(stage / "Contents"), rename_swap):
                raise OSError(ctypes.get_errno(), "无法原子交换 Mac 应用目录")
            run("open", "-g", APP)


class Windows:
    name = "win"

    def __init__(self):
        self.host = os.getenv("DESKBATON_SSH_HOST", "deskbaton-win")
        if not re.fullmatch("[a-zA-Z0-9][a-zA-Z0-9._-]*", self.host):
            raise ValueError("SSH 别名无效")

    def build(self):
        with tempfile.TemporaryFile() as log:
            try:
                run("scripts/windows-dev.sh", "build", stderr=log)
            except subprocess.CalledProcessError:
                log.seek(0)
                shutil.copyfileobj(log, sys.stderr.buffer)
                raise
        return Path("target/xwin/x86_64-pc-windows-msvc/debug")

    def upload(self, path, filename):
        run("scp", "-q", "-C", *SSH, path, f"{self.host}:{REMOTE}/{filename}")

    def setup(self):
        run("ssh", *SSH, self.host,
            r'powershell.exe -NoProfile -NonInteractive -Command "New-Item -ItemType Directory -Force -Path $env:USERPROFILE\DeskBatonDev\daily -ErrorAction Stop | Out-Null"')
        self.upload("scripts/daily.ps1", "daily.ps1")

    def remote(self, action, *ids):
        command = (r"powershell.exe -NoLogo -NoProfile -NonInteractive -File DeskBatonDev\daily\daily.ps1 "
                   + " ".join([action, *map(checked_id, ids)]))
        return json.loads(output("ssh", *SSH, self.host, command, timeout=60))

    def status(self):
        return self.remote("Status")

    def prepare(self, build, previous):
        self.setup()
        if build:
            with tempfile.TemporaryDirectory(dir=DATA) as tmp:
                archive = Path(tmp) / "daily.tar"
                with tarfile.open(archive, "w", format=tarfile.USTAR_FORMAT) as tar:
                    for name in ("deskbaton-gui.exe", "deskbaton.exe"):
                        tar.add(build / name, arcname=name)
                sha = digest(archive)
                self.upload(archive, sha + ".tar")
                result = self.remote("Prepare", sha)
        else:
            result = self.remote("Restore", previous)
        return result["current"], result["target"]

    def apply(self, expected, target):
        self.remote("Apply", expected, target)

    def prune(self, before, after):
        self.remote("Prune", before, after)


def parallel(devices, operation):
    with ThreadPoolExecutor(max_workers=2) as pool:
        jobs = {d.name: pool.submit(operation, d) for d in devices}
        return {key: job.result() for key, job in jobs.items()}


def describe(name, state):
    peers = state["peers"]
    online = sum(p["online"] for p in peers)
    print(f'{name}  {state["id"][:12]}  PID {state["pid"]}  在线 {online}/{len(peers)}', flush=True)


def verify_live(device, record, restoring):
    target = record["before" if restoring else "after"]
    last_error = "面板未就绪"

    def healthy():
        nonlocal last_error
        try:
            state = device.status()
            live = {p["fingerprint"]: p["online"] for p in state["peers"]}
            if state["id"] != target:
                last_error = "安装摘要不匹配"
            elif not restoring and state["pid"] == record["pid"]:
                last_error = "旧进程仍在运行"
            elif live.keys() != record["peers"].keys():
                last_error = "原配对身份未恢复"
            elif any(online and not live[key] for key, online in record["peers"].items()):
                last_error = "原在线设备尚未重连"
            else:
                describe(device.name, state)
                return True
        except (OSError, subprocess.SubprocessError, RuntimeError, ValueError) as exc:
            last_error = str(exc)
        return False

    try:
        wait_for(healthy, 30, "启动检查超时")
    except RuntimeError as exc:
        raise RuntimeError(f"{device.name} {exc}，{last_error}") from exc


def switch(devices, changes, restoring=False):
    def apply(device):
        change = changes[device.name]
        before, after = change["before"], change["after"]
        if restoring:
            before, after = after, before
        device.apply(before, after)

    parallel(devices, apply)
    parallel(devices, lambda device: verify_live(device, changes[device.name], restoring))


def deploy(devices, changes):
    if not changes:
        print("安装已是当前构建，保留回退点")
        return
    pending = DATA / "pending.json"
    tmp = DATA / "transaction.tmp"
    tmp.write_text(json.dumps(changes))
    tmp.replace(pending)
    try:
        print("正在切换日常面板并等待原配对重连", flush=True)
        switch(devices, changes)
        pending.replace(DATA / "last.json")
    except (Exception, KeyboardInterrupt):
        print("更新未完成，正在恢复原版本", file=sys.stderr)
        switch(devices, changes, restoring=True)
        pending.unlink()
        print("已恢复并验证原版本", file=sys.stderr)
        raise


def main(action):
    pending = DATA / "pending.json"
    last = DATA / "last.json"
    records = {}
    if action == "rollback":
        path = pending if pending.exists() else last
        if not path.exists():
            raise RuntimeError("没有可用的回退点")
        records = json.loads(path.read_text())
    elif pending.exists() and action != "status":
        raise RuntimeError("上次操作中断，请先执行 scripts/dev.sh rollback")
    scope = records.keys() if records else (["mac", "win"] if action in ("all", "status") else [action])
    devices = [{"mac": Mac, "win": Windows}[key]() for key in scope]
    for device in devices:
        if isinstance(device, Windows) and records and records["win"]["host"] != device.host:
            raise RuntimeError("SSH 别名与上次操作不符")
    if action == "status" or pending.exists():
        for device in devices:
            if isinstance(device, Windows):
                device.setup()
        if action == "status":
            for name, state in parallel(devices, lambda d: d.status()).items():
                describe(name, state)
            return
        switch(devices, records, restoring=True)
        pending.unlink()
        return

    def prepare(device):
        prev = records.get(device.name)
        build = None if prev else device.build()
        current, version = device.prepare(build, prev["before"] if prev else None)
        if prev and current["id"] != prev["after"]:
            raise RuntimeError(f"{device.name} 安装已改变，不能覆盖其他更新")
        describe(device.name, current)
        return dict(before=current["id"], after=version, pid=current["pid"],
                    host=getattr(device, "host", None),
                    peers={p["fingerprint"]: p["online"] for p in current["peers"]})

    plans = parallel(devices, prepare)
    changes = {key: p for key, p in plans.items() if p["before"] != p["after"]}
    affected = [d for d in devices if d.name in changes]
    deploy(affected, changes)
    for device in affected:
        try:
            device.prune(changes[device.name]["before"], changes[device.name]["after"])
        except (OSError, subprocess.SubprocessError, ValueError) as error:
            print(f"{device.name} 旧构建未清理，{error}", file=sys.stderr)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(prog="scripts/dev.sh", description=__doc__,
                                     epilog="前端预览用 scripts/dev.sh watch [mac|win|all]")
    parser.add_argument("action", choices=["mac", "win", "all", "status", "rollback"])
    args = parser.parse_args()
    os.chdir(ROOT)
    DATA.mkdir(mode=0o700, parents=True, exist_ok=True)
    start = time.monotonic()
    with (DATA / "deploy.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            main(args.action)
            print(f"完成，用时 {time.monotonic() - start:.1f} 秒")
        except (OSError, subprocess.SubprocessError, ValueError, RuntimeError) as error:
            if (DATA / "pending.json").exists():
                print("保留了未完成的恢复记录，请执行 scripts/dev.sh rollback", file=sys.stderr)
            sys.exit(str(error))
