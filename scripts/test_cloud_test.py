"""cloud-test.py 的行為測試：真的 git（暫存 repo＋bare origin），只換掉 gh。跑法：python scripts/test_cloud_test.py"""
import contextlib
import importlib.util
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import textwrap
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("cloud_test", HERE / "cloud-test.py")
cloud_test = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cloud_test)

SECRETS = ["android/local.properties", "cloud/.dev.vars", "android/.env.local", "android/app/release.jks",
           "cloud/key.pem", "contract/service-account.json", "android/.env/token"]
OK = '<testsuite><testcase classname="p.GoodTest" name="ok()"/></testsuite>'
RED = ('<testsuite><testcase classname="p.GoodTest" name="壞掉的"><failure>'
       + "\n".join(f"line{i}" for i in range(1, 30)) + "</failure></testcase></testsuite>")


class CloudTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(temp.cleanup)
        self.origin, self.repo = Path(temp.name, "origin.git"), Path(temp.name, "repo")
        self.git(temp.name, "init", "-q", "--bare", "-b", "main", str(self.origin))
        self.git(temp.name, "init", "-q", "-b", "main", str(self.repo))
        for key, value in (("user.name", "t"), ("user.email", "t@t"), ("core.autocrlf", "false")):
            self.git(self.repo, "config", key, value)
        for path, text in ((".gitignore", "build/\n"), ("android/A.kt", "old\n"), ("android/Gone.kt", "x\n"),
                           ("README.md", "old\n"), (".github/workflows/ci.yml", "on: push\n")):
            self.write(path, text)
        self.git(self.repo, "add", "-A")
        self.git(self.repo, "commit", "-qm", "base")
        self.git(self.repo, "remote", "add", "origin", str(self.origin))
        self.git(self.repo, "push", "-q", "origin", "main")
        self.git(self.repo, "checkout", "-qb", "me/feature")
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(self.repo)
        self.sent, self.cancelled, self.runs, self.view_failures = {}, [], {}, 0
        cloud_test.RETRY_SECONDS = 0

    def git(self, cwd, *args):
        return subprocess.run(["git", *args], cwd=cwd, check=True, capture_output=True, encoding="utf-8").stdout

    def write(self, path, text):
        file = self.repo / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text, encoding="utf-8", newline="\n")

    def scratch_branches(self):
        return self.git(self.origin, "for-each-ref", "--format=%(refname)", "refs/heads/scratch").split()

    def run_tool(self, filters, xml=OK, conclusion="success", interrupt=False):
        def fake_gh(root, *args, stdin=None):
            if args[:2] == ("workflow", "run"):
                ref = f"refs/heads/{args[args.index('--ref') + 1]}"
                names = self.git(self.origin, "-c", "core.quotepath=false", "ls-tree", "-r", "--name-only", ref)
                self.sent = {n: self.git(self.origin, "show", f"{ref}:{n}") for n in names.split()}
                self.sent_filters = json.loads(stdin)["tests"]
            elif args[:2] == ("run", "list"):
                runs = self.runs.get(args[args.index("--branch") + 1], [{"databaseId": 7, "status": "completed"}])
                if runs is None:
                    raise RuntimeError("gh 掛了")
                return json.dumps(runs)
            elif args[:2] == ("run", "view"):
                if interrupt:
                    raise KeyboardInterrupt
                if self.view_failures:
                    self.view_failures -= 1
                    raise RuntimeError("HTTP 502")
                return "boom" if "--log-failed" in args else json.dumps(
                    {"status": "completed", "conclusion": conclusion, "url": "URL"})
            elif args[:2] == ("run", "download"):
                target = Path(args[args.index("-D") + 1])
                target.mkdir(parents=True)
                (target / "TEST.xml").write_text(xml, encoding="utf-8")
            elif args[:2] == ("run", "cancel"):
                self.cancelled.append(args[2])
            return ""

        cloud_test.gh = fake_gh
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = cloud_test.main(filters)
        return code, out.getvalue()

    def state(self):
        files = {str(p.relative_to(self.repo)): p.read_bytes() for p in self.repo.rglob("*")
                 if p.is_file() and ".git" not in p.relative_to(self.repo).parts}
        return (files, self.git(self.repo, "ls-files", "-s"), self.git(self.repo, "rev-parse", "HEAD"),
                self.git(self.repo, "for-each-ref", "refs/heads", "refs/stash"))

    def test_sends_working_tree_without_secrets_and_leaves_checkout_alone(self):
        self.write("android/A.kt", "committed\n")
        self.git(self.repo, "commit", "-qam", "local only")
        self.write("android/A.kt", "staged\n")
        self.git(self.repo, "add", "android/A.kt")
        self.write("android/A.kt", "dirty\n")
        self.write("android/新檔.kt", "new\n")
        self.write("android/build/out.txt", "ignored\n")
        self.write("README.md", "dirty\n")
        (self.repo / "android/Gone.kt").unlink()
        for path in SECRETS:
            self.write(path, "SECRET\n")
        before = self.state()

        code, out = self.run_tool(["--tests", "GoodTest"])

        self.assertEqual((0, "GoodTest"), (code, self.sent_filters), out)
        self.assertEqual("dirty\n", self.sent["android/A.kt"])
        self.assertEqual("new\n", self.sent["android/新檔.kt"])
        self.assertEqual("old\n", self.sent["README.md"])
        self.assertNotIn("android/Gone.kt", self.sent)
        self.assertNotIn("android/build/out.txt", self.sent)
        self.assertEqual([], [p for p in SECRETS if p in self.sent])
        self.assertNotIn("SECRET\n", self.sent.values())
        self.assertEqual([cloud_test.WORKFLOW], [n for n in self.sent if n.startswith(".github/")])
        self.assertEqual(before, self.state())
        self.assertEqual([], self.scratch_branches())

    def test_red_prints_name_and_first_15_lines(self):
        code, out = self.run_tool(["GoodTest"], xml=RED, conclusion="failure")
        self.assertEqual(1, code, out)
        self.assertIn("p.GoodTest > 壞掉的", out)
        self.assertIn("line15", out)
        self.assertNotIn("line16", out)
        self.assertIn("通過 0、失敗 1", out)
        self.assertEqual([], self.scratch_branches())

    def test_nothing_selected_or_one_filter_missing_is_not_green(self):
        self.assertEqual(2, self.run_tool(["GoodTest"], xml="<testsuite/>")[0])
        code, out = self.run_tool(["GoodTest", "TypoTest"])
        self.assertEqual(2, code, out)
        self.assertIn("TypoTest", out)

    def test_interrupt_cancels_run_and_deletes_branch(self):
        code, _ = self.run_tool(["GoodTest"], interrupt=True)
        self.assertEqual((2, ["7"], []), (code, self.cancelled, self.scratch_branches()))
        self.assertTrue(self.sent, "中斷前分支要真的推上去過")

    def leftover(self, name, runs, age=0, email="cloud-test@localhost"):
        env = {**os.environ, "GIT_COMMITTER_EMAIL": email, "GIT_COMMITTER_DATE": f"{int(time.time()) - age} +0000"}
        commit = subprocess.run(["git", "commit-tree", "HEAD^{tree}", "-p", "HEAD", "-m", name], env=env,
                                check=True, capture_output=True, encoding="utf-8").stdout.strip()
        self.git(self.repo, "push", "-q", "origin", f"{commit}:refs/heads/scratch/{name}")
        self.runs[f"scratch/{name}"] = runs

    def test_next_start_deletes_only_dead_scratch_branches(self):
        running, done = [{"status": "in_progress"}], [{"status": "completed"}]
        self.leftover("finished-a", done)
        self.leftover("orphan-old", [], age=7200)
        self.leftover("running-old", running, age=7200)
        self.leftover("just-pushed", [])
        self.leftover("someone-else", done, age=7200, email="t@t")
        self.leftover("gh-broken", None, age=7200)

        code, out = self.run_tool(["GoodTest"])

        kept = {ref.removeprefix("refs/heads/scratch/") for ref in self.scratch_branches()}
        self.assertEqual((0, {"running-old", "just-pushed", "someone-else", "gh-broken"}), (code, kept), out)
        self.assertEqual(1, out.count("清舊暫時分支失敗"), out)

    def test_status_check_gives_up_only_after_repeated_gh_failures(self):
        self.view_failures = 4
        code, out = self.run_tool(["GoodTest"])
        self.assertEqual((0, []), (code, self.cancelled), out)
        self.view_failures = 5
        code, out = self.run_tool(["GoodTest"])
        self.assertEqual((2, ["7"], []), (code, self.cancelled, self.scratch_branches()), out)

    def test_workflow_rejects_shell_characters_and_starts_cloud_only_when_needed(self):
        text = (HERE.parent / cloud_test.WORKFLOW).read_text(encoding="utf-8")
        script = textwrap.dedent(re.search(r"<<'PY'\n(.*?)\n\s*PY\n", text, re.S).group(1))

        def check(tests):
            with tempfile.TemporaryDirectory() as temp:
                env = {**os.environ, "TESTS": tests, "RUNNER_TEMP": temp, "GITHUB_OUTPUT": f"{temp}/out",
                       "PYTHONUTF8": "1"}
                done = subprocess.run([sys.executable, "-c", script], cwd=HERE.parent, env=env, capture_output=True)
                return done.returncode, "cloud=true" in Path(temp, "out").read_text() if done.returncode == 0 else None

        for bad in ("a;b", "a`id`", 'a"b', "a|b", "a&b", "--init-script=x", "  "):
            self.assertNotEqual(0, check(bad)[0], bad)
        self.assertEqual((0, False), check("com.toptomcruise.missy.v2.data.VaultTest\n*Token*.中文（全形）名稱"))
        for needs in ("LocalCloudIntegrationTest", "com.toptomcruise.missy.v2.data.*", "*it-blank-rejected*"):
            self.assertEqual((0, True), check(needs), needs)


if __name__ == "__main__":
    unittest.main()
