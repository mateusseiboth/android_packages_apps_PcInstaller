"""The pc-installd binary: its socket loop, and the kernel command line it shares with the live ISO."""
import os
import socket
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
EXE = HERE.parent / "build/pc-installd"
ISO_DIR = HERE.parents[4] / "device/pc/pc_x86_64/iso"


def run(*args):
    return subprocess.run([str(EXE), *args], capture_output=True, text=True, check=True).stdout


class SocketTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        for d in ("sys/class/block", "dev/block", "work"):
            (root / d).mkdir(parents=True)
        (root / "mountinfo").write_text("1 0 8:1 / / rw - ext4 /dev/sda1 rw\n")
        (root / "cmdline").write_text("quiet\n")
        self.path = str(root / "sock")
        self.proc = subprocess.Popen([str(EXE), "--socket", self.path, "--root", str(root)])
        for _ in range(100):
            if os.path.exists(self.path):
                break
            time.sleep(0.02)

    def tearDown(self):
        self.proc.kill()
        self.proc.wait()
        self.tmp.cleanup()

    def talk(self, *lines):
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
            s.connect(self.path)
            f = s.makefile("rw")
            replies = []
            for line in lines:
                f.write(line + "\n")
                f.flush()
                while True:
                    reply = f.readline().rstrip("\n")
                    replies.append(reply)
                    if reply.startswith(("OK", "ERR")):
                        break
            return replies

    def test_answers_each_request_on_one_connection(self):
        replies = self.talk("INFO", "LIST", "FORMAT")
        self.assertTrue(replies[0].startswith("INFO version=4 uefi=0 secure_boot=0 mok_enrolled=0 mok_queued=0 live=0"))
        self.assertEqual(replies[1:], ["OK", "OK", "ERR code=bad_request"])

    def test_enroll_key_needs_the_live_source(self):
        self.assertEqual(self.talk("ENROLL_KEY"), ["ERR code=source_missing"])

    def test_a_new_connection_after_the_first_one_closes(self):
        self.talk("INFO")
        self.assertEqual(self.talk("CHECK part=sda1 folder=lineage system=image data=image")[-1],
                         "ERR code=source_missing")


    def apply_with_addons(self, addons):
        """APPLY_PACKAGE with a package and that many add-on zips on the same write (SCM_RIGHTS)."""
        files = [tempfile.TemporaryFile() for _ in range(1 + addons)]
        try:
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
                s.connect(self.path)
                socket.send_fds(s, [b"APPLY_PACKAGE locale=en\n"], [f.fileno() for f in files])
                return s.makefile().readline().rstrip("\n")
        finally:
            for f in files:
                f.close()

    def test_an_update_brings_every_installed_addon(self):
        # UPDATE_ADDONS_MAX (apply.h) add-ons reach the update's checks; one more is refused, never cut.
        self.assertNotEqual(self.apply_with_addons(6), "ERR code=bad_request")
        self.assertEqual(self.apply_with_addons(7), "ERR code=bad_request")


class InitSocketTest(unittest.TestCase):
    # On Android, init creates and binds /dev/socket/pc_installd and passes it in
    # ANDROID_SOCKET_pc_installd; listening is the service's job.
    def test_serves_on_the_socket_init_created(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        for d in ("sys/class/block", "dev/block", "work"):
            (root / d).mkdir(parents=True)
        (root / "mountinfo").write_text("1 0 8:1 / / rw - ext4 /dev/sda1 rw\n")
        (root / "cmdline").write_text("quiet\n")
        path = str(root / "init-sock")
        bound = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        bound.bind(path)
        env = dict(os.environ, ANDROID_SOCKET_pc_installd=str(bound.fileno()))
        proc = subprocess.Popen([str(EXE), "--root", str(root)], env=env, pass_fds=[bound.fileno()])
        self.addCleanup(proc.wait)
        self.addCleanup(proc.kill)
        bound.close()
        reply = ""
        for _ in range(100):
            if proc.poll() is not None:
                break
            try:
                with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
                    s.connect(path)
                    s.sendall(b"INFO\n")
                    reply = s.makefile().readline()
                break
            except ConnectionRefusedError:
                time.sleep(0.02)
        self.assertIsNone(proc.poll(), "pc-installd exited")
        self.assertTrue(reply.startswith("INFO version="), reply)


class CmdlineTest(unittest.TestCase):
    @unittest.skipUnless((ISO_DIR / "build_iso.py").exists(), "needs the device tree")
    def test_matches_the_live_iso(self):
        sys.path.insert(0, str(ISO_DIR))
        from build_iso import kernel_cmdline
        self.assertEqual(run("--cmdline", "lineage", "quiet").strip(), kernel_cmdline("lineage", "quiet"))
        self.assertEqual(run("--cmdline", "os/lin", "").strip(), kernel_cmdline("os/lin", ""))

    def test_prints_the_grub_entry(self):
        entry = run("--grub-entry", "lineage", "00ff", "Dados", "previous")
        self.assertIn('menuentry "LineageOS (Dados)" --class lineage --id lineage-00ff', entry)
        self.assertIn("pc.previous=1", entry)
        self.assertIn("--file /lineage/install-00ff.id", entry)


if __name__ == "__main__":
    unittest.main()
