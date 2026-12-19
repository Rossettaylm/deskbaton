"""仅用临时目录与假面板测试双端更新事务。"""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import dev


class Panel:
    def __init__(self, name):
        self.name = name
        self.version = "old"
        self.pid = 10
        self.fail = None
        self.online = True

    def apply(self, expected, target):
        if self.fail == target:
            raise RuntimeError(self.name + " 故障")
        if self.version != target:
            assert self.version == expected
            self.version = target
            self.pid += 1

    def status(self):
        return dict(id=self.version, pid=self.pid, peers=[
            dict(fingerprint="paired", online=self.online or self.version == "old")
        ])


class Deployment(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        path = patch.object(dev, "DATA", Path(temp.name))
        path.start()
        self.addCleanup(path.stop)
        self.mac, self.win = Panel("mac"), Panel("win")
        self.devices = [self.mac, self.win]
        self.changes = {d.name: dict(before="old", after="new", pid=10, peers={"paired": True})
                        for d in self.devices}
        self.pending = dev.DATA / "pending.json"
        self.last = dev.DATA / "last.json"
        self.last.write_text("previous")

    def test_idempotent(self):
        dev.deploy(self.devices, self.changes)
        dev.deploy([], {})
        self.assertEqual(json.loads(self.last.read_text()), self.changes)
        self.assertFalse(self.pending.exists())
        self.assertEqual([d.pid for d in self.devices], [11, 11])

    def test_one_switch_fails(self):
        self.win.fail = "new"
        with self.assertRaisesRegex(RuntimeError, "win"):
            dev.deploy(self.devices, self.changes)
        self.assertEqual([d.version for d in self.devices], ["old", "old"])
        self.assertFalse(self.pending.exists())
        self.assertEqual(self.last.read_text(), "previous")

    def test_peer_does_not_reconnect(self):
        self.win.online = False
        with patch.object(dev, "wait_for", dev_check):
            with self.assertRaisesRegex(RuntimeError, "重连"):
                dev.deploy(self.devices, self.changes)
        self.assertEqual([d.version for d in self.devices], ["old", "old"])

    def test_only_obsolete_dev_builds_are_pruned(self):
        def save(name, generated):
            folder = dev.DATA / name
            bundle = folder / dev.APP.name
            (bundle / dev.BINS).mkdir(parents=True)
            for binary in (dev.GUI, dev.CLI):
                (bundle / dev.BINS / binary).write_text(name)
            if generated:
                (folder / ".dev-build").touch()
            version = dev.snapshot(bundle)
            folder.rename(dev.DATA / version)
            return version

        original = save("original", False)
        previous = save("previous", True)
        current = save("current", True)
        old = save("old", True)
        dev.Mac().prune(previous, current)
        self.assertFalse((dev.DATA / old).exists())
        for version in (original, previous, current):
            self.assertTrue((dev.DATA / version).exists())

    def test_recover_interrupted_restoration(self):
        self.win.fail = "new"
        self.mac.fail = "old"
        with self.assertRaisesRegex(RuntimeError, "mac"):
            dev.deploy(self.devices, self.changes)
        self.assertTrue(self.pending.exists())
        with self.assertRaisesRegex(RuntimeError, "rollback"):
            dev.main("all")
        self.mac.fail = None
        with patch.object(dev, "Mac", return_value=self.mac), patch.object(dev.Windows, "__new__", return_value=self.win):
            dev.main("rollback")
        self.assertEqual(self.mac.version, "old")
        self.assertFalse(self.pending.exists())
        self.assertEqual(self.last.read_text(), "previous")


def dev_check(check, *_):
    if not check():
        raise RuntimeError("超时")


if __name__ == "__main__":
    unittest.main()
