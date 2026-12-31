from pathlib import Path
import re
import subprocess
import sys


VERSION = re.compile(r'^\s*meridianVersion\s*=\s*"([0-9]+(?:\.[0-9]+)+)"\s*$', re.MULTILINE)
VERSION_FILE = "version.gradle"


def git(root, *args):
    return subprocess.check_output(
        ["git", *args], cwd=root, text=True, stderr=subprocess.DEVNULL
    ).strip()


def version_at(root, ref):
    try:
        source = git(root, "show", f"{ref}:{VERSION_FILE}")
    except subprocess.CalledProcessError:
        return None
    match = VERSION.search(source)
    return match.group(1) if match else None


def version_anchor(root, ref, version):
    if version_at(root, ref) != version:
        return None
    anchor = None
    for commit in git(root, "log", "--first-parent", "--format=%H", ref, "--", VERSION_FILE).splitlines():
        if version_at(root, commit) != version:
            break
        anchor = commit
    return anchor


def is_ancestor(root, ancestor, descendant):
    result = subprocess.run(
        ["git", "merge-base", "--is-ancestor", ancestor, descendant],
        cwd=root, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
    )
    if result.returncode not in (0, 1):
        raise subprocess.CalledProcessError(result.returncode, result.args)
    return result.returncode == 0


def first_parent_incorporation(root, chain, ancestor):
    if not is_ancestor(root, ancestor, chain[0]):
        return None
    low, high = 0, len(chain) - 1
    while low < high:
        middle = (low + high + 1) // 2
        if is_ancestor(root, ancestor, chain[middle]):
            low = middle
        else:
            high = middle - 1
    return low


def development_index(root, version):
    anchor = version_anchor(root, "HEAD", version)
    if anchor is None:
        raise ValueError("Commit the beta base version to version.gradle before building")
    chain = git(root, "rev-list", "--first-parent", "HEAD").splitlines()
    sequence = chain.index(anchor)
    main_anchor = version_anchor(root, "refs/remotes/origin/main", version)
    if main_anchor is not None:
        main_tip = git(root, "rev-parse", "refs/remotes/origin/main")
        if main_anchor == anchor and main_tip in chain:
            return min(sequence, chain.index(main_tip))
        incorporated = first_parent_incorporation(root, chain, main_anchor)
        if incorporated is not None:
            sequence = min(sequence, incorporated)
    return sequence


def main():
    if len(sys.argv) != 2 or not re.fullmatch(r"[0-9]+(?:\.[0-9]+)+", sys.argv[1]):
        raise SystemExit("Usage: beta_version.py <base version>")
    try:
        print(development_index(Path(__file__).resolve().parents[1], sys.argv[1]))
    except (ValueError, subprocess.CalledProcessError) as error:
        raise SystemExit(f"Cannot determine beta version: {error}") from None


if __name__ == "__main__":
    main()
