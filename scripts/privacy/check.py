"""Check staged Git blobs or an incoming commit range for personal data."""

import argparse
import codecs
import os
from pathlib import Path
import re
import subprocess
import sys

from data_rules import content_findings, local_environment_values, private_file


EMAIL = re.compile(
    r"(?<![\w.%+-])[\w.%+\-!#$&'*=/^_`{|}~]+@"
    r"(?:[\w-]+\.)+[^\W\d_]{2,63}(?![\w-])"
)
EXAMPLE_DOMAINS = {"example.com", "example.net", "example.org"}
PATH = re.compile(
    r"(?<![\w])(?:[a-z]\\?:[/\\]+|/mnt/[a-z]/)(?=[^\s/\\<>{}$%])"
    r"|(?<![\w/:])(?:file://(?:localhost)?)?/(?:home|users)/(?=[^\s/\\<>{}$%])",
    re.IGNORECASE,
)
PUBLIC_PATH = re.compile(
    r"[a-z]\\?:[/\\]+example\.invalid[/\\]+"
    r"|[a-z]\\?:[/\\]+Program Files[/\\]+Git[/\\]+(?:usr[/\\]+)?bin[/\\]+bash\.exe(?![\w./\\-])"
    r"|/users" r"/(?:authenticatebyname|[\w%-]+/(?:views|items/latest))(?![\w./\\-])",
    re.IGNORECASE,
)


def git(*args):
    # Git errors can contain the path or text being checked.
    result = subprocess.run(["git", *args], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if result.returncode:
        raise RuntimeError(f"Git {args[0]} failed. Check the index or commit range and retry.")
    return result.stdout


def personal_email(match):
    domain = match[0].rpartition("@")[2].lower()
    labels = domain.split(".")
    return ".".join(labels[-2:]) not in EXAMPLE_DOMAINS and labels[-1] not in {
        "example", "invalid", "test",
    }


def findings(text, private_values, environment_values=()):
    if any(personal_email(match) for match in EMAIL.finditer(text)):
        yield "email address"
    if any(not PUBLIC_PATH.match(text, match.start()) for match in PATH.finditer(text)):
        yield "absolute local path"
    if private_values and any(value in text.casefold() for value in private_values):
        yield "configured private value"
    if any(value in text for value in environment_values):
        yield "local environment or configuration value"


def text_blob(data):
    for bom, encoding in (
        (codecs.BOM_UTF32_LE, "utf-32"), (codecs.BOM_UTF32_BE, "utf-32"),
        (codecs.BOM_UTF16_LE, "utf-16"), (codecs.BOM_UTF16_BE, "utf-16"),
    ):
        if data.startswith(bom):
            return data.decode(encoding, errors="replace")
    if b"\0" not in data:
        return data.decode("utf-8-sig", errors="replace")
    return ""


def changes(commit_range):
    options = ("--raw", "-z", "--no-color", "--no-abbrev", "--no-renames", "--diff-filter=ACMRT")
    if commit_range is None:
        yield git("diff", "--cached", "--ita-invisible-in-index", *options, "--")
        return
    base, head = commit_range
    if base:
        exclusion = [f"^{base}"] if base.strip("0") else []
        commits = git("rev-list", "--end-of-options", head, *exclusion, "--").decode().splitlines()
    else:
        commits = [head]
    for commit in commits:
        yield git(
            "diff-tree", "--root", "--diff-merges=first-parent", "--no-commit-id",
            "-r", *options, commit, "--",
        )


def check(commit_range):
    private_values = tuple(
        line.strip().casefold()
        for line in os.environ.get("VPLAY_PRIVATE_VALUES", "").splitlines()
        if line.strip()
    )
    environment_values = local_environment_values(os.environ) if commit_range is None else ()
    seen = set()
    failed = False
    for diff in changes(commit_range):
        fields = diff.split(b"\0")
        for metadata, raw_path in zip(fields[0:-1:2], fields[1::2]):
            _, mode, _, blob, _ = metadata.decode("ascii").split()
            if (raw_path, blob) in seen:
                continue
            seen.add((raw_path, blob))
            path = raw_path.decode("utf-8", errors="replace")
            path_findings = list(findings(path, private_values, environment_values))
            if label := private_file(path):
                path_findings.append(label)
            location = f"[redacted path, object {blob[:12]}]" if path_findings else repr(path)
            for label in path_findings:
                print(f"Privacy check: {location} contains {label} in its path.", file=sys.stderr)
                failed = True
            if mode == "160000":
                continue
            data = text_blob(git("cat-file", "blob", blob))
            for number, line in enumerate(data.splitlines(), start=1):
                for label in findings(line, private_values, environment_values):
                    print(f"Privacy check: {location}:{number}: {label}.", file=sys.stderr)
                    failed = True
            for number, label in content_findings(path, data):
                print(f"Privacy check: {location}:{number}: {label}.", file=sys.stderr)
                failed = True
    return int(failed)


def install_hook():
    # Installing into a configured shared hooks directory would change other repositories.
    configured = subprocess.run(
        ["git", "config", "--get", "core.hooksPath"], capture_output=True,
    )
    if configured.returncode != 1:
        raise RuntimeError("Add the privacy command to your configured pre-commit hook.")
    hook = Path(os.fsdecode(git("rev-parse", "--git-path", "hooks/pre-commit").rstrip(b"\r\n")))
    launcher = (
        "#!/bin/sh\n"
        "if command -v python3 >/dev/null 2>&1 && python3 -c 'pass' 2>/dev/null; then\n"
        "    exec python3 scripts/privacy/check.py\n"
        "fi\n"
        "exec python scripts/privacy/check.py\n"
    ).encode()
    hook.parent.mkdir(parents=True, exist_ok=True)
    if hook.exists() or hook.is_symlink():
        if hook.is_symlink() or hook.read_bytes() != launcher:
            raise RuntimeError("Add the privacy command to your existing pre-commit hook.")
    else:
        with hook.open("xb") as file:
            file.write(launcher)
    hook.chmod(hook.stat().st_mode | 0o111)
    print("Privacy pre-commit hook installed.")
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--install-hook", action="store_true")
    mode.add_argument("--commits", nargs=2, metavar=("BASE", "HEAD"))
    args = parser.parse_args()
    try:
        return install_hook() if args.install_hook else check(args.commits)
    except RuntimeError as error:
        print(f"Privacy check: {error}", file=sys.stderr)
    except OSError:
        print("Privacy check: cannot access Git or the pre-commit hook.", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
