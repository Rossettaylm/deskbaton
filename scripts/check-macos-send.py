"""运行本地开发版的隔离面板，验证单实例转发、日志、CLI 和快捷发送。"""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time


def check(root):
    binaries = Path(__file__).resolve().parents[1] / "target/debug"
    panel = binaries / "deskbaton-gui"
    cli = binaries / "deskbaton"
    debug = [binaries / "deskbaton-cli", "debug", "--lab"]
    env = dict(os.environ, HOME=str(root), TMPDIR=str(root) + "/", RUST_LOG="info")
    log = root / "Library/Application Support/DeskBaton/lab/logs/deskbaton.log"

    def run(*args, timeout=15):
        return subprocess.check_output(
            args, env=env, cwd=root, text=True, timeout=timeout
        )

    # 单实例套接字按应用标识共享。只清理本脚本启动的进程。
    if Path("/tmp/io_github_rossettaylm_deskbaton_panel_lab_si.sock").exists():
        raise RuntimeError("已有隔离面板在运行")
    with subprocess.Popen([panel, "--lab"], env=env, cwd=root) as process:
        try:
            for _ in range(100):
                if process.poll() is not None:
                    raise RuntimeError("测试面板提前退出")
                if log.is_file() and "已连接 Lab-Peer" in log.read_text():
                    break
                time.sleep(0.1)
            before = log.read_bytes()
            assert before and json.loads(run(*debug, "status"))["pid"] == process.pid
            assert json.loads(run(*debug, "test", timeout=55))["quick_send"]
            for name in ["右键 1.txt", "右键 2.txt"]:
                (root / name).write_text(name)
                run(panel, "--lab", "--send", name)
            assert log.read_bytes().startswith(before), "单实例转发截断了日志"
            name = "-命令 行.txt"
            (root / name).write_text(name)
            run(cli, "--lab", "send", "--to", "Lab-Peer", "--wait", "--", name)
            for _ in range(50):
                for folder in root.glob("*/received"):
                    if all((folder / n).is_file() and (folder / n).read_text() == n
                           for n in ["右键 1.txt", "右键 2.txt", name]):
                        print("快捷发送、单实例转发、日志与 CLI 落盘通过")
                        return
                time.sleep(0.1)
            raise RuntimeError("未收到全部文件")
        finally:
            if process.poll() is None:
                try:
                    run(*debug, "quit")
                    process.wait(timeout=5)
                finally:
                    if process.poll() is None:
                        process.terminate()


if __name__ == "__main__":
    if sys.platform != "darwin":
        sys.exit("需要 macOS")
    with tempfile.TemporaryDirectory() as directory:
        check(Path(directory).resolve())
