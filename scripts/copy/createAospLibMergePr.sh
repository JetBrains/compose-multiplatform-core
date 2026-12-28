#!/bin/bash

## Creates a pull request to the destination branch from a library copy branch,
## filling the title and the description by the established template
## (see PRs #3649 / #3667 / #3725 for the reference).
##
## Every value the script derives is printed for verification before anything is created.
## By default it is a dry run: it prints the resolved data, the PR title and the PR body,
## then asks "Create PR? [y/N]". Pass --create to create without asking (for pipelines).
##
## Usage:
##   ./scripts/copy/createAospLibMergePr.sh --issue CMP-11042 [options]
##
## Usual usage:
##   ./scripts/copy/createAospLibMergePr.sh --issue CMP-11042 --previous-pr 3649 --create
##
## Options:
##   --issue <id>            Required. The YouTrack umbrella task for this merge wave,
##                           e.g. CMP-11042. Used in the "Partially fixes" line and
##                           the "Next steps" line.
##   --previous-pr <N>       The number of the previous merge PR of this library
##                           (e.g. 3649 for compose). Required together with --create:
##                           the automatic search is only allowed when a human reviews
##                           the resolved data and confirms via the "Create PR?" question.
##                           The PR must be the last NON-EMPTY merge: when the previous
##                           merge was empty, use the older one (see PR #3667: the empty
##                           #3457 was skipped in favor of #3419). The script fails if
##                           the given PR is empty.
##   --create                Create the PR without asking. Requires --previous-pr.
##   -h, --help              Print this help.
##
## The script works from anywhere inside the work tree (the repository root,
## scripts/copy, ...) and uses the work tree's current branch, which must be the copy
## branch: integration-copy/<lib>/<hash>/to-<destination-branch>. The destination
## branch is derived from the "to-" suffix of the copy branch name.

set -euo pipefail

# ---------------------------------------------------------------------------
# 0. Check the dependencies
# ---------------------------------------------------------------------------

for tool in git gh jq; do
    if ! command -v "$tool" > /dev/null 2>&1; then
        echo "ERROR: '$tool' is required but not found in PATH." >&2
        exit 1
    fi
done
if ! gh auth status > /dev/null 2>&1; then
    echo "ERROR: gh is not authenticated. Run: gh auth login" >&2
    exit 1
fi

# ---------------------------------------------------------------------------
# 1. Parse the arguments
# ---------------------------------------------------------------------------

TASK=""
CREATE=""
PREVIOUS_PR=""

while [ $# -gt 0 ]; do
    case "$1" in
        --issue) TASK="$2"; shift 2 ;;
        --create) CREATE="1"; shift ;;
        --previous-pr) PREVIOUS_PR="$2"; shift 2 ;;
        -h|--help) grep '^##' "$0" | sed 's/^## \{0,1\}//'; exit 0 ;;
        *) echo "Unknown argument: $1" >&2; exit 1 ;;
    esac
done

if [ -z "$TASK" ]; then
    echo "ERROR: --issue is required, e.g. --issue CMP-11042" >&2
    echo "       Usual usage: ./scripts/copy/createAospLibMergePr.sh --issue CMP-11042 --previous-pr 3649 --create" >&2
    exit 1
fi

if [ -n "$CREATE" ] && [ -z "$PREVIOUS_PR" ]; then
    echo "ERROR: --create requires --previous-pr." >&2
    echo "       The automatic previous-PR search is only allowed when a human reviews" >&2
    echo "       the resolved data and confirms the creation." >&2
    exit 1
fi

YT_LINK="https://youtrack.jetbrains.com/issue/$TASK"

# ---------------------------------------------------------------------------
# 2. Validate the current branch: integration-copy/<lib>/<hash>/to-<destination-branch>
# ---------------------------------------------------------------------------

BRANCH=$(git branch --show-current)
if ! [[ "$BRANCH" =~ ^integration-copy/([a-zA-Z0-9-]+)/([0-9a-f]+)/to-(.+)$ ]]; then
    echo "ERROR: the current branch '$BRANCH' does not look like a copy branch." >&2
    echo "       Check out the copy branch integration-copy/<lib>/<hash>/to-<destination> first." >&2
    exit 1
fi
LIB="${BASH_REMATCH[1]}"
BRANCH_HASH="${BASH_REMATCH[2]}"
BRANCH_BASE="${BASH_REMATCH[3]}"

# The destination branch is derived from the "to-<branch>" suffix. The copy scripts
# may replace the slashes of a branch name with dashes (e.g. "to-release-1.11" for
# release/1.11), so both spellings are checked against the origin branches.
DESTINATION_BRANCH=""
for candidate in "$BRANCH_BASE" "${BRANCH_BASE/-//}"; do
    if git show-ref --verify --quiet "refs/remotes/origin/$candidate"; then
        DESTINATION_BRANCH="$candidate"
        break
    fi
done
if [ -z "$DESTINATION_BRANCH" ]; then
    echo "ERROR: cannot resolve the destination branch from the suffix 'to-$BRANCH_BASE':" >&2
    echo "       neither 'origin/$BRANCH_BASE' nor 'origin/${BRANCH_BASE/-//}' exists." >&2
    exit 1
fi

# ---------------------------------------------------------------------------
# 3. Per-library configuration.
#    PATHSPEC is used in both review commands (and executed for the commit list).
#    RELEASE_NAME is the library name in the release table (androidx.compose.ui for
#    the whole compose group - the release table lists ui).
# ---------------------------------------------------------------------------

case "$LIB" in
    compose)
        PATHSPEC=(compose ':(exclude)compose/material3' ':(exclude)compose/compiler')
        RELEASE_NAME="androidx.compose.ui"
        TITLE_PREFIX="androidx.compose"
        TOML_KEY="androidx.compose" ;;
    compose-material3)
        PATHSPEC=(compose/material3)
        RELEASE_NAME="androidx.compose.material3"
        TITLE_PREFIX="androidx.compose.material3"
        TOML_KEY="androidx.compose.material3" ;;
    compose-material3-adaptive)
        PATHSPEC=(compose/material3/adaptive)
        RELEASE_NAME="androidx.compose.material3.adaptive"
        TITLE_PREFIX="androidx.compose.material3.adaptive"
        TOML_KEY="androidx.compose.material3.adaptive" ;;
    navigation)
        PATHSPEC=(navigation)
        RELEASE_NAME="androidx.navigation"
        TITLE_PREFIX="androidx.navigation"
        TOML_KEY="androidx.navigation" ;;
    navigation3)
        PATHSPEC=(navigation3)
        RELEASE_NAME="androidx.navigation3"
        TITLE_PREFIX="androidx.navigation3"
        TOML_KEY="androidx.navigation3" ;;
    lifecycle)
        PATHSPEC=(lifecycle)
        RELEASE_NAME="androidx.lifecycle"
        TITLE_PREFIX="androidx.lifecycle"
        TOML_KEY="androidx.lifecycle" ;;
    savedstate)
        PATHSPEC=(savedstate)
        RELEASE_NAME="androidx.savedstate"
        TITLE_PREFIX="androidx.savedstate"
        TOML_KEY="androidx.savedstate" ;;
    window)
        PATHSPEC=(window)
        RELEASE_NAME="androidx.window"
        TITLE_PREFIX="androidx.window"
        TOML_KEY="androidx.window" ;;
    annotation)
        PATHSPEC=(annotation)
        RELEASE_NAME="androidx.annotation"
        TITLE_PREFIX="androidx.annotation"
        TOML_KEY="androidx.annotation" ;;
    collection)
        PATHSPEC=(collection)
        RELEASE_NAME="androidx.collection"
        TITLE_PREFIX="androidx.collection"
        TOML_KEY="androidx.collection" ;;
    *)
        echo "ERROR: unknown library token '$LIB' in the branch name." >&2
        echo "       Supported: compose, compose-material3, compose-material3-adaptive," >&2
        echo "       navigation, navigation3, lifecycle, savedstate, window, annotation, collection." >&2
        exit 1 ;;
esac

# The pathspec as a human types it in the review commands.
PATHSPEC_DISPLAY=""
for element in "${PATHSPEC[@]}"; do
    PATHSPEC_DISPLAY="$PATHSPEC_DISPLAY '$element'"
done

# ---------------------------------------------------------------------------
# 4. Find the copy commit ("Copy <lib> from <hash>") and the copy source commit.
#    The copy source commit is the integration commit the folder was copied from;
#    its hash must match the hash embedded in the branch name.
# ---------------------------------------------------------------------------

COPY_LINE=$(git log --first-parent --format="%s" HEAD | grep -m1 "^Copy $LIB from " || true)
if [ -z "$COPY_LINE" ]; then
    echo "ERROR: no 'Copy $LIB from <hash>' commit found on the first-parent chain of $BRANCH." >&2
    echo "       This branch was probably not created by the copy scripts." >&2
    exit 1
fi
COPY_SRC=$(echo "$COPY_LINE" | sed -E "s/^Copy $LIB from ([0-9a-f]+)$/\1/")

if [ "$COPY_SRC" != "$BRANCH_HASH" ]; then
    echo "ERROR: the copy commit says 'from $COPY_SRC' but the branch name says '$BRANCH_HASH'." >&2
    echo "      This branch was probably not created by the copy scripts." >&2
    exit 1
fi

# ---------------------------------------------------------------------------
# 5. Resolve the AOSP release commit from the "(AOSP <hash>)" marker that the
#    integration branch leaves in the copy source commit message.
#    If there is no marker, the branch is not a regular AOSP copy - do not guess.
# ---------------------------------------------------------------------------

COPY_SRC_SUBJECT=$(git log -1 --format=%s "$COPY_SRC")
AOSP_MARKER=$(echo "$COPY_SRC_SUBJECT" | sed -n 's/^(AOSP \([0-9a-f]\{8\}\)).*/\1/p')
if [ -z "$AOSP_MARKER" ]; then
    echo "ERROR: the copy source commit '$COPY_SRC' has no '(AOSP <hash>)' marker." >&2
    echo "       Cannot determine the AOSP release commit; check the branch." >&2
    exit 1
fi
if ! AOSP_SHA=$(git rev-parse "$AOSP_MARKER" 2>/dev/null); then
    echo "ERROR: cannot resolve the AOSP commit '$AOSP_MARKER' in this repository." >&2
    echo "       Fetch the androidx remote and retry." >&2
    exit 1
fi

# ---------------------------------------------------------------------------------------------------------------------------------------------------
# 6. Derive the version from the redirectversions.toml bump commit on this branch
#    (the merge process commits it with the message "<toml key>" = "<version>").
#    If there is no bump commit, the merge process was not completed properly.
# ---------------------------------------------------------------------------

BUMP_LINE=$(git log --format="%H %s" HEAD -- redirectversions.toml \
    | grep -m1 "^.\{40\} \"$TOML_KEY\" = " || true)
if [ -z "$BUMP_LINE" ]; then
    echo "ERROR: no redirectversions.toml bump commit for \"$TOML_KEY\" found on this branch." >&2
    echo "       The merge process requires it; check the branch before creating the PR." >&2
    exit 1
fi
VERSION_COMMIT=$(echo "$BUMP_LINE" | cut -d' ' -f1)
VERSION=$(echo "$BUMP_LINE" | sed -E "s/^[0-9a-f]+ \"$TOML_KEY\" = \"([^\"]+)\"$/\1/")

# ---------------------------------------------------------------------------
# 7. The previous merge PR of this library:
#    - it must be the last NON-EMPTY merge of this library;
#    - its body gives the previous AOSP release commit (review command, item 2);
#    - its head branch name gives the previous copy source (review command, item 3).
# ---------------------------------------------------------------------------

if [ -z "$PREVIOUS_PR" ]; then
    PREVIOUS_PR=$(gh pr list --base "$DESTINATION_BRANCH" --state merged --limit 100 \
        --json number,title --jq "sort_by(-.number) | .[] | select(.title | startswith(\"Merge $TITLE_PREFIX \")) | .number" \
        | head -1)
    if [ -z "$PREVIOUS_PR" ]; then
        echo "ERROR: no merged PR with a title starting with 'Merge $TITLE_PREFIX ' found." >&2
        echo "       Pass the previous merge PR number explicitly: --previous-pr <N>." >&2
        exit 1
    fi
fi

PREV_FILE_COUNT=$(gh pr view "$PREVIOUS_PR" --json files --jq '.files | length')
if [ "$PREV_FILE_COUNT" = "0" ]; then
    echo "ERROR: the previous merge PR #$PREVIOUS_PR is empty (no changed files)." >&2
    echo "       It cannot be used as the reference. Find the last NON-EMPTY merge PR of" >&2
    echo "       this library (see PR #3667 for an example: the empty #3457 was skipped in" >&2
    echo "       favor of the older #3419) and pass it via --previous-pr." >&2
    exit 1
fi

PREV_JSON=$(gh pr view "$PREVIOUS_PR" --json title,body,headRefName)
PREV_TITLE=$(echo "$PREV_JSON" | jq -r '.title')
PREV_HEAD=$(echo "$PREV_JSON" | jq -r '.headRefName')

if ! [[ "$PREV_HEAD" =~ ^integration-copy/([a-zA-Z0-9-]+)/([0-9a-f]+)/to- ]]; then
    echo "ERROR: the previous PR #$PREVIOUS_PR has an unexpected head branch '$PREV_HEAD'." >&2
    echo "       It does not contain a library copy (e.g. the previous merge was empty:" >&2
    echo "       PR #3667 skipped the empty #3457 in favor of the older #3419)." >&2
    echo "       Find the last NON-EMPTY merge PR of this library and pass it via --previous-pr." >&2
    exit 1
fi
PREV_LIB="${BASH_REMATCH[1]}"
PREV_COPY="${BASH_REMATCH[2]}"

if [ "$PREV_LIB" != "$LIB" ]; then
    echo "ERROR: the previous PR #$PREVIOUS_PR belongs to '$PREV_LIB', but this branch copies '$LIB'." >&2
    echo "       Pass the previous merge PR of the same library." >&2
    exit 1
fi

PREV_AOSP=$(echo "$PREV_JSON" | jq -r '.body' | grep -oE '[0-9a-f]{40}' | head -1 || true)
if [ -z "$PREV_AOSP" ]; then
    echo "ERROR: cannot find the AOSP commit in the body of PR #$PREVIOUS_PR." >&2
    echo "       Check that PR; maybe pick another one via --previous-pr." >&2
    exit 1
fi

if ! git merge-base --is-ancestor "$PREV_AOSP" "$AOSP_SHA"; then
    echo "ERROR: the AOSP commit of PR #$PREVIOUS_PR ($PREV_AOSP) is not an ancestor of the" >&2
    echo "       current release commit ($AOSP_SHA). Probably a wrong previous PR." >&2
    exit 1
fi

# ---------------------------------------------------------------------------
# 8. Generate the commit list for the "Review this PR commit-by-commit" block
#    by running the very command the PR will contain.
# ---------------------------------------------------------------------------

COMMIT_LIST=$(git log --first-parent --no-merges --oneline \
    "$PREV_COPY..$COPY_SRC" -- "${PATHSPEC[@]}")

# ---------------------------------------------------------------------------
# 9. Compose the PR title and body
# ---------------------------------------------------------------------------

TITLE="Merge $TITLE_PREFIX $VERSION"

BODY_FILE=$(mktemp)
{
    echo "Partially fixes [$TASK]($YT_LINK)"
    echo ""
    echo "\`\`\`"
    echo "$RELEASE_NAME"
    echo "$VERSION	$AOSP_SHA	TODO-release-date"
    echo "\`\`\`"
    echo ""
    echo "## Review"
    echo ""
    echo "1. Review that the copy commit contains the correct Jetpack commit merged"
    echo ""
    echo "2. Check that AOSP contains changes:"
    echo '```'
    echo "# first commit - the previous AOSP commit"
    echo "# second commit - the current AOSP commit"
    echo "git log --oneline $PREV_AOSP..$AOSP_SHA --$PATHSPEC_DISPLAY"
    echo '```'
    echo ""
    echo "3. Review this PR commit-by-commit. The copy commit contains these commits:"
    echo '```'
    echo "# first commit - the previous copied commit"
    echo "# second commit - the current copied commit"
    echo "git log --first-parent --no-merges --oneline $PREV_COPY..$COPY_SRC --$PATHSPEC_DISPLAY"
    echo '```'
    echo "The list:"
    if [ -n "$COMMIT_LIST" ]; then
        echo "$COMMIT_LIST"
    else
        echo "<!-- WARNING: the command above produced no commits. Check the previous PR choice:"
        echo "     when the previous merge was empty, use an older PR (see PR #3667). -->"
    fi
    echo ""
    echo "4. Review \"Next steps\" tasks created: $YT_LINK"
    echo ""
    echo "See the previous merge: #$PREVIOUS_PR"
    echo ""
    echo "## Testing"
    echo ""
    echo "TODO: add the TeamCity snapshot build link"
    echo ""
    echo "## Release Notes"
    echo "N/A"
} > "$BODY_FILE"

# ---------------------------------------------------------------------------
# 10. Dry run: print everything that was derived and the composed PR
# ---------------------------------------------------------------------------

cat << EOF
=== Resolved data ===
Library:               $LIB ($TITLE_PREFIX)
Destination branch:    $DESTINATION_BRANCH (from the 'to-$BRANCH_BASE' suffix)
Copy branch:           $BRANCH
Copy source commit:    $COPY_SRC ($COPY_LINE)
AOSP release commit:   $AOSP_SHA (resolved '$AOSP_MARKER')
Version:               $VERSION (from redirectversions.toml commit $VERSION_COMMIT)
Previous PR:           #$PREVIOUS_PR "$PREV_TITLE"
  previous AOSP:       $PREV_AOSP (from the PR body)
  previous copy source: $PREV_COPY (from the PR head branch)
Review list:           $(printf '%s' "$COMMIT_LIST" | grep -c . || true) commits

=== PR title ===
$TITLE

=== PR body ===
EOF
cat "$BODY_FILE"

# ---------------------------------------------------------------------------
# 11. Create the PR (ask first unless --create)
# ---------------------------------------------------------------------------

if [ -z "$CREATE" ]; then
    if [ ! -t 0 ]; then
        echo "" >&2
        echo "Dry run finished (no TTY and no --create: the PR is NOT created)." >&2
        exit 0
    fi
    echo ""
    read -r -p "Create PR? [y/N] " ANSWER
    if [ "$ANSWER" != "y" ] && [ "$ANSWER" != "Y" ]; then
        echo "Aborted, the PR is not created."
        exit 0
    fi
fi

# The branch must be pushed and up to date: the PR is created from origin.
if ! git rev-parse --verify --quiet "origin/$BRANCH" > /dev/null; then
    echo "ERROR: origin/$BRANCH does not exist. Push the branch first: git push origin $BRANCH" >&2
    exit 1
fi
HEAD_SHA=$(git rev-parse HEAD)
ORIGIN_SHA=$(git rev-parse "origin/$BRANCH")
if [ "$HEAD_SHA" != "$ORIGIN_SHA" ]; then
    echo "ERROR: origin/$BRANCH ($ORIGIN_SHA) is not the same as HEAD ($HEAD_SHA)." >&2
    echo "       Push the branch first: git push origin $BRANCH" >&2
    exit 1
fi

gh pr create --base "$DESTINATION_BRANCH" --head "$BRANCH" --title "$TITLE" --body-file "$BODY_FILE"
echo ""
echo "NOTE: the release block contains 'TODO-release-date' - replace it with the date from"
echo "      the AOSP release table, and replace the TeamCity TODO with the build link"
