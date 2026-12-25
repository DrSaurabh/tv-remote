"""Tests of check_public.py. Every private-looking value is put together here, so that none stands in the file."""
import base64
import hashlib
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

import check_public as check

HEX = "0123456789abcdef"
BAD = {
    "a private network address": [".".join(["192", "168", "1", "20"]), ".".join(["10", "0", "2", "2"]), ".".join(["172", "20", "1", "1"])],
    "a MAC address": [":".join(["a4", "b1", "c2", "d3", "e4", "f5"]), "-".join(["A4", "B1", "C2", "D3", "E4", "F5"]), "a4b1" + "c2d3e4f5", "mac_a4b1" + "c2d3e4f5", "fe80:0:0:0:a6b1:c2" + "ff:fed3:e4f5", "fe80::a6b1:c2" + "ff:fed3:e4f5"],
    "a device identifier": ["-".join([HEX[:8], HEX[4:8], HEX[2:6], HEX[8:12], HEX[1:13]])],
    "a private key": ["-----BEGIN " + "PRIVATE KEY-----"],
    "a token": ["token=" + "12345678", '"token": ' + '"87654321"', "tvToken = " + '"12345678"', "DEVICE_TOKEN=" + "12345678", "token " + "12345678", '\\"token\\":\\"' + "12345678", '"token" to "' + "12345678", 'token: String = "' + "12345678", "token%3D" + "12345678"],
    "a GitHub or cloud key": ["ghp" + "_" + "Ab1" * 10],
    "an e-mail address": ["someone" + "@" + "example.org"],
    "a phone number": ["+91" + " 98765" + " 43210"],
    "a password": ["password = " + '"hunter22"'],
    "a long secret-looking string": ["Ab3" * 15, HEX * 2],
}


class Shapes(unittest.TestCase):
    def found(self, text):
        found = []
        check.look(text, "x", found)
        return found

    def test_each_shape_is_found_and_never_printed(self):
        for what, values in BAD.items():
            for value in values:
                for text in (value, f"see {value}.", f"'{value}'"):
                    found = self.found(text)
                    self.assertTrue(any(what in line for line in found), (what, text))
                    self.assertFalse(any(value in line for line in found))

    def test_a_signing_key_as_text_is_found(self):
        for size in (60, 400, 4000):
            for seed in range(40):
                noise = b"".join(hashlib.sha256(bytes([seed, i % 256, i // 256])).digest() for i in range(size // 32 + 1))[:size]
                text = base64.b64encode(noise).decode()
                self.assertTrue(self.found(text), text)
                self.assertTrue(self.found("KEY_BASE64=" + text), text)

    def test_a_long_line_does_not_hold_it_up(self):
        before = time.monotonic()
        self.found("/home/runner/work" * 2000 + "+1 " + "aB3/" * 20000)
        self.assertLess(time.monotonic() - before, 5)

    def test_paths_pass(self):
        for text in ("app/src/main/kotlin/app/tvremote/tv/SetupScreens.kt", "/usr/local/lib/android/sdk/platform-tools/adb", "app/build/outputs/apk/release/app-release-unsigned.apk",
                     "app/build/intermediates/apk/androidTest/debug/x86_64/output", "app/build/outputs/androidTest-results/connected/debug/2560x1600",
                     "/home/runner/work/tv-remote/tv-remote/app/build/outputs/connected_android_test_additional_output/debugAndroidTest/connected/20261225"):
            self.assertEqual([], self.found(text), text)

    def test_invented_and_public_values_pass(self):
        for text in ("192.0.2.10", "198.51.100.7", "255.255.255.255", "127.0.0.2", "02:00:00:00:00:01", "version 10.2.3", "12:30:45.123", "123456789012", "deadbeef",
                     "Co-Authored-By: Claude <noreply@anthropic.com>", "a" * 60, "https://example.org/" + "Ab3" * 15):
            self.assertEqual([], self.found(text), text)

    def test_files_that_do_not_belong(self):
        for name in ("key.jks", "a/b.p12", "app.apk", "x.log", ".env", "local.properties", "tv-remote-log_M_2026.txt", "key-base64.txt", "password.txt", "tv-remote-key/x"):
            found = []
            check.look_at_file(name, b"text", found)
            self.assertTrue(found, name)
        for data in (b"\0\1\2", "caf\u00e9".encode("latin-1")):
            found = []
            check.look_at_file("a.bin", data, found)
            self.assertTrue(found)


class InARepository(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.root, self.before = Path(self.folder.name), check.ROOT
        check.ROOT = self.root
        self.addCleanup(setattr, check, "ROOT", self.before)
        self.git("init", "-q", "-b", "main")
        self.save("a.txt", "fine", "first")
        self.git("branch", "base")

    def git(self, *args, mail="me@users.noreply.github.com"):
        subprocess.run(["git", "-C", str(self.root), "-c", "user.name=me", "-c", f"user.email={mail}", "-c", "commit.gpgsign=false", *args], check=True, capture_output=True)

    def save(self, name, text, message, **who):
        (self.root / name).write_text(text)
        self.git("add", "-A")
        self.git("commit", "-q", "-m", message, **who)

    def commits(self):
        found = []
        check.check_commits("base", found)
        return found

    def test_a_secret_that_was_taken_out_again_is_still_found(self):
        self.save("b.txt", BAD["a MAC address"][0], "second")
        self.save("b.txt", "gone", "third")
        found = []
        self.assertEqual(2, check.check_files(found))
        self.assertEqual([], found)
        self.assertEqual(1, len(self.commits()))

    def test_messages_and_authors_are_read(self):
        self.save("b.txt", "x", "talks to " + BAD["a private network address"][0])
        self.save("c.txt", "x", "fine", mail=BAD["an e-mail address"][0])
        self.assertEqual(2, len(self.commits()))

    def test_new_files_count_and_ignored_ones_do_not(self):
        (self.root / ".gitignore").write_text("build/\n")
        (self.root / "build").mkdir()
        (self.root / "build" / "x.txt").write_text(BAD["a token"][0])
        (self.root / "new.txt").write_text(BAD["a token"][0])
        found = []
        check.check_files(found)
        self.assertEqual(1, len(found))

    def test_a_reference_that_does_not_exist_is_a_failure(self):
        with self.assertRaises(SystemExit):
            check.check_commits("nowhere", [])


if __name__ == "__main__":
    unittest.main()
