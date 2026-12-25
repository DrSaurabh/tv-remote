#!/usr/bin/env python3
"""Refuses to let private things into this public repository.

    python3 tools/check_public.py              every file that git tracks or would add
    python3 tools/check_public.py --push REF   also every commit that is not in REF yet

It knows shapes, not values: this file is public too. What looks private but is made up
is listed in ALLOWED, one by one. Exit status 0 means that everything was read and is clean.
"""
VERSION = "0.2.0"

import argparse
import hashlib
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

# Made-up values that stand in this repository.
ALLOWED = {
    "02:00:00:00:00:01", "02:0a:FF:00:10:7f", "02:0a:ff:00:10:7f", "020aff00107f",
    "456789abcdef", "456789ABCDEF", "C5AB0DC85B11",                             # the ends of the three below
    "22:33:44:55:66:77",
    "01234567-89ab-cdef-0123-456789abcdef", "01234567-89AB-CDEF-0123-456789ABCDEF",
    "258EAFA5-E914-47DA-95CA-C5AB0DC85B11",                                    # the WebSocket standard's constant
    'token":"12345678', 'token":12345678', r'token\" : 12345678', 'secret = "sample+token/1"',          # in the tests of tv/
}
# Files that are not text, each known by its SHA-256.
KNOWN_BINARIES = {
    "7fb917c89019896d0b52ee84b7cbb3304c18cb90b19a62f5e32712bd23e97669",        # Atkinson Hyperlegible, regular
    "5a3b0c8cc8ca545155150b4512a1fa248298df121c50d6557e651e61fbdab92f",        # Atkinson Hyperlegible, bold
    "621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8",        # Gradle's wrapper
}
# Long strings that are published values, not secrets: action commits, checksums, app identifiers of the TV's store.
LONG_IS_FINE = [
    re.compile(r"^\s*(-\s+)?uses:\s+[\w./-]+@[0-9a-f]{40}\s+# v[\d.]+$"),
    re.compile(r"^distributionSha256Sum=[0-9a-f]{64}$"),
    re.compile(r'^    "[0-9a-f]{64}",        # '),
]
BAD_NAMES = re.compile(r"(?i)\.(jks|keystore|p12|pfx|pem|key|der|crt|cer|apk|aab|log|env|sqlite|db|zip|gz|7z)$|(^|/)(id_rsa|id_ed25519|local\.properties|\.env)[^/]*$|(^|/)(key-base64|password)[^/]*\.txt$|(^|/)tv-remote-key/|tv-remote-log_")
RULES = [
    ("a private network address", re.compile(r"(?<![\d.])(?:10(?:\.\d{1,3}){3}|192\.168(?:\.\d{1,3}){2}|172\.(?:1[6-9]|2\d|3[01])(?:\.\d{1,3}){2}|169\.254(?:\.\d{1,3}){2})(?!\.?\d)")),
    ("a MAC address", re.compile(r"(?<![0-9A-Fa-f:])[0-9A-Fa-f]{2}(?:[:-][0-9A-Fa-f]{2}){5}(?![0-9A-Fa-f])|(?<![0-9A-Za-z])(?=\d*[A-Fa-f])(?=[A-Fa-f]*\d)[0-9A-Fa-f]{12}(?![0-9A-Za-z])|(?i:fe80:[0-9a-f:]*ff:fe)")),
    ("a device identifier", re.compile(r"[0-9A-Fa-f]{8}-(?:[0-9A-Fa-f]{4}-){3}[0-9A-Fa-f]{12}")),
    ("a private key", re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY")),
    ("a token", re.compile(r"""(?i)token(?:["'\\\s:=,]|%3D|String|to\b){1,12}\d{6,}""")),
    ("a GitHub or cloud key", re.compile(r"\b(?:gh[pousr]_[A-Za-z0-9]{20,}|github_pat_\w{20,}|AKIA[0-9A-Z]{16}|AIza[\w-]{30,}|sk-[\w-]{20,})")),
    ("an e-mail address", re.compile(r"[\w.+-]+@[\w-]+(?:\.[\w-]+)*\.[A-Za-z]{2,}")),
    ("a phone number", re.compile(r"(?<![\w.])\+\d{2}[ -]?\d{4,5}[ -]?\d{4,6}(?!\w)")),
    ("a password", re.compile(r"""(?i)\b(?:password|passwd|storepass|keypass|secret)["']?\s*[:=]\s*["'][^"'${}\s]{4,}["']""")),
    ("a long secret-looking string", re.compile(r"(?<![\w+/=-])(?=[\w+/=-]*\d)(?=[\w+/=-]*[A-Za-z])[A-Za-z0-9+/_=-]{40,}(?![\w+/=-])|(?<![0-9A-Fa-f])[0-9A-Fa-f]{32,}(?![0-9A-Fa-f])")),
]
NOREPLY = re.compile(r"^(?:\d+\+)?[A-Za-z0-9-]+@users\.noreply\.github\.com$|^noreply@github\.com$|^noreply@anthropic\.com$")
# A path is made of words and numbers. A key as text has slashes too, but its letters, capitals and digits change places all the time.
WORD = re.compile(r"[A-Z]?[a-z]+|[A-Z]+|\d+")


def is_path(value):
    words = WORD.findall(value)
    return value.count("/") > 1 and "+" not in value and sum(map(len, words)) >= 3 * len(words)


# A web address with a long path is no secret.
URL = re.compile(r"https?://[^\s\"'<>)]+")


def look(text, where, found):
    """Adds a line to found for each private-looking thing in text. The thing itself is not printed."""
    for number, line in enumerate(text.splitlines(), 1):
        for what, rule in RULES:
            subject = line
            if what.startswith("a long"):
                if any(fine.match(line) for fine in LONG_IS_FINE):
                    continue
                subject = URL.sub(" ", line)
            for hit in rule.finditer(subject):
                value = hit.group()
                if value in ALLOWED or (what == "an e-mail address" and NOREPLY.match(value)):
                    continue
                if what.startswith("a long") and (is_path(value) or re.fullmatch(r"[a-z-]+", value)):
                    continue
                found.append(f"{where}:{number}: looks like {what} (starts with {value[:3]!r}, {len(value)} characters)")


def look_at_file(name, data, found):
    if BAD_NAMES.search(name):
        found.append(f"{name}: this kind of file does not belong here")
        return
    if b"\0" in data:
        if hashlib.sha256(data).hexdigest() not in KNOWN_BINARIES:
            found.append(f"{name}: a binary file that is not in the list of known ones")
        return
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError:
        found.append(f"{name}: not readable as UTF-8 text")
        return
    look(name, name, found)
    look(text, name, found)


def git(*args):
    done = subprocess.run(["git", "-C", str(ROOT), *args], capture_output=True, check=False)
    if done.returncode:
        raise SystemExit(f"git {' '.join(args[:2])} failed: {done.stderr.decode(errors='replace').strip()}\nRESULT: NOT CHECKED")
    return done.stdout


def names(raw):
    return [name.decode("utf-8", "surrogateescape") for name in raw.split(b"\0") if name]


def check_files(found):
    count = 0
    for name in names(git("ls-files", "-z", "--cached", "--others", "--exclude-standard")):
        path = ROOT / name
        if path.is_symlink():
            found.append(f"{name}: a link, whose target cannot be judged")
        elif path.is_file():                                                    # a deleted file is still listed
            look_at_file(name, path.read_bytes(), found)
            count += 1
    return count


def check_commits(base, found):
    commits = git("rev-list", f"{base}..HEAD").decode().split()
    for commit in commits:
        short = commit[:10]
        who = git("show", "-s", "--format=%an%n%ae%n%cn%n%ce", commit).decode("utf-8", "replace").splitlines()
        for mail in {who[1], who[3]}:
            if not NOREPLY.match(mail):
                found.append(f"commit {short}: its author or committer has an e-mail address that is not a no-reply one")
        look(git("show", "-s", "--format=%an%n%cn%n%B", commit).decode("utf-8", "replace"), f"commit {short}, message", found)
        for name in names(git("diff-tree", "--root", "-r", "-m", "-z", "--no-commit-id", "--name-only", "--diff-filter=d", commit)):
            look_at_file(name, git("show", f"{commit}:{name}"), found)
    return len(commits)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--push", metavar="REF", help="also check the commits that REF, such as origin/main, does not have")
    parser.add_argument("--version", action="version", version=VERSION)
    options = parser.parse_args()
    found = []
    files = check_files(found)
    commits = check_commits(options.push, found) if options.push else 0
    found = list(dict.fromkeys(found))
    for line in found:
        print(line)
    print(f"check_public {VERSION}: {files} files" + (f" and {commits} commits" if options.push else "") + f" read, {len(found)} found")
    if not files or (options.push and not commits):
        print("RESULT: NOTHING CHECKED")
        return 2
    print("RESULT: " + ("NOT CLEAN" if found else "clean"))
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
