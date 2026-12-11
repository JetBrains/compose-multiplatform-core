---
name: cherry-pick-release
description: Cherry-pick completed/merged PRs (or all PRs referenced by a YouTrack issue) onto a release branch and open review PRs for them, in the JetBrains/compose-multiplatform-core or JetBrains/compose-multiplatform repositories. Use this skill whenever the user says "cherry-pick", "cherry pick", "backport", or asks to move merged PR(s) / an issue's completed PRs to a release branch (e.g. release/1.13), including "cherry-pick CMP-XXXXX" or "cherry-pick #1234".
version: 2.0.0
---

# Cherry-pick PRs to a release branch

Works the same in `JetBrains/compose-multiplatform-core` and `JetBrains/compose-multiplatform`
checkouts — the script derives everything from the git remote pointing at the JetBrains repository
and the `gh` CLI.

All the mechanics — stashing, branching, cherry-picking, pushing, PR creation — are done by the
deterministic Kotlin script in this skill's directory:

```
scripts/cherry-pick.main.kts   (path relative to this SKILL.md; run from anywhere inside the repo)
kotlin scripts/cherry-pick.main.kts <subcommand> ...
```

It needs the Kotlin command-line compiler (`kotlin` from the Kotlin distribution, e.g.
`sdk install kotlin` or `brew install kotlin`), `git` and an authenticated `gh`. The first run
compiles the script (a few seconds); later runs are cached. Below, `cherry-pick` stands for
`kotlin scripts/cherry-pick.main.kts`.

**Remote.** The script uses the single remote whose URL points at
`JetBrains/compose-multiplatform(-core)`. If there are none or several, it fails with exit code 1 —
then pass `--remote=<name>` (or set `CHERRY_PICK_REMOTE`) as the user tells you.

**Do not perform these steps with raw git/gh commands.** The script encodes all the conventions and
is the single source of truth:

- cherry-pick branch: `<git user.name>/cherry-pick-<PR id>` (e.g. `andrei.salavei/cherry-pick-3767`), branched from the freshly fetched release branch
- the PR's squashed merge commit is cherry-picked as-is (the PR may have been merged into any branch, not only the default one); the original commit message is kept **untouched** (no edits, no trailers)
- new PR: base = the release branch, title = `[Cherry-pick] <original title> (#<PR id>)`, body = the original PR body **verbatim**
- reviewer: the team **[ORG] Compose Multiplatform QA**
- uncommitted local changes are stashed beforehand and restored afterwards (the stash entry is found by its SHA, so other worktrees' stashes are safe); the run ends back on the branch it started from

## Workflow

### 1. Collect the PR ids

- Input is a GitHub PR (number or `.../pull/<number>` URL) → use that number.
- Input is a YouTrack issue (e.g. `CMP-10724` or a youtrack.jetbrains.com URL) → read the issue with
  the YouTrack tools and collect every GitHub PR it references (links, `#1234`, "PR 1234").
  Keep only PRs of this repository, and only merged ones.
- If the input is a YouTrack issue but no PR references are found, or the set is ambiguous —
  ask the user for the exact PR list. Do not guess.

### 2. Pick the target release branch(es)

- If the user named a branch (e.g. `release/1.13`) — use it. If several were named, repeat the whole
  batch (steps 3–4) for each of them.
- Otherwise run: `cherry-pick detect-release` — it prints the latest `release/<X.Y>`.

### 3. Order the PRs

The exact order is not critical — dependencies just need to land before the changes that need them.
By default use the order in which the PRs were given; if the order is unclear or there are many PRs,
the helper `cherry-pick order <id> [<id> ...]` prints them sorted by merge date
(oldest first). If it exits with code 3, some PRs are not merged: show the warnings to the user and
ask which ones to skip.

### 4. Cherry-pick, one PR at a time

For each PR id in order, run:

```
cherry-pick start <release-branch> <id>
```

and handle the exit code:

- **0** — done. The script printed `CREATED_PR: <url>`. Continue with the next PR.
- **2** — conflicts. **Stop and wait for the user.** Tell them:
  - which PR conflicted (`#<id> — <title>`) and which files conflicted (the script lists them),
  - to fix the conflicts in the working tree and then say **continue**,
  - or to say **resolve** to let you resolve the conflicts,
  - or to say **abort** to discard the cherry-pick.
  - on "continue" → run `cherry-pick continue` (it stages the resolutions, finishes
    the pick with the original commit message, pushes, and opens the PR), then proceed to the next PR;
  - on "resolve" (or "fix the conflict(s)", "resolve it yourself" and the like) → resolve them as a
    **separate commit**, so reviewers can check the resolution apart from the cherry-pick:
    1. run `cherry-pick commit-conflicts` — it commits the cherry-pick as it is, with the conflict
       markers, the original message and author, and lists the `CONFLICTED_FILE:`s;
    2. resolve the conflicts in those files: keep the intent of the original PR, adapt it to the
       release branch, remove every conflict marker, and change nothing unrelated. Do **not** commit;
    3. run `cherry-pick continue` — it commits the resolution as
       `Resolve conflicts of the cherry-pick of #<id>`, pushes, and opens the PR;
    4. tell the user, per file, how each conflict was resolved, then proceed to the next PR.
    If a conflict cannot be resolved with confidence (the release branch lacks code the change
    depends on, both sides changed the same logic differently, …), stop after step 1 and ask the user.
  - on "abort" → run `cherry-pick abort`, then ask the user what to do with this PR.
- **3** — needs a user decision (PR not merged / looks already cherry-picked / empty pick). Show the script's `DECISION:` reason and ask. If the user says proceed →
  rerun `start --force <release-branch> <id>`; if skip → move on to the next PR.
- **4** — (`--on-conflict=draft` only) a Draft PR was created with conflict markers. Tell the user
  the `CREATED_PR:` URL and the `CONFLICTED_FILE:` list; they resolve the conflicts on the PR branch.
  Continue with the next PR.
- **1** — error. Show the message, fix the cause, rerun the same command.

Conflicts pause the run by default (exit 2). Only when the user asks not to stop on conflicts
(e.g. "just open a draft if it conflicts"), add `--on-conflict=draft` to `start`: the conflict
markers are committed as they are, the PR is opened as a **Draft** with the conflicted files listed
in a PR comment, and the script exits with **4**.

**Never start the next cherry-pick while the previous one is paused** (exit 2, or after
`commit-conflicts`) — always finish it with `continue` or `abort` first. If in doubt (e.g. after a long conversation), run
`cherry-pick status` to see what is in progress.

### 5. Report

Summarize the result: for each source PR — the created cherry-pick PR URL and its target release
branch (mark Draft PRs with conflicts, and PRs whose conflicts you resolved).

## Notes

- The script is safe to re-run: `status` shows the in-progress state, `continue`/`abort` finish it.
- While paused on conflicts, all git actions for this cherry-pick go through
  `commit-conflicts`/`continue`/`abort` only — never raw `git add`/`commit` — so the cherry-pick
  commit keeps the original message and author.
- Nothing is ever appended to commit messages or PR bodies — the PR description is the original PR
  body verbatim, exactly as it was.
- Multiple release branches: run the full ordered batch separately per release branch, one PR at a
  time, finishing each cherry-pick before starting the next.
