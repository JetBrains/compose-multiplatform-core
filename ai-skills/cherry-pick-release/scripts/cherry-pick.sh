#!/usr/bin/env bash
#
# cherry-pick.sh — deterministic cherry-pick of a merged GitHub PR onto a release branch.
#
# Works in any checkout whose 'origin' points at JetBrains/compose-multiplatform-core or
# JetBrains/compose-multiplatform (branch conventions are the same in both). The source PR may be
# merged into any branch (usually the default one); only its merge commit is required.
#
# Subcommands:
#   detect-release                        print the latest release/<X.Y> branch on origin
#   order <pr-id>...                      print PR ids sorted by merge date (oldest first) — a
#                                         best-effort helper, not a strict requirement
#   start [--force] <release> <pr-id>     stash local changes, branch from <release>, cherry-pick the
#                                         PR's squashed merge commit, push, open a PR reviewed by the
#                                         [ORG] Compose Multiplatform QA team
#   continue                              finish a cherry-pick paused on conflicts (user resolved them)
#   abort                                 abort a paused cherry-pick and restore the worktree
#   status                                show the in-progress cherry-pick state, if any
#
# Exit codes:
#   0  success
#   1  error
#   2  paused on conflicts — the user resolves them, then the agent runs `continue`
#   3  needs a user decision — stop, show the reason, ask how to proceed
#      (`start --force` overrides the duplicate/already-applied checks)
#
# Conventions:
#   - cherry-pick branch: <git user.name>/cherry-pick-<PR id>, e.g. andrei.salavei/cherry-pick-3767
#   - the PR's squashed merge commit is picked as-is; the commit message is kept untouched
#   - new PR title: "[Cherry-pick] <original title> (#<PR id>)"
#   - new PR body: the original PR body, verbatim
#   - reviewer team: [ORG] Compose Multiplatform QA (slug: org-compose-multiplatform-qa)

set -euo pipefail

EXIT_OK=0
EXIT_ERROR=1
EXIT_CONFLICT=2
EXIT_DECISION=3

MAIN_BRANCH=""
QA_TEAM="JetBrains/org-compose-multiplatform-qa"

# --- runtime state (set by `start`, persisted in the state file, re-read by continue/abort/status) ---
PR=""
RELEASE=""
CHERRY_BRANCH=""
ORIG_BRANCH=""
ORIG_SHA=""
STASHED="0"
TITLE=""
MERGE_OID=""

die()      { printf 'ERROR: %s\n' "$*" >&2; exit "$EXIT_ERROR"; }
decision() { printf 'DECISION: %s\n' "$*" >&2; exit "$EXIT_DECISION"; }
info()     { printf '%s\n' "$*"; }

# --- locate the repository -----------------------------------------------------

REPO_ROOT="$(git rev-parse --show-toplevel 2>/dev/null)" || die "Not inside a git repository."
cd "$REPO_ROOT"
GIT_DIR="$(cd "$(git rev-parse --git-dir)" && pwd)"
STATE_FILE="$GIT_DIR/cherry-pick-release.state"
BODY_FILE="$GIT_DIR/cherry-pick-release.body"

REMOTE_URL="$(git remote get-url origin 2>/dev/null)" || die "No 'origin' remote is configured."
REPO="$(printf '%s' "$REMOTE_URL" | sed -E 's#.*github\.com[:/]##' | sed -E 's#\.git$##')"

gh auth status >/dev/null 2>&1 || die "gh CLI is not authenticated — run 'gh auth login' first."

# Default branch of the target repo (jb-main for compose-multiplatform-core, master for
# compose-multiplatform) — only used as a heuristic in the duplicate check; the cherry-picked
# PR itself may be merged into any branch.
MAIN_BRANCH="$(gh repo view "$REPO" --json defaultBranchRef --jq '.defaultBranchRef.name' 2>/dev/null || true)"
[ -n "$MAIN_BRANCH" ] || MAIN_BRANCH="jb-main"

# The body file is only meaningful while a run is in progress; remove it on any exit
# that is not a pause (state file present = in progress).
cleanup_body() { [ -f "$STATE_FILE" ] || rm -f "$BODY_FILE" 2>/dev/null || true; }
trap cleanup_body EXIT

# --- state helpers ---------------------------------------------------------------

write_state() {
  : > "$STATE_FILE"
  printf 'PR=%s\n'           "$PR"           >> "$STATE_FILE"
  printf 'RELEASE=%s\n'      "$RELEASE"      >> "$STATE_FILE"
  printf 'CHERRY_BRANCH=%s\n' "$CHERRY_BRANCH" >> "$STATE_FILE"
  printf 'ORIG_BRANCH=%s\n'  "$ORIG_BRANCH"  >> "$STATE_FILE"
  printf 'ORIG_SHA=%s\n'     "$ORIG_SHA"     >> "$STATE_FILE"
  printf 'STASHED=%s\n'      "$STASHED"      >> "$STATE_FILE"
  printf 'TITLE=%s\n'        "$TITLE"        >> "$STATE_FILE"
  printf 'MERGE_OID=%s\n'    "$MERGE_OID"    >> "$STATE_FILE"
}

state_get() { sed -n "s/^$1=//p" "$STATE_FILE" | head -n 1; }

read_state() {
  PR="$(state_get PR)"
  RELEASE="$(state_get RELEASE)"
  CHERRY_BRANCH="$(state_get CHERRY_BRANCH)"
  ORIG_BRANCH="$(state_get ORIG_BRANCH)"
  ORIG_SHA="$(state_get ORIG_SHA)"
  STASHED="$(state_get STASHED)"
  TITLE="$(state_get TITLE)"
  MERGE_OID="$(state_get MERGE_OID)"
}

# --- worktree helpers -------------------------------------------------------------

worktree_dirty() { [ -n "$(git status --porcelain)" ]; }

restore_worktree() {
  # ORIG_BRANCH is the literal "HEAD" when the run started detached — then only the SHA is usable
  if [ "$ORIG_BRANCH" = "HEAD" ]; then
    git checkout --quiet "$ORIG_SHA" >/dev/null 2>&1 \
      || printf 'WARNING: could not return to %s — check the repository state manually.\n' "$ORIG_SHA" >&2
  else
    git checkout --quiet "$ORIG_BRANCH" >/dev/null 2>&1 \
      || git checkout --quiet "$ORIG_SHA" >/dev/null 2>&1 \
      || printf 'WARNING: could not return to %s — check the repository state manually.\n' "$ORIG_BRANCH" >&2
  fi
  if [ "$STASHED" = "1" ]; then
    # --index restores staged files as staged (a plain pop would lose the staging)
    git stash pop --index >/dev/null 2>&1 \
      || { git stash pop >/dev/null 2>&1 \
           && printf 'WARNING: changes were restored, but the staged/unstaged split was lost.\n' >&2 \
           || printf 'WARNING: git stash pop failed — your changes are preserved, see "git stash list".\n' >&2; }
  fi
}

# used only for failures that happen after the stash but before the state file is meaningful
restore_and_die() {
  restore_worktree
  rm -f "$STATE_FILE" "$BODY_FILE"
  die "$*"
}

# --- metadata ---------------------------------------------------------------------

fetch_pr_metadata() {
  local state
  state="$(gh pr view "$PR" --repo "$REPO" --json state --jq '.state' 2>/dev/null)" \
    || die "PR #$PR not found in $REPO."
  [ "$state" = "MERGED" ] \
    || decision "PR #$PR is not merged (state: $state). Ask the user how to proceed."
  MERGE_OID="$(gh pr view "$PR" --repo "$REPO" --json mergeCommit --jq '.mergeCommit.oid // ""' 2>/dev/null)"
  [ -n "$MERGE_OID" ] || die "PR #$PR has no merge commit."
  TITLE="$(gh pr view "$PR" --repo "$REPO" --json title --jq '.title' 2>/dev/null)"
  [ -n "$TITLE" ] || die "PR #$PR has an empty title."
  gh pr view "$PR" --repo "$REPO" --json body --jq '.body // ""' > "$BODY_FILE" 2>/dev/null
}

# --- duplicate / safety checks (skipped with --force) -------------------------------

check_duplicates() {
  local force="$1"
  [ "$force" = "1" ] && return 0

  if git merge-base --is-ancestor "$MERGE_OID" "origin/$RELEASE" >/dev/null 2>&1; then
    decision "PR #$PR: its merge commit ${MERGE_OID:0:10} is already reachable from origin/$RELEASE — the change is already applied there."
  fi

  local dup
  dup="$(git log "origin/$RELEASE" --not "origin/$MAIN_BRANCH" --fixed-strings --grep="(#$PR)" --format='%h %s' 2>/dev/null | head -n 1 || true)"
  if [ -n "$dup" ]; then
    decision "PR #$PR looks already cherry-picked to $RELEASE — found on that branch: $dup"
  fi

  local dup_pr
  dup_pr="$(gh pr list --repo "$REPO" --state all --search "\"(#$PR)\" in:title base:$RELEASE" --json number --jq '.[0].number // ""' 2>/dev/null || true)"
  if [ -n "$dup_pr" ]; then
    decision "PR #$PR already has a cherry-pick PR #$dup_pr targeting $RELEASE."
  fi

  if git show-ref --verify --quiet "refs/remotes/origin/$CHERRY_BRANCH" 2>/dev/null; then
    decision "Branch '$CHERRY_BRANCH' already exists on origin — a cherry-pick of PR #$PR may already be in flight."
  fi
}

check_local_release_diverged() {
  local force="$1"
  [ "$force" = "1" ] && return 0
  git show-ref --verify --quiet "refs/heads/$RELEASE" 2>/dev/null || return 0
  local ahead
  ahead="$(git rev-list --count "origin/$RELEASE..refs/heads/$RELEASE" 2>/dev/null || echo 0)"
  if [ "$ahead" != "0" ]; then
    decision "Local branch '$RELEASE' is $ahead commit(s) ahead of origin/$RELEASE — checking it out would move it. Ask the user, or rerun with --force."
  fi
}

# --- publish: push + create the PR ---------------------------------------------------

publish_pr() {
  local pr_title pr_url
  pr_title="[Cherry-pick] $TITLE (#$PR)"
  git push --quiet -u origin "$CHERRY_BRANCH" \
    || die "git push failed. The cherry-pick is intact on local branch '$CHERRY_BRANCH' — fix the problem and run 'continue' (or 'abort' to discard)."
  pr_url="$(gh pr create --repo "$REPO" --base "$RELEASE" --head "$CHERRY_BRANCH" \
    --title "$pr_title" --body-file "$BODY_FILE" --reviewer "$QA_TEAM")" \
    || die "gh pr create failed. The branch is pushed as '$CHERRY_BRANCH' — fix the problem and run 'continue' (or 'abort' to discard)."
  info "CREATED_PR: $pr_url"
  restore_worktree
  rm -f "$STATE_FILE" "$BODY_FILE"
  git branch --quiet -D "$CHERRY_BRANCH" >/dev/null 2>&1 || true
  info "DONE: PR #$PR cherry-picked to $RELEASE"
}

# --- subcommands ----------------------------------------------------------------------

cmd_detect_release() {
  git fetch --quiet --prune origin '+refs/heads/release/*:refs/remotes/origin/release/*'
  local latest
  latest="$(git for-each-ref --format='%(refname:short)' refs/remotes/origin/release \
    | sed 's#^origin/release/##' \
    | grep -E '^[0-9]+\.[0-9]+$' \
    | LC_ALL=C sort -t . -k 1,1n -k 2,2n \
    | tail -n 1 || true)"
  [ -n "$latest" ] || die "No release/<X.Y> branches found on origin."
  printf 'release/%s\n' "$latest"
}

cmd_order() {
  [ $# -ge 1 ] || die "Usage: order <pr-id>..."
  local merged="" unmerged=0 id out state merged_at
  for id in "$@"; do
    out="$(gh pr view "$id" --repo "$REPO" --json state,mergedAt --jq '.state + " " + (.mergedAt // "none")' 2>/dev/null)" \
      || die "PR #$id not found in $REPO."
    state="${out%% *}"
    merged_at="${out#* }"
    if [ "$state" = "MERGED" ]; then
      merged+="$merged_at $id"$'\n'
    else
      printf 'WARNING: PR #%s is not merged (state: %s) — it will NOT be cherry-picked.\n' "$id" "$state" >&2
      unmerged=$((unmerged + 1))
    fi
  done
  printf '%s' "$merged" | LC_ALL=C sort -k 1,1 | awk 'NF { print $2 }'
  [ "$unmerged" -eq 0 ] || decision "$unmerged of the PRs are not merged. Ask the user which ones to skip."
}

cmd_start() {
  local force=0
  if [ "${1:-}" = "--force" ]; then force=1; shift; fi
  [ $# -eq 2 ] || die "Usage: start [--force] <release-branch> <pr-id>"
  RELEASE="$1"
  PR="$2"
  case "$PR" in ''|*[!0-9]*) die "PR id must be a number, got '$PR'";; esac

  if [ -f "$STATE_FILE" ]; then
    die "A cherry-pick is already in progress — run 'status', 'continue' or 'abort' first."
  fi
  rm -f "$BODY_FILE"

  fetch_pr_metadata
  git fetch --quiet origin

  git show-ref --verify --quiet "refs/remotes/origin/$RELEASE" \
    || die "Release branch '$RELEASE' does not exist on origin."

  # branch prefix from git user.name: "Andrei Salavei" -> "andrei.salavei"
  local user_name user_slug
  user_name="$(git config user.name 2>/dev/null || true)"
  user_name="$(printf '%s' "$user_name" | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//')"
  [ -n "$user_name" ] || die "git config user.name is not set — cannot build the cherry-pick branch name."
  user_slug="$(printf '%s' "$user_name" | tr '[:upper:]' '[:lower:]' | sed -E 's/[[:space:]]+/./g')"
  CHERRY_BRANCH="$user_slug/cherry-pick-$PR"

  check_duplicates "$force"
  check_local_release_diverged "$force"

  # --- from here on the worktree is modified; every failure must restore it -------------
  ORIG_BRANCH="$(git rev-parse --abbrev-ref HEAD)"
  ORIG_SHA="$(git rev-parse HEAD)"
  STASHED="0"
  if worktree_dirty; then
    git stash push --include-untracked --message "cherry-pick-release-skill" >/dev/null
    STASHED="1"
    info "Stashed local changes."
  fi

  git checkout --quiet -B "$RELEASE" "origin/$RELEASE" \
    || restore_and_die "Failed to update local '$RELEASE' to origin/$RELEASE."
  git checkout --quiet -B "$CHERRY_BRANCH" "origin/$RELEASE" \
    || restore_and_die "Failed to create branch '$CHERRY_BRANCH' from origin/$RELEASE."

  write_state

  if git cherry-pick "$MERGE_OID"; then
    publish_pr
    exit "$EXIT_OK"
  fi

  if [ -n "$(git diff --name-only --diff-filter=U 2>/dev/null)" ]; then
    info ""
    info "CONFLICT: cherry-pick of PR #$PR ('$TITLE') onto $RELEASE needs manual resolution."
    info "Conflicted files:"
    git diff --name-only --diff-filter=U | sed 's/^/  - /'
    info ""
    info "Resolve the conflicts in the working tree, then tell the agent to 'continue'."
    info "To discard this cherry-pick, tell the agent to 'abort'."
    exit "$EXIT_CONFLICT"
  fi

  git cherry-pick --abort >/dev/null 2>&1 || true
  restore_worktree
  rm -f "$STATE_FILE" "$BODY_FILE"
  decision "Cherry-pick of PR #$PR onto $RELEASE failed without conflicts (most likely the change is already applied). Ask the user how to proceed."
}

cmd_continue() {
  [ -f "$STATE_FILE" ] || die "No cherry-pick is in progress — nothing to continue."
  read_state

  local current unmerged
  current="$(git rev-parse --abbrev-ref HEAD)"
  [ "$current" = "$CHERRY_BRANCH" ] \
    || die "Expected to be on '$CHERRY_BRANCH' but HEAD is '$current'. Resolve manually or run 'abort'."

  unmerged="$(git diff --name-only --diff-filter=U 2>/dev/null || true)"
  if [ -n "$unmerged" ]; then
    # paths whose working-tree copy still contains conflict markers are genuinely unresolved;
    # the rest were fixed but possibly not staged yet — `git add -A` below stages them
    local unresolved=""
    local f
    while IFS= read -r f; do
      if grep -q '^<<<<<<<' "$f" 2>/dev/null; then
        unresolved+="$f"$'\n'
      fi
    done <<< "$unmerged"
    if [ -n "$unresolved" ]; then
      printf 'These files still contain conflict markers:\n' >&2
      printf '%s' "$unresolved" | sed 's/^/  - /' >&2
      die "Fix them, then run 'continue' again."
    fi
    info "Conflict files are fixed; staging them."
  fi

  if [ -f "$GIT_DIR/CHERRY_PICK_HEAD" ]; then
    git add -A
    if ! GIT_EDITOR=true git cherry-pick --continue; then
      die "'git cherry-pick --continue' failed. Fix the repository state and re-run 'continue', or run 'abort'."
    fi
  else
    if worktree_dirty; then
      die "No cherry-pick is in progress but the worktree is dirty. Clean it up and re-run 'continue', or run 'abort'."
    fi
    info "No cherry-pick is in progress — the commit is already in place; publishing."
  fi

  publish_pr
  exit "$EXIT_OK"
}

cmd_abort() {
  [ -f "$STATE_FILE" ] || die "No cherry-pick is in progress — nothing to abort."
  read_state
  git cherry-pick --abort >/dev/null 2>&1 || true
  restore_worktree
  rm -f "$STATE_FILE" "$BODY_FILE"
  git branch --quiet -D "$CHERRY_BRANCH" >/dev/null 2>&1 || true
  if [ "$ORIG_BRANCH" = "HEAD" ]; then
    info "Aborted cherry-pick of PR #$PR; worktree restored to detached HEAD at ${ORIG_SHA:0:10}."
  else
    info "Aborted cherry-pick of PR #$PR; worktree restored to '$ORIG_BRANCH'."
  fi
}

cmd_status() {
  if [ ! -f "$STATE_FILE" ]; then
    info "No cherry-pick in progress."
    exit "$EXIT_OK"
  fi
  read_state
  info "Cherry-pick in progress:"
  info "  PR: #$PR — $TITLE"
  info "  target release branch: $RELEASE"
  info "  cherry-pick branch: $CHERRY_BRANCH (was on: $ORIG_BRANCH, stashed: $STASHED)"
  if [ -f "$GIT_DIR/CHERRY_PICK_HEAD" ]; then
    info "  state: paused on CONFLICTS — user resolves, then run 'continue' (or 'abort')"
  else
    info "  state: no cherry-pick in progress — run 'continue' to publish (or 'abort')"
  fi
}

usage() {
  sed -n '2,30p' "$0" | sed 's/^# \{0,1\}//'
  exit "$EXIT_ERROR"
}

case "${1:-}" in
  detect-release) shift; cmd_detect_release "$@" ;;
  order)          shift; cmd_order "$@" ;;
  start)          shift; cmd_start "$@" ;;
  continue)       shift; cmd_continue "$@" ;;
  abort)          shift; cmd_abort "$@" ;;
  status)         shift; cmd_status "$@" ;;
  *)              usage ;;
esac
