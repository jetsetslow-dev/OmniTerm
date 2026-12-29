#!/usr/bin/env python3
"""Restarts Mac jobs that GitHub cancelled because it had no machine for them.

  restart-unstarted-jobs.py [--dry-run]
      Needs gh, signed in, and GH_REPO=owner/name.

GitHub is short of Apple-silicon Macs (actions/runner-images#15291, since November 2026). A job that
gets none within 15 minutes is cancelled before its first step and is not tried again, so the change
stays untested. That is no test result: nothing ran. This starts such a job again, and only such a
job. All of this must hold:
  - GitHub's own note on the job says no runner took it, and it has no runner and no steps;
  - no other job of that run failed (restarting would repeat a real failure);
  - the run is the newest of its branch and tests the branch's present commit.
A job someone cancelled, or that a newer push replaced, has no such note and is left alone.
.github/workflows/restart-unstarted-jobs.yml runs this.
"""
import argparse
import datetime
import json
import os
import subprocess
import sys

WORKFLOWS = ["ios-pr-check.yml"]  # the ones with a job on a Mac
NO_MACHINE = "was not acquired by Runner"
DAYS = 2
# GitHub allows 50 restarts of a run; leave some for a person.
MAX_ATTEMPTS = 40
PASSED = ("success", "skipped", "neutral")


def never_started(job, notes):
    return not job["runner_id"] and not job["steps"] and any(NO_MACHINE in n for n in notes)


def newest_runs(runs):
    """The newest run of each branch, apart for pull requests and runs started by hand."""
    newest = {}
    for run in runs:
        key = (run["event"], (run["head_repository"] or {}).get("full_name"), run["head_branch"])
        if key not in newest or run["id"] > newest[key]["id"]:
            newest[key] = run
    return list(newest.values())


def verdict(run, heads, jobs_of, notes_of):
    """(whether to restart [run], why)."""
    if run["status"] != "completed":
        return False, "still running"
    if run["conclusion"] in PASSED:
        return False, "passed"
    if run["head_sha"] not in heads[run["event"] == "pull_request"]:
        return False, "not the present commit of an open pull request or branch"
    unsuccessful = [j for j in jobs_of(run["id"]) if j["conclusion"] not in PASSED]
    if not unsuccessful:
        return False, "no unsuccessful job"
    for job in unsuccessful:
        if not never_started(job, notes_of(job["id"])):
            return False, f"{job['name']} ended with {job['conclusion']}, not for want of a machine"
    if run["run_attempt"] >= MAX_ATTEMPTS:
        return False, f"no machine in {run['run_attempt']} attempts; start it by hand later"
    return True, "no machine for " + ", ".join(j["name"] for j in unsuccessful)


def gh(path, *options):
    done = subprocess.run(["gh", "api", *options, f"repos/{os.environ['GH_REPO']}/{path}"],
                          capture_output=True, text=True, timeout=60)
    if done.returncode:
        sys.exit(f"GitHub did not answer {path}: {done.stderr.strip()}")
    return done.stdout


def pages(path, items):
    return [json.loads(line) for line in gh(path, "--paginate", "--jq", f"{items} | tojson").splitlines()]


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--dry-run", action="store_true", help="say what would be restarted, restart nothing")
    dry_run = parser.parse_args().dry_run
    since = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(days=DAYS)
    heads = {
        True: {pr["head"]["sha"] for pr in pages("pulls?state=open&per_page=100", ".[]")},
        False: {branch["commit"]["sha"] for branch in pages("branches?per_page=100", ".[]")},
    }
    for workflow in WORKFLOWS:
        runs = pages(f"actions/workflows/{workflow}/runs?created=%3E{since:%Y-%m-%d}&per_page=100", ".workflow_runs[]")
        for run in newest_runs(runs):
            restart, why = verdict(
                run, heads,
                lambda run_id: pages(f"actions/runs/{run_id}/jobs?per_page=100", ".jobs[]"),
                lambda job_id: [note["message"] or "" for note in pages(f"check-runs/{job_id}/annotations", ".[]")])
            if restart and not dry_run:
                gh(f"actions/runs/{run['id']}/rerun-failed-jobs", "--method", "POST")
            action = ("would restart" if dry_run else "restarted") if restart else "left"
            print(f"{action}: {run['head_branch']} run {run['id']} attempt {run['run_attempt']}: {why}")


if __name__ == "__main__":
    main()
