---
name: solve-youtrack-issue
description: End-to-end YouTrack issue workflow for JetBrains/compose-multiplatform-core. Coordinates the evidence-first debugger and GitHub PR submission skills, from issue-named jb-main branch setup through verification, human-authored commits, and PR creation, and automatically applies AI Bugathon rules when the issue is tagged for the event.
argument-hint: "YouTrack issue URL; optional local reproducer path and reviewer overrides"
---

# Solve YouTrack Issue

Run a selected YouTrack issue through the repository's evidence-first debugging workflow and, by default, submit the verified result as a GitHub pull request. Use the configured YouTrack CLI for issue state, assignee, tags, and reproducer downloads. Do not use plugins.

This is a coordination skill. Do not duplicate or weaken the specialized instructions in `$evidence-first-bug-debugger` or `$submit-github-pr`; invoke and follow them in order.

## Inputs

- **YouTrack issue URL or issue ID:** Required. Use the exact issue ID, such as `CMP-1234`.
- **YouTrack CLI:** Required before starting. Verify it in the Prerequisites section, then use it to read the issue explicitly selected by the user, assign the issue to the current user only when it is unassigned, move the issue to `In progress`, download any reproducer attachment, and later move the issue to `Code review` and post the final comment.
- **Local reproducer project path:** Optional. Pass it to the debugging skill when supplied.
- **Reviewer overrides:** Optional. For a Bugathon issue, `$ai-bugathon` supplies the event-only default reviewers; use an override only when the user explicitly supplies one.
- **Scope:** Default to the complete workflow: solve the issue and create the PR. Deliver investigation-only results without a PR only when the user explicitly asks for that.
- **Event detection:** Automatic. Read the issue's tags with the YouTrack CLI. If it carries the `ios-bugathon` tag, apply `$ai-bugathon` automatically; the user does not need to invoke that skill separately. If it is not tagged, do not apply Bugathon rules or Bugathon-only reviewers.
- **Parallel work:** Use one Git worktree per issue. This workflow expects a clean working tree and one issue branch at a time.

## Prerequisites

Check the required CLIs before starting any work. Do not install tools, start browser login flows, or handle credentials on the user's behalf.

### Authentication status checks

`youtrack auth status` and `gh auth status` can contact their services to validate the stored session. DNS, TLS, proxy, timeout, and other network failures may therefore produce misleading messages such as `invalid token` even when the user has a valid local session. Do not conclude that the user is logged out from a failed status check alone.

1. Run the status check in the current environment and capture the complete standard output, standard error, and exit code without displaying or storing a token.
2. If the check fails, reports no login, or reports an expired, revoked, or invalid token, rerun the exact same status command with direct network access before drawing a conclusion. In Codex, request the required network access rather than claiming the user is logged out. This retry is mandatory when the first run happened in a restricted or offline environment or when the error is ambiguous.
3. If the direct-access retry succeeds, use the existing session and continue.
4. If direct network access is unavailable or denied, report that authentication could not be verified because of the network restriction and stop; do not tell the user that they are logged out.
5. Ask the user to sign in only after a direct-access status check confirms that the stored session is missing, expired, or revoked.

For YouTrack, use `youtrack auth status --json`. This command is an informational probe and may exit with code `0` even when it reports `invalid token`; only a `status` value of `authenticated` confirms the session. If the default profile is not authenticated, run `youtrack instance list --json`, find the configured profile whose URL matches the issue's YouTrack host, and check that profile with `youtrack auth status --server <alias> --json` before asking the user to sign in. If that profile is authenticated, use `--server <alias>` for the subsequent YouTrack commands.

### Repository checkout

Start from a clean checkout of the latest `origin/jb-main`. If the user wants to work on several issues at the same time, create a separate Git worktree for each issue instead of switching a dirty checkout between issues.

### YouTrack CLI

Always required: this skill uses it to read the issue, assign it, change its state, download the reproducer, and post the final comment. Check installation and authentication:

```bash
command -v youtrack
youtrack auth status --json
```

- **Not installed:** Ask the user to install it from the installation section at <https://github.com/JetBrains/youtrack-cli#install> (on macOS, for example `brew install jetbrains/utils/youtrack`), and then sign in with:

  ```bash
  youtrack auth login
  ```

- **Installed but authentication is unverified:** Follow **Authentication status checks**. If a direct-access check confirms that the session is not authenticated, expired, or revoked, ask the user to run `youtrack auth login`, complete the sign-in, and confirm when done.

### GitHub CLI

Required by default, like the YouTrack CLI: the default workflow ends with a pull request. Skip this check only for an explicit investigation-only request, which never reaches PR work; if that user later asks for the PR, run this check then. Check installation and authentication:

```bash
command -v gh
gh auth status --hostname github.com
```

- **Not installed:** Ask the user to install it (on macOS, for example `brew install gh`) and then sign in with `gh auth login`.
- **Installed but authentication is unverified:** Follow **Authentication status checks**. If a direct-access check confirms that the session is not logged in, ask the user to run `gh auth login`, complete the browser sign-in, and confirm when done.

Treat this as an early gate only. `$submit-github-pr` still owns the full GitHub pre-flight, including scopes, repository access, and every later check; do not duplicate or weaken those checks here.

### When a prerequisite is confirmed missing

1. Tell the user exactly which confirmed check failed and give the exact fix from the sections above. If the blocker is network access, say that authentication could not be verified and what access is needed instead of claiming that the user is logged out.
2. Stop the workflow and ask them to come back once the missing tool is installed, authentication is confirmed, or the required network access is available. Do not proceed with issue changes, reproducer downloads, or PR work.
3. Only if the user explicitly declines to install or configure the missing tool, or declines the required direct-network verification, continue with the work that does not require it:
   - without the YouTrack CLI, ask the user to paste the issue content and provide the reproducer manually; do not assign the issue, change its state, or post comments;
   - without the GitHub CLI, do not create the PR;
   - at the end, list the manual steps the user must do themselves: select an issue, assign it to themselves, move it to `In progress` before the work, and after the fix submit the PR themselves — commit the verified work, push the `CMP-1234` branch, and open the PR against `jb-main` following `$submit-github-pr` — then move the issue to `Code review` and post a comment with the fix summary and PR URL. Also tell them they can come back and ask for the PR submission once GitHub CLI is installed.

## Workflow

1. Validate that a YouTrack issue URL or issue ID is available. If it is missing, ask for it. Do not invent a branch or issue name.
2. Use the configured YouTrack CLI to:
   - read the issue's tags and determine whether it carries the `ios-bugathon` tag;
   - if it is, apply `$ai-bugathon` automatically before continuing;
   - determine the current user from an authenticated `youtrack auth status --json` result, for example:

     ```bash
     youtrack auth status --json
     ```

   - record the issue's current assignee and State before changing them, so an unresolved stop can restore both;
   - assign the issue to that user only if it is unassigned; if it already has another assignee, ask the user whether to take it over before changing anything;

     ```bash
     youtrack issue assign CMP-1234 <login>
     ```

     If assigning by login fails, apply the YouTrack command `Assignee me` instead:

     ```bash
     youtrack issue command CMP-1234 "Assignee me"
     ```
   - move the issue to the exact `In progress` state value used by the issue's project, for example:

     ```bash
     youtrack issue command CMP-1234 "State In progress"
     ```

   - download any reproducer attachment to a temporary directory outside the repository, such as `/tmp/CMP-1234-reproducer`;
   - unzip or open the reproducer and inspect it for useful reproduction details before invoking the debugging skill.

   If the YouTrack CLI is unavailable, its authentication is not confirmed, or its status check cannot be verified because of a network restriction, follow the Prerequisites section: give the exact fix and stop, or continue without external actions only when the user explicitly declines the prerequisite. Do not use plugins or browser automation as a substitute.
3. Invoke `$evidence-first-bug-debugger` with the issue URL, optional reproducer path, and any user-specified reproduction environment. Let that skill own:
   - opening and interpreting the issue;
   - creating the `CMP-1234` branch from current `origin/jb-main`;
   - proving a focused regression test fails;
   - collecting causal diagnostic evidence;
   - making the smallest supported fix with no major public API changes;
   - rerunning and cleaning up temporary diagnostics and unnecessary comments.
4. Stop if the debugging skill reports an access blocker, unavailable reproduction environment, non-reproducing test, or unresolved root cause, or if the user ends the run without a fix. Do not proceed to PR submission without verified evidence. When the run stops without a fix, return the issue to others by restoring the assignee and State recorded in step 2:

   - if the issue was previously unassigned, remove yourself:

     ```bash
     youtrack issue unassign CMP-1234
     ```

   - if it had a previous assignee, give it back to them:

     ```bash
     youtrack issue command CMP-1234 "Assignee <previous-login>"
     ```

   - move the issue back to its previous State value, typically:

     ```bash
     youtrack issue command CMP-1234 "State Open"
     ```
5. Review the debugger’s final report. Require:
   - the environment actually used;
   - the focused regression test;
   - the initial failure;
   - the causal evidence;
   - the implementation change;
   - whether a public API changed, while omitting API wording from the PR when none did;
   - the successful verification after the fix.
6. If the user explicitly asked only to investigate, deliver the final report and stop.
7. By default, invoke `$submit-github-pr` with the issue URL and any explicit reviewer override. Let that skill own:
   - GitHub CLI, login, scope, and repository-access checks;
   - branch, target, and clean committed-state validation;
   - human author and committer verification, without requiring CLA confirmation;
   - focused, well-formed commits and push, without the YouTrack issue ID in the commit message;
   - filling `.github/PULL_REQUEST_TEMPLATE.md` concisely, without the YouTrack issue ID in the PR title;
   - adding the Bugathon label and event-only reviewer defaults when `$ai-bugathon` applies;
   - requesting the reviewer list supplied by the event overlay or user override;
   - creating and verifying the pull request.
8. After the PR is created and verified, use the YouTrack CLI to move the issue to the exact `Code review` state value used by the issue's project and post a comment. For the multi-line summary, write it to a temporary file first:

   ```bash
   youtrack issue command CMP-1234 "State Code review"
   youtrack issue comment create CMP-1234 --text-file /tmp/CMP-1234-youtrack-comment.md
   ```

   The comment must include:
   - the original reported behavior;
   - the confirmed root cause;
   - the implementation change and why it is the right boundary;
   - the focused regression test and the related suites that were run;
   - the actual verification result and any meaningful environment difference;
   - the pull request URL.
9. Return a compact end-to-end summary containing the issue, confirmed root cause, focused test and result, implementation summary, verification result, and PR URL. Clearly distinguish confirmed findings from hypotheses or environment-limited results.

Do not skip evidence because a likely fix is obvious. Do not submit a PR for an unverified fix or uncommitted work. Do not submit a major public API change. Do not ask the user to repeatedly run tests or paste logs that the skills can obtain directly.

## Invocation

```text
Use $solve-youtrack-issue.
Issue: https://youtrack.example.com/issue/CMP-1234
Reproducer: /Users/your-name/Downloads/customer-reproducer

# Optional reviewer override; Bugathon defaults come from $ai-bugathon:
Reviewers: <github-user-1>, <github-user-2>
```
