#!/usr/bin/env python3
"""git-guard — преграда необратимым операциям git (план оптимизаций §2).

Ставится шимом /usr/local/bin/git → exec python3 /usr/local/lib/git_guard.py "$@" .
Решает до вызова настоящего git (/usr/bin/git):

  блокирует (exit 128, если нет GIT_GUARD_ALLOW=1):
    push --force / -f / --force-with-lease / --delete / -d / рефспек '+' (перезапись remote)
    reset --hard
    checkout --  (и checkout . / checkout -f)   — выбросить правки
    restore (без --staged)                       — то же
    clean с -f (любая комбинация: -fd, -fx...)
    stash drop / stash clear
    branch -D / --delete --force
    filter-branch / filter-repo

  Разрешённое/осознанное: GIT_GUARD_ALLOW=1 <команда>; каждая блокировка и
  каждый allow пишутся в /var/minis/shared/lyusya/guard.log.
"""
import datetime
import os
import subprocess
import sys

REAL_GIT = "/usr/bin/git"
LOG = "/var/minis/shared/lyusya/guard.log"
VALUE_OPTS = {"-C", "-c", "--git-dir", "--work-tree", "--namespace",
              "--super-prefix", "--config-env"}


def find_sub(args):
    """Return (subcommand, rest): skip global options like -C path / -c k=v."""
    i = 0
    while i < len(args):
        a = args[i]
        if a == "--":
            return (args[i + 1] if i + 1 < len(args) else ""), args[i + 2:]
        if a in VALUE_OPTS:
            i += 2
            continue
        if a.startswith("-"):
            i += 1
            continue
        return a, args[i + 1:]
    return "", []


def classify(sub, rest):
    """(danger: bool, why: str) for the subcommand and its arguments."""
    if sub == "push":
        for a in rest:
            if a in ("-f", "--force", "--force-with-lease", "--delete", "-d") \
                    or a.startswith("--force-with-lease=") or a.startswith("--force"):
                return True, "push %s" % a
            if a.startswith("+") and len(a) > 1:
                return True, "push refspec %s (forced update)" % a
        return False, ""
    if sub == "reset":
        if any(a == "--hard" or a.startswith("--hard") for a in rest):
            return True, "reset --hard"
        return False, ""
    if sub == "checkout":
        if "--" in rest:
            return True, "checkout -- (discard working tree)"
        if any(a in ("-f", "--force") for a in rest):
            return True, "checkout -f"
        if rest and rest[-1] in (".", ":/"):
            return True, "checkout . (discard all changes)"
        return False, ""
    if sub == "restore":
        if "--staged" in rest and "--worktree" not in rest:
            return False, ""
        return True, "restore (discard working tree)"
    if sub == "clean":
        for a in rest:
            if a.startswith("-") and "f" in a:
                return True, "clean %s" % a
        return False, ""
    if sub == "stash":
        if rest[:1] in (["drop"], ["clear"]):
            return True, "stash %s" % rest[0]
        return False, ""
    if sub == "branch":
        if any(a in ("-D", "--delete") for a in rest) and ("-D" in rest or "--force" in rest or "-f" in rest):
            return True, "branch -D"
        return False, ""
    if sub in ("filter-branch", "filter-repo"):
        return True, sub
    return False, ""


def log(line):
    try:
        os.makedirs(os.path.dirname(LOG), exist_ok=True)
        with open(LOG, "a", encoding="utf-8") as f:
            f.write(line + "\n")
    except OSError:
        pass


def main():
    args = sys.argv[1:]
    sub, rest = find_sub(args)
    danger, why = classify(sub, rest)
    allowed = os.environ.get("GIT_GUARD_ALLOW") == "1"
    stamp = datetime.datetime.now().isoformat(timespec="seconds")
    cmd = "git " + " ".join(args)[:300]
    if danger and not allowed:
        log("%s BLOCK %s | %s | cwd=%s" % (stamp, why, cmd, os.getcwd()))
        sys.stderr.write(
            "git-guard: необратимая операция (%s) заблокирована.\n"
            "  команда: %s\n"
            "  Если это действительно нужно (Денис подтвердил) — повтори с GIT_GUARD_ALLOW=1.\n"
            "  Лог: %s\n" % (why, cmd, LOG))
        return 128
    if danger:
        log("%s ALLOW %s | %s | cwd=%s" % (stamp, why, cmd, os.getcwd()))
    if not os.path.exists(REAL_GIT):
        sys.stderr.write("git-guard: real git not found at %s\n" % REAL_GIT)
        return 127
    return subprocess.call([REAL_GIT] + args)


if __name__ == "__main__":
    sys.exit(main())
