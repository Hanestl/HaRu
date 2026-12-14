"""Reject secrets in tracked and new repository files before packaging."""
from pathlib import Path
import re
import subprocess


def main():
    names = subprocess.check_output(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"])
    blocked = re.compile(r"(^|/)(key[.]properties|[.]env(?:[.].+)?|.+[.](jks|keystore|pem|p12|pfx))$", re.I)
    rules = [rb"BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY", rb"PHPSESSID=[A-Za-z0-9]{24,}",
             rb'''ANDROID_KEYSTORE_BASE64["']?\s*[:=]\s*["']?[A-Za-z0-9+/]{40,}''',
             rb'''client[_-]?secret["']?\s*[:=]\s*["']?[^\s"']{16,}''']
    for name in names.decode("utf-8").split("\0"):
        path = Path(name)
        if not name or not path.is_file() or path.is_symlink():
            continue
        if blocked.search(name):
            raise SystemExit(f"Forbidden file: {name}")
        if path.stat().st_size > 5 * 1024 * 1024:
            continue
        data = path.read_bytes()
        if b"\0" not in data and any(re.search(rule, data, re.I) for rule in rules):
            raise SystemExit(f"Potential secret: {name}")


if __name__ == "__main__":
    main()
