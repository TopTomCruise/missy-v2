#!/usr/bin/env python3
"""把目前工作區推成暫時分支，在 GitHub 的機器上只跑點名的 Android 單元測試。

用法：python scripts/cloud-test.py <篩選> [<篩選> ...]   （篩選同 Gradle --tests）
結束碼：0 全綠、1 有紅、2 沒跑成（含一條都沒選到、某個篩選沒對到）。
"""
import contextlib
import json
import os
import re
import secrets
import signal
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path

WORKFLOW = ".github/workflows/android-test-selected.yml"
# repo 是公開的：只有這幾個路徑的本機改動會送出去（DESIGN.md 是 :app 測試的 Gradle 輸入）。
SEND = ["android", "contract", "cloud", "DESIGN.md"]
SECRETS = [".dev.vars*", ".env*", "local.properties", "*.keystore", "*.jks", "*.p12", "*.pfx", "*.p8",
           "*.pem", "*.key", "id_rsa*", "id_ed25519*", ".npmrc", ".netrc", "google-services.json",
           "*credentials*.json", "client_secret*.json", "*service-account*.json", "*service_account*.json"]
WAIT_SECONDS = 45 * 60
EMAIL = "cloud-test@localhost"  # 暫時 commit 的署名，清舊分支時靠它認出是本腳本建的
STALE_SECONDS = 60 * 60
GH_TRIES, RETRY_SECONDS = 5, 10


def run(cmd, cwd, env=None, stdin=None):
    done = subprocess.run(cmd, cwd=cwd, env=env, input=stdin, capture_output=True, encoding="utf-8", errors="replace")
    if done.returncode:
        raise RuntimeError(f"{' '.join(cmd[:3])} 失敗：{done.stderr.strip()}")
    return done.stdout


def gh(root, *args, stdin=None):
    return run(["gh", *args], root, stdin=stdin)


def gh_json(root, *args):
    """查狀態用：網路抖一下不算數，連續失敗 GH_TRIES 次才放棄。"""
    for attempt in range(1, GH_TRIES + 1):
        try:
            return json.loads(gh(root, *args))
        except (RuntimeError, ValueError) as error:
            if attempt == GH_TRIES:
                raise
            print(f"gh 查詢失敗（{attempt}/{GH_TRIES}），重試：{error}")
            time.sleep(RETRY_SECONDS)


def sweep(root):
    """刪掉沒人用的暫時分支（被強制結束的那次留下的）。有未結束 run 的、不是本腳本建的，一律不碰。"""
    failures = []
    try:
        heads = run(["git", "ls-remote", "--heads", "origin", "refs/heads/scratch/*"], root)
    except RuntimeError as error:
        heads, failures = "", [error]
    for line in heads.splitlines():
        sha, ref = line.split("\t")
        try:
            runs = json.loads(gh(root, "run", "list", "--branch", ref.removeprefix("refs/heads/"),
                                 "--json", "status", "-L", "20"))
            if any(one["status"] != "completed" for one in runs):
                continue
            run(["git", "fetch", "-q", "--no-tags", "origin", sha], root)  # 用 sha 抓，不留追蹤 ref
            email, made = run(["git", "show", "-s", "--format=%ce %ct", sha], root).split()
            if email == EMAIL and (runs or time.time() - int(made) > STALE_SECONDS):
                run(["git", "push", "-q", "origin", "--delete", ref], root)
        except Exception as error:
            if "remote ref does not exist" not in str(error):  # 別人剛好先刪掉了
                failures.append(error)
    if failures:
        print(f"清舊暫時分支失敗（不影響這次測試），{len(failures)} 個：{' '.join(str(failures[0]).split())}")


def snapshot(root, scratch):
    """用暫時的 index 組出「origin/main 上的共同祖先＋本機相關改動」的 commit；不碰分支、index、工作區。"""
    index = {**os.environ, "GIT_INDEX_FILE": str(Path(scratch, "index"))}
    git = lambda *a, env=index: run(["git", *a], root, env=env)
    base = git("merge-base", "HEAD", "origin/main").strip()
    git("read-tree", base)
    paths = [p for p in SEND if Path(root, p).exists() or git("ls-tree", base, p)]
    excludes = [f":(exclude,icase,glob)**/{name}{tail}" for name in SECRETS for tail in ("", "/**")]
    git("add", "-A", "--", *paths, *excludes)
    git("update-index", "-q", "--refresh")
    left = git("ls-files", "-z", "-m", "-d", "-o", "--exclude-standard").split("\0")
    left = sorted(set(filter(None, left)))
    if left:
        print(f"注意：這 {len(left)} 個本機改動沒有送上去：{', '.join(left[:10])}")
    # 暫時分支只留這一個 workflow，推上去不可能觸發完整 CI。
    git("rm", "-r", "-q", "--cached", "--ignore-unmatch", ".github")
    blob = git("hash-object", "-w", str(Path(__file__).resolve().parent.parent / WORKFLOW)).strip()
    git("update-index", "--add", "--cacheinfo", f"100644,{blob},{WORKFLOW}")
    who = {f"GIT_{role}_{key}": value for role in ("AUTHOR", "COMMITTER")
           for key, value in (("NAME", "cloud-test"), ("EMAIL", EMAIL))}
    tree = git("write-tree").strip()
    return git("commit-tree", tree, "-p", base, "-m", "cloud-test scratch", env={**os.environ, **who}).strip()


def find_run(root, branch, tries=30):
    for attempt in range(tries):
        time.sleep(3 if attempt else 0)
        runs = gh_json(root, "run", "list", "--branch", branch, "--json", "databaseId", "-L", "1")
        if runs:
            return str(runs[0]["databaseId"])
    return None


def wait(root, run_id):
    deadline, last = time.time() + WAIT_SECONDS, None
    while time.time() < deadline:
        state = gh_json(root, "run", "view", run_id, "--json", "status,conclusion,url")
        if state["status"] != last:
            last = state["status"]
            print(f"[{time.strftime('%H:%M:%S')}] {last} {state['url']}", flush=True)
        if last == "completed":
            return state
        time.sleep(10)
    raise RuntimeError(f"等超過 {WAIT_SECONDS // 60} 分鐘")


def results(folder):
    cases = []
    for file in Path(folder).rglob("*.xml"):
        for case in ET.parse(file).getroot().iter("testcase"):
            bad = [c for c in case if c.tag in ("failure", "error")]
            status = "failed" if bad else "skipped" if case.find("skipped") is not None else "passed"
            trace = (bad[0].text or bad[0].get("message") or "") if bad else ""
            name = re.sub(r"(\(\))?(\[[^\]]*\])?$", "", case.get("name", ""))
            cases.append((case.get("classname", ""), name, status, trace))
    return cases


def matches(pattern, classname, name):
    regex = re.escape(pattern).replace(r"\*", ".*")
    short = classname.rsplit(".", 1)[-1]
    names = [classname, short, f"{classname}.{name}", f"{short}.{name}"]
    return any(re.fullmatch(regex, n) or n.startswith(pattern + ".") for n in names)


def report(root, run_id, state, filters, folder, started):
    try:
        gh(root, "run", "download", run_id, "-n", "test-results", "-D", folder)
    except RuntimeError as error:
        print(f"沒有拿到測試結果檔：{error}")
    cases = results(folder)
    failed = [c for c in cases if c[2] == "failed"]
    passed = sum(c[2] == "passed" for c in cases)
    for classname, name, _, trace in failed:
        print(f"\n紅：{classname} > {name}")
        print("\n".join("  " + line for line in trace.splitlines()[:15]))
    unmatched = [f for f in filters if not any(c[2] != "skipped" and matches(f, c[0], c[1]) for c in cases)]
    print(f"\n通過 {passed}、失敗 {len(failed)}、略過 {len(cases) - passed - len(failed)}；"
          f"共 {time.time() - started:.0f} 秒\n{state['url']}")
    if failed:
        return 1
    if state["conclusion"] != "success":
        log = gh(root, "run", "view", run_id, "--log-failed").splitlines()
        print("沒跑成。編譯錯誤與日誌尾巴：", *[l for l in log if " e: " in l][:15], *log[-20:], sep="\n")
        return 2
    if not passed or unmatched:
        print(f"沒跑成：這些篩選一條測試都沒跑到：{', '.join(unmatched or filters)}")
        return 2
    return 0


def cleanup(root, branch, run_id, finished):
    signal.signal(signal.SIGINT, signal.SIG_IGN)  # 清到一半再按一次 Ctrl+C 不能留下分支
    try:
        if not finished:
            run_id = run_id or find_run(root, branch, tries=1)
            if run_id:
                gh(root, "run", "cancel", run_id)
    except Exception as error:
        print(f"取消 run 失敗：{error}")
    try:
        run(["git", "push", "-q", "origin", "--delete", f"refs/heads/{branch}"], root)
    except RuntimeError as error:
        if "remote ref does not exist" not in str(error):
            print(f"刪暫時分支失敗，請手動執行：git push origin --delete {branch}\n{error}")
    signal.signal(signal.SIGINT, signal.default_int_handler)


def main(argv):
    filters = [a for a in argv if a != "--tests"]
    if not filters or any(f.startswith("-") for f in filters):
        print(__doc__)
        return 2
    started, branch, run_id, finished = time.time(), None, None, False
    with tempfile.TemporaryDirectory() as temp:
        try:
            root = run(["git", "rev-parse", "--show-toplevel"], ".").strip()
            with contextlib.suppress(RuntimeError):  # 同時跑幾個會搶 ref 鎖；用手上的 origin/main 一樣可以
                run(["git", "fetch", "-q", "origin", "main"], root)
            sweep(root)
            commit = snapshot(root, temp)
            current = run(["git", "rev-parse", "--abbrev-ref", "HEAD"], root).strip().replace("HEAD", "detached")
            branch = f"scratch/{current}-{secrets.token_hex(3)}"
            run(["git", "push", "-q", "origin", f"{commit}:refs/heads/{branch}"], root)
            gh(root, "workflow", "run", Path(WORKFLOW).name, "--ref", branch, "--json",
               stdin=json.dumps({"tests": "\n".join(filters)}))
            run_id = find_run(root, branch)
            if not run_id:
                raise RuntimeError("GitHub 沒有開出 run")
            state = wait(root, run_id)
            finished = True
            return report(root, run_id, state, filters, str(Path(temp, "results")), started)
        except KeyboardInterrupt:
            print("中斷，清理暫時分支。")
            return 2
        except Exception as error:
            print(f"沒跑成：{error}")
            return 2
        finally:
            if branch:
                cleanup(root, branch, run_id, finished)


def interrupt(*_):
    raise KeyboardInterrupt


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    for extra in ("SIGTERM", "SIGHUP", "SIGBREAK"):
        if hasattr(signal, extra):
            signal.signal(getattr(signal, extra), interrupt)
    sys.exit(main(sys.argv[1:]))
