#!/usr/bin/env python3
"""Tests for scripts/restart-unstarted-jobs.py: it restarts only what never had a machine."""
import importlib.util
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("restart", ROOT / "scripts/restart-unstarted-jobs.py")
restart = importlib.util.module_from_spec(spec)
spec.loader.exec_module(restart)

failures = 0


def check(ok, what):
    global failures
    if not ok:
        failures += 1
        print(f"FAILED: {what}", file=sys.stderr)


# What GitHub returned for a job that got no machine (run 52372672746, 2026-12-28).
NOTES = ["The job was not acquired by Runner of type hosted even after multiple attempts",
         "Due to capacity constraints, jobs targeting macOS arm64 runners may experience longer queue times."]
WAITED = {"id": 1, "name": "iOS build and tests", "conclusion": "cancelled", "runner_id": 0, "steps": []}
LOOKUP = {"id": 2, "name": "Detect iOS changes", "conclusion": "success", "runner_id": 7, "steps": [{}]}
RUN = {"id": 10, "event": "pull_request", "status": "completed", "conclusion": "failure", "head_sha": "new",
       "head_branch": "work", "head_repository": {"full_name": "o/r"}, "run_attempt": 1}
HEADS = {True: {"new"}, False: {"branch"}}


def restarts(run=None, jobs=(LOOKUP, WAITED), notes=NOTES):
    return restart.verdict({**RUN, **(run or {})}, HEADS, lambda _: jobs, lambda _: notes)[0]


check(restarts(), "a job that got no machine is restarted")
check(restarts({"run_attempt": 5}), "and again when the restart got none either")
check(restarts({"event": "workflow_dispatch", "head_sha": "branch"}), "a run started by hand on a branch too")
check(not restarts({"event": "workflow_dispatch", "head_sha": "gone"}), "not on a branch that moved on")
check(not restarts({"head_sha": "old"}), "an older commit of the pull request is left")
check(not restarts({"head_sha": "branch"}), "a closed pull request is left though its branch exists")
check(not restarts({"status": "in_progress", "conclusion": None}), "a running one is left")
check(not restarts({"conclusion": "success"}), "a passed one is left")
check(not restarts({"run_attempt": restart.MAX_ATTEMPTS}), "it stops before GitHub's limit")
check(not restarts(notes=[]), "a job someone cancelled while it waited is left")
check(not restarts(notes=NOTES[1:]), "the notice about long queues alone proves nothing: passing jobs carry it")
check(not restarts(jobs=[{**WAITED, "runner_id": 9, "steps": [{}], "conclusion": "failure"}]), "a failed test is left")
check(not restarts(jobs=[WAITED, {**LOOKUP, "conclusion": "failure"}], notes=NOTES), "nor restarted beside a waiting job")
check(not restarts(jobs=[LOOKUP]), "nothing to restart, nothing restarted")

older, by_hand = {**RUN, "id": 9}, {**RUN, "id": 8, "event": "workflow_dispatch"}
fork = {**RUN, "id": 7, "head_repository": None}
check([r["id"] for r in restart.newest_runs([older, RUN, by_hand, fork])] == [10, 8, 7], "only the newest run of a branch counts")

# Every workflow with a job on a Mac is looked after, and the restart workflow waits for each.
workflows = {p.name: p.read_text() for p in (ROOT / ".github/workflows").glob("*.yml")}
on_macs = sorted(name for name, text in workflows.items() if re.search(r"^\s+runs-on:.*(macos|xcode)", text, re.M))
check(on_macs == restart.WORKFLOWS, f"WORKFLOWS is {restart.WORKFLOWS}, but these use a Mac: {on_macs}")
own = workflows["restart-unstarted-jobs.yml"]
for name in on_macs:
    title = re.search(r"^name: (.+)$", workflows[name], re.M).group(1)
    check(f"      - {title}\n" in own, f"restart-unstarted-jobs.yml does not wait for {title}")
check("ref:" not in own and "head_" not in own, "it may write, so it must never check out or read a pull request's own files")

print("restart-unstarted-jobs tests " + (f"FAILED ({failures})" if failures else "passed"))
sys.exit(bool(failures))
