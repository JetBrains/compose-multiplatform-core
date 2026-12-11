#!/usr/bin/env kotlin
/*
 * cherry-pick.main.kts — deterministic cherry-pick of a merged GitHub PR onto a release branch.
 *
 * Run with the Kotlin CLI (https://kotlinlang.org/docs/command-line.html), from anywhere inside the repo:
 *   kotlin cherry-pick.main.kts <subcommand> [options] [args]
 *
 * Works in any checkout of JetBrains/compose-multiplatform-core or JetBrains/compose-multiplatform
 * (branch conventions are the same in both). Used by the `cherry-pick-release` AI skill.
 * Requires `git` and an authenticated `gh` CLI.
 *
 * Subcommands:
 *   detect-release                  print the latest release/<X.Y> branch of the remote
 *   order <pr-id>...                print PR ids sorted by merge date (oldest first) — a
 *                                   best-effort helper, not a strict requirement
 *   start [options] <release> <pr-id>
 *                                   stash local changes, branch from <release>, cherry-pick the PR's
 *                                   squashed merge commit, push, open a PR reviewed by the
 *                                   [ORG] Compose Multiplatform QA team
 *   commit-conflicts                commit a cherry-pick paused on conflicts as it is (with the
 *                                   conflict markers, original message and author), so that the
 *                                   resolution can be made as a separate commit; then resolve the
 *                                   listed files and run `continue`
 *   continue                        finish a cherry-pick paused on conflicts (resolved by the user,
 *                                   or after `commit-conflicts`: commit the resolution separately)
 *   abort                           abort a paused cherry-pick and restore the worktree
 *   status                          show the in-progress cherry-pick state, if any
 *
 * Options of `start`:
 *   --force                         skip the "already cherry-picked" checks
 *   --on-conflict=stop|draft        stop (default): pause with exit code 2 so a human resolves the
 *                                   conflicts and runs `continue`;
 *                                   draft: commit the conflict markers as they are, open the PR as a
 *                                   Draft and list the conflicted files in a PR comment (exit code 4)
 *
 * Global option (any subcommand):
 *   --remote=<name>                 git remote pointing at the JetBrains repository. Default: the
 *                                   CHERRY_PICK_REMOTE environment variable, otherwise the single
 *                                   remote whose URL points at JetBrains/compose-multiplatform(-core)
 *
 * Exit codes:
 *   0  success
 *   1  error
 *   2  paused on conflicts — the user resolves them, then the agent runs `continue`
 *   3  needs a user decision — stop, show the reason, ask how to proceed
 *      (`start --force` overrides the duplicate/already-applied checks)
 *   4  conflicts committed with markers, Draft PR created (`--on-conflict=draft`)
 *
 * Machine-readable output lines (stdout): `CREATED_PR: <url>`, `CONFLICTED_FILE: <path>`.
 *
 * Conventions:
 *   - cherry-pick branch: <prefix>/cherry-pick-<PR id>, e.g. andrei.salavei/cherry-pick-3767
 *   - the PR's squashed merge commit is picked as-is; the commit message and author are kept untouched
 *   - new PR title: "[Cherry-pick] <original title> (#<PR id>)"
 *   - new PR body: the original PR body, verbatim
 *   - reviewer team: [ORG] Compose Multiplatform QA (slug: org-compose-multiplatform-qa)
 */

import java.io.File
import java.util.Properties
import kotlin.system.exitProcess

val EXIT_OK = 0
val EXIT_ERROR = 1
val EXIT_CONFLICT = 2
val EXIT_DECISION = 3
val EXIT_DRAFT_WITH_CONFLICTS = 4

val QA_TEAM = "JetBrains/org-compose-multiplatform-qa"
val STASH_MESSAGE = "cherry-pick-release-skill"
val JETBRAINS_REPO_URL = Regex(
    """^(https://|ssh://git@|git@)github\.com[:/]JetBrains/compose-multiplatform(-core)?(\.git)?/?$""",
    RegexOption.IGNORE_CASE
)

class ScriptExit(val code: Int) : RuntimeException()

fun info(message: String) = println(message)
fun warn(message: String) = System.err.println("WARNING: $message")
fun die(message: String): Nothing {
    System.err.println("ERROR: $message")
    throw ScriptExit(EXIT_ERROR)
}
fun decision(message: String): Nothing {
    System.err.println("DECISION: $message")
    throw ScriptExit(EXIT_DECISION)
}

// --- process helpers --------------------------------------------------------------------

class ExecResult(val code: Int, val out: String, val err: String) {
    val ok get() = code == 0
}

var workDir: File = File(".").absoluteFile

/** Runs a command, capturing its output. */
fun exec(vararg cmd: String, stdin: String? = null): ExecResult {
    val process = ProcessBuilder(*cmd).directory(workDir).start()
    if (stdin != null) process.outputStream.bufferedWriter().use { it.write(stdin) }
    else process.outputStream.close()
    val err = StringBuilder()
    val errThread = Thread { err.append(process.errorStream.bufferedReader().readText()) }.apply { start() }
    val out = process.inputStream.bufferedReader().readText()
    errThread.join()
    return ExecResult(process.waitFor(), out.trimEnd('\n'), err.toString().trimEnd('\n'))
}

/** Runs a command with its output streamed to the console. */
fun execVisible(vararg cmd: String, env: Map<String, String> = emptyMap()): Boolean {
    val pb = ProcessBuilder(*cmd).directory(workDir).inheritIO()
    pb.environment().putAll(env)
    return pb.start().waitFor() == 0
}

fun git(vararg args: String) = exec("git", *args)
fun gitOk(vararg args: String) = git(*args).ok
fun gitOut(vararg args: String, error: String): String {
    val r = git(*args)
    if (!r.ok) die("$error\n${r.err}")
    return r.out
}

fun gh(vararg args: String, stdin: String? = null) = exec("gh", *args, stdin = stdin)

// --- arguments ----------------------------------------------------------------------------

val positional = mutableListOf<String>()
val options = mutableMapOf<String, String>()
for (arg in args) {
    if (arg.startsWith("--")) {
        val name = arg.removePrefix("--").substringBefore('=')
        val value = if ('=' in arg) arg.substringAfter('=') else "true"
        options[name] = value
    } else {
        positional += arg
    }
}

// --- repository context (initialized lazily: `usage` must work outside a repo) --------------

lateinit var gitDir: File
lateinit var stateFile: File
lateinit var bodyFile: File
lateinit var remote: String
lateinit var repo: String
val mainBranch: String by lazy {
    // Default branch of the target repo (jb-main / master) — only a heuristic in the duplicate check.
    gh("repo", "view", repo, "--json", "defaultBranchRef", "--jq", ".defaultBranchRef.name")
        .takeIf { it.ok && it.out.isNotBlank() }?.out ?: "jb-main"
}

fun resolveRemote(): String {
    val requested = options["remote"] ?: System.getenv("CHERRY_PICK_REMOTE")?.takeIf { it.isNotBlank() }
    if (requested != null) {
        if (!gitOk("remote", "get-url", requested)) die("Remote '$requested' is not configured.")
        return requested
    }
    // a paused run keeps using the remote it was started with
    if (stateFile.exists()) loadState().remote.takeIf { it.isNotEmpty() }?.let { return it }
    val matches = git("remote", "-v").out.lineSequence()
        .map { it.split(Regex("\\s+")) }
        .filter { it.size >= 3 && it[2] == "(fetch)" && JETBRAINS_REPO_URL.matches(it[1]) }
        .map { it[0] }
        .distinct()
        .toList()
    return when (matches.size) {
        1 -> matches.single()
        0 -> die("No remote points at JetBrains/compose-multiplatform(-core). Add one, or pass --remote=<name> / set CHERRY_PICK_REMOTE.")
        else -> die("Several remotes point at the JetBrains repo: ${matches.joinToString()}. Pass --remote=<name> or set CHERRY_PICK_REMOTE.")
    }
}

fun initRepository() {
    val root = git("rev-parse", "--show-toplevel").takeIf { it.ok }?.out ?: die("Not inside a git repository.")
    workDir = File(root)
    gitDir = File(gitOut("rev-parse", "--absolute-git-dir", error = "Cannot locate the git directory."))
    stateFile = File(gitDir, "cherry-pick-release.state")
    bodyFile = File(gitDir, "cherry-pick-release.body")
    remote = resolveRemote()
    repo = gitOut("remote", "get-url", remote, error = "Cannot read the URL of '$remote'.")
        .replace(Regex("^.*github\\.com[:/]", RegexOption.IGNORE_CASE), "")
        .removeSuffix("/").removeSuffix(".git")
    if (!exec("gh", "auth", "status").ok) die("gh CLI is not authenticated — run 'gh auth login' first.")
}

// --- state ---------------------------------------------------------------------------------

class State(
    val pr: String,
    val release: String,
    val cherryBranch: String,
    val origBranch: String,
    val origSha: String,
    /** SHA of the stash entry holding the user's local changes, empty when nothing was stashed. */
    val stashSha: String,
    val title: String,
    val mergeOid: String,
    val remote: String,
    /** Set by `commit-conflicts`: the files committed with conflict markers, newline-separated. */
    var conflictFiles: String = "",
    /** Set by `commit-conflicts`: the commit holding the conflict markers. */
    var conflictCommit: String = "",
) {
    fun save() {
        val p = Properties()
        p["PR"] = pr; p["RELEASE"] = release; p["CHERRY_BRANCH"] = cherryBranch
        p["ORIG_BRANCH"] = origBranch; p["ORIG_SHA"] = origSha; p["STASH_SHA"] = stashSha
        p["TITLE"] = title; p["MERGE_OID"] = mergeOid
        p["REMOTE"] = remote; p["CONFLICT_FILES"] = conflictFiles; p["CONFLICT_COMMIT"] = conflictCommit
        stateFile.outputStream().use { p.store(it, "cherry-pick-release in progress") }
    }
}

fun loadState(): State {
    val p = Properties().apply { stateFile.inputStream().use { load(it) } }
    fun get(key: String) = p.getProperty(key, "")
    return State(
        get("PR"), get("RELEASE"), get("CHERRY_BRANCH"), get("ORIG_BRANCH"), get("ORIG_SHA"),
        get("STASH_SHA"), get("TITLE"), get("MERGE_OID"), get("REMOTE"),
        get("CONFLICT_FILES"), get("CONFLICT_COMMIT")
    )
}

fun clearState() {
    stateFile.delete()
    bodyFile.delete()
}

// --- worktree helpers ----------------------------------------------------------------------

fun worktreeDirty() = git("status", "--porcelain").out.isNotBlank()

/** Returns the SHA of the created stash entry, or "" when there was nothing to stash. */
fun stashLocalChanges(): String {
    if (!worktreeDirty()) return ""
    if (!gitOk("stash", "push", "--include-untracked", "--message", STASH_MESSAGE)) die("git stash failed.")
    info("Stashed local changes.")
    return gitOut("rev-parse", "stash@{0}", error = "Cannot read the created stash entry.")
}

/**
 * The stash stack is shared by all worktrees of the repository, so the entry is found by its SHA
 * rather than assumed to be on top.
 */
fun restoreStash(stashSha: String) {
    if (stashSha.isEmpty()) return
    val entry = git("stash", "list", "--format=%H %gd").out.lineSequence()
        .map { it.split(' ', limit = 2) }
        .firstOrNull { it.size == 2 && it[0] == stashSha }?.get(1)
    if (entry == null) {
        warn("The stash entry $stashSha with your local changes is gone — check 'git stash list'.")
        return
    }
    if (gitOk("stash", "apply", "--index", stashSha) || gitOk("stash", "apply", stashSha).also {
            if (it) warn("Changes were restored, but the staged/unstaged split was lost.")
        }) {
        git("stash", "drop", "--quiet", entry)
    } else {
        warn("git stash apply failed — your changes are preserved in '$entry' (see 'git stash list').")
    }
}

fun restoreWorktree(state: State) {
    // origBranch is the literal "HEAD" when the run started detached — then only the SHA is usable
    val back = if (state.origBranch == "HEAD") gitOk("checkout", "--quiet", state.origSha)
    else gitOk("checkout", "--quiet", state.origBranch) || gitOk("checkout", "--quiet", state.origSha)
    if (!back) warn("Could not return to ${state.origBranch} (${state.origSha}) — check the repository state manually.")
    restoreStash(state.stashSha)
}

fun conflictedFiles(): List<String> =
    git("diff", "--name-only", "--diff-filter=U").out.lines().filter { it.isNotBlank() }

/** Paths whose working-tree copy still contains conflict markers. */
fun filesWithMarkers(paths: List<String>): List<String> = paths.filter { path ->
    File(workDir, path).takeIf { it.isFile }?.useLines { lines ->
        lines.any { it.startsWith("<<<<<<< ") || it.startsWith(">>>>>>> ") || it == "<<<<<<<" || it == ">>>>>>>" }
    } == true
}

/** Commits the paused cherry-pick as it is: conflict markers included, original message and author (-C). */
fun commitConflictMarkers(mergeOid: String) {
    if (!gitOk("add", "-A") || !gitOk("commit", "--quiet", "--no-verify", "-C", mergeOid)) {
        die("Failed to commit the conflicted cherry-pick. Run 'abort' to discard it.")
    }
    git("cherry-pick", "--quit")
}

// --- fetching --------------------------------------------------------------------------------

fun remoteRef(branch: String) = "refs/remotes/$remote/$branch"

fun fetchBranches(vararg branches: String) {
    val refspecs = branches.map { "+refs/heads/$it:${remoteRef(it)}" }.toTypedArray()
    val r = git("fetch", "--quiet", remote, *refspecs)
    if (!r.ok) die("git fetch $remote ${branches.joinToString(" ")} failed.\n${r.err}")
}

fun remoteBranchExists(branch: String) =
    git("ls-remote", "--heads", remote, "refs/heads/$branch").out.isNotBlank()

// --- metadata --------------------------------------------------------------------------------

class PrInfo(val title: String, val mergeOid: String, val body: String)

fun fetchPrMetadata(pr: String): PrInfo {
    val fields = gh(
        "pr", "view", pr, "--repo", repo, "--json", "state,title,mergeCommit",
        "--jq", "[.state, (.mergeCommit.oid // \"\"), .title] | join(\"\\n\")"
    ).takeIf { it.ok }?.out?.lines() ?: die("PR #$pr not found in $repo.")
    val (state, mergeOid, title) = (fields + listOf("", "", "")).take(3)
    if (state != "MERGED") decision("PR #$pr is not merged (state: $state). Ask the user how to proceed.")
    if (mergeOid.isBlank()) die("PR #$pr has no merge commit.")
    if (title.isBlank()) die("PR #$pr has an empty title.")
    val body = gh("pr", "view", pr, "--repo", repo, "--json", "body", "--jq", ".body // \"\"")
        .takeIf { it.ok }?.out ?: die("Cannot read the body of PR #$pr.")
    return PrInfo(title, mergeOid, body)
}

// --- duplicate checks (skipped with --force) -----------------------------------------------------

fun checkDuplicates(pr: String, release: String, mergeOid: String, cherryBranch: String) {
    val releaseRef = remoteRef(release)
    if (gitOk("merge-base", "--is-ancestor", mergeOid, releaseRef)) {
        decision("PR #$pr: its merge commit ${mergeOid.take(10)} is already reachable from $remote/$release — the change is already applied there.")
    }
    val dup = git("log", releaseRef, "--not", remoteRef(mainBranch), "--fixed-strings", "--grep=(#$pr)", "--format=%h %s")
        .out.lineSequence().firstOrNull { it.isNotBlank() }
    if (dup != null) decision("PR #$pr looks already cherry-picked to $release — found on that branch: $dup")

    val dupPr = gh(
        "pr", "list", "--repo", repo, "--state", "all", "--search", "\"(#$pr)\" in:title base:$release",
        "--json", "number", "--jq", ".[0].number // \"\""
    ).out
    if (dupPr.isNotBlank()) decision("PR #$pr already has a cherry-pick PR #$dupPr targeting $release.")

    if (remoteBranchExists(cherryBranch)) {
        decision("Branch '$cherryBranch' already exists on $remote — a cherry-pick of PR #$pr may already be in flight.")
    }
}

// --- publish: push + create the PR ------------------------------------------------------------

fun publish(state: State, conflicts: List<String> = emptyList()) {
    val push = git("push", "--quiet", "-u", remote, state.cherryBranch)
    if (!push.ok) {
        die("git push failed. The cherry-pick is intact on local branch '${state.cherryBranch}' — fix the problem and run 'continue' (or 'abort' to discard).\n${push.err}")
    }
    val create = mutableListOf(
        "pr", "create", "--repo", repo, "--base", state.release, "--head", state.cherryBranch,
        "--title", "[Cherry-pick] ${state.title} (#${state.pr})", "--body-file", bodyFile.path,
        "--reviewer", QA_TEAM
    )
    if (conflicts.isNotEmpty()) create += "--draft"
    val created = gh(*create.toTypedArray())
    if (!created.ok) {
        die("gh pr create failed. The branch is pushed as '${state.cherryBranch}' — fix the problem and run 'continue' (or 'abort' to discard).\n${created.err}")
    }
    val url = created.out.lines().last { it.isNotBlank() }
    info("CREATED_PR: $url")

    if (conflicts.isNotEmpty()) {
        val comment = buildString {
            appendLine("This cherry-pick of #${state.pr} had conflicts. The conflict markers were committed as they are in:")
            appendLine()
            conflicts.forEach { appendLine("- `$it`") }
            appendLine()
            append("Resolve them on the `${state.cherryBranch}` branch, then mark this PR as ready for review.")
        }
        if (!gh("pr", "comment", url, "--body-file", "-", stdin = comment).ok) {
            warn("Could not post the conflict list to $url.")
        }
    }

    restoreWorktree(state)
    clearState()
    git("branch", "--quiet", "-D", state.cherryBranch)
    info("DONE: PR #${state.pr} cherry-picked to ${state.release}" + if (conflicts.isNotEmpty()) " (Draft, with conflicts)" else "")
}

// --- subcommands ---------------------------------------------------------------------------------

fun cmdDetectRelease() {
    val latest = git("ls-remote", "--heads", remote, "refs/heads/release/*").out.lineSequence()
        .mapNotNull { Regex("""refs/heads/release/(\d+)\.(\d+)$""").find(it)?.groupValues }
        .maxWithOrNull(compareBy({ it[1].toInt() }, { it[2].toInt() }))
        ?: die("No release/<X.Y> branches found on $remote.")
    println("release/${latest[1]}.${latest[2]}")
}

fun cmdOrder(ids: List<String>) {
    if (ids.isEmpty()) die("Usage: order <pr-id>...")
    val merged = mutableListOf<Pair<String, String>>()
    var unmerged = 0
    for (id in ids) {
        val out = gh("pr", "view", id, "--repo", repo, "--json", "state,mergedAt", "--jq", ".state + \" \" + (.mergedAt // \"none\")")
            .takeIf { it.ok }?.out ?: die("PR #$id not found in $repo.")
        val (state, mergedAt) = out.split(' ', limit = 2)
        if (state == "MERGED") merged += mergedAt to id
        else {
            warn("PR #$id is not merged (state: $state) — it will NOT be cherry-picked.")
            unmerged++
        }
    }
    merged.sortedBy { it.first }.forEach { println(it.second) }
    if (unmerged > 0) decision("$unmerged of the PRs are not merged. Ask the user which ones to skip.")
}

fun branchPrefix(): String {
    val name = git("config", "user.name").out.trim()
    if (name.isEmpty()) die("git config user.name is not set — cannot build the cherry-pick branch name.")
    // "Andrei Salavei" -> "andrei.salavei"
    return name.lowercase().replace(Regex("\\s+"), ".")
}

fun cmdStart(rest: List<String>) {
    if (rest.size != 2) die("Usage: start [--force] [--on-conflict=stop|draft] <release-branch> <pr-id>")
    val (release, pr) = rest
    if (!pr.all { it.isDigit() } || pr.isEmpty()) die("PR id must be a number, got '$pr'")
    val force = options["force"] == "true"
    val onConflict = options["on-conflict"] ?: "stop"
    if (onConflict !in setOf("stop", "draft")) die("--on-conflict must be 'stop' or 'draft', got '$onConflict'")

    if (stateFile.exists()) die("A cherry-pick is already in progress — run 'status', 'continue' or 'abort' first.")
    bodyFile.delete()

    val meta = fetchPrMetadata(pr)
    if (!remoteBranchExists(release)) die("Release branch '$release' does not exist on $remote.")
    fetchBranches(release, mainBranch)
    if (!gitOk("cat-file", "-e", "${meta.mergeOid}^{commit}")) {
        val r = git("fetch", "--quiet", remote, meta.mergeOid)
        if (!r.ok) die("Cannot fetch the merge commit ${meta.mergeOid} of PR #$pr.\n${r.err}")
    }

    val cherryBranch = "${branchPrefix()}/cherry-pick-$pr"
    if (!force) checkDuplicates(pr, release, meta.mergeOid, cherryBranch)

    bodyFile.writeText(meta.body)

    // --- from here on the worktree is modified; every failure must restore it ---------------------
    val state = State(
        pr = pr,
        release = release,
        cherryBranch = cherryBranch,
        origBranch = git("rev-parse", "--abbrev-ref", "HEAD").out,
        origSha = git("rev-parse", "HEAD").out,
        stashSha = stashLocalChanges(),
        title = meta.title,
        mergeOid = meta.mergeOid,
        remote = remote,
    )
    if (!gitOk("checkout", "--quiet", "-B", cherryBranch, remoteRef(release))) {
        restoreWorktree(state)
        clearState()
        die("Failed to create branch '$cherryBranch' from $remote/$release.")
    }
    state.save()

    if (execVisible("git", "cherry-pick", meta.mergeOid)) {
        publish(state)
        return
    }

    val conflicts = conflictedFiles()
    if (conflicts.isEmpty()) {
        git("cherry-pick", "--abort")
        restoreWorktree(state)
        clearState()
        git("branch", "--quiet", "-D", cherryBranch)
        decision("Cherry-pick of PR #$pr onto $release failed without conflicts (most likely the change is already applied). Ask the user how to proceed.")
    }

    if (onConflict == "draft") {
        conflicts.forEach { info("CONFLICTED_FILE: $it") }
        commitConflictMarkers(meta.mergeOid)
        publish(state, conflicts)
        throw ScriptExit(EXIT_DRAFT_WITH_CONFLICTS)
    }

    info("")
    info("CONFLICT: cherry-pick of PR #$pr ('${meta.title}') onto $release needs manual resolution.")
    info("Conflicted files:")
    conflicts.forEach { info("  - $it") }
    info("")
    info("Resolve the conflicts in the working tree, then tell the agent to 'continue'.")
    info("To let the agent resolve them (as a separate commit), tell it to 'resolve'.")
    info("To discard this cherry-pick, tell the agent to 'abort'.")
    throw ScriptExit(EXIT_CONFLICT)
}

fun loadStateOnCherryBranch(): State {
    if (!stateFile.exists()) die("No cherry-pick is in progress.")
    val state = loadState()
    val current = git("rev-parse", "--abbrev-ref", "HEAD").out
    if (current != state.cherryBranch) {
        die("Expected to be on '${state.cherryBranch}' but HEAD is '$current'. Resolve manually or run 'abort'.")
    }
    return state
}

fun cmdCommitConflicts() {
    val state = loadStateOnCherryBranch()
    if (state.conflictCommit.isNotEmpty()) die("The conflicts are already committed — resolve them, then run 'continue'.")
    if (!File(gitDir, "CHERRY_PICK_HEAD").exists()) die("The cherry-pick is not paused on conflicts — nothing to commit.")
    val conflicts = conflictedFiles()
    if (conflicts.isEmpty()) die("No conflicted files — run 'continue' instead.")
    commitConflictMarkers(state.mergeOid)
    state.conflictFiles = conflicts.joinToString("\n")
    state.conflictCommit = git("rev-parse", "HEAD").out
    state.save()
    info("Committed the cherry-pick with conflict markers as ${state.conflictCommit.take(10)}.")
    conflicts.forEach { info("CONFLICTED_FILE: $it") }
    info("Resolve the conflicts in these files (do not commit), then run 'continue' — it commits the resolution separately.")
}

fun cmdContinue() {
    val state = loadStateOnCherryBranch()

    // paths whose working-tree copy still contains conflict markers are genuinely unresolved;
    // the rest were fixed but possibly not staged yet — `git add -A` below stages them
    val candidates = if (state.conflictCommit.isNotEmpty()) state.conflictFiles.lines().filter { it.isNotBlank() } else conflictedFiles()
    val unresolved = filesWithMarkers(candidates)
    if (unresolved.isNotEmpty()) {
        System.err.println("These files still contain conflict markers:")
        unresolved.forEach { System.err.println("  - $it") }
        die("Fix them, then run 'continue' again.")
    }

    if (state.conflictCommit.isNotEmpty()) {
        if (worktreeDirty()) {
            val message = "Resolve conflicts of the cherry-pick of #${state.pr}"
            if (!gitOk("add", "-A") || !gitOk("commit", "--quiet", "--no-verify", "-m", message)) {
                die("Failed to commit the conflict resolution. Fix the repository state and re-run 'continue', or run 'abort'.")
            }
            info("Committed the conflict resolution: $message")
        } else if (git("rev-parse", "HEAD").out == state.conflictCommit) {
            die("Nothing was changed since 'commit-conflicts' — resolve the conflicts first.")
        }
    } else if (File(gitDir, "CHERRY_PICK_HEAD").exists()) {
        git("add", "-A")
        if (!execVisible("git", "cherry-pick", "--continue", env = mapOf("GIT_EDITOR" to "true"))) {
            die("'git cherry-pick --continue' failed. Fix the repository state and re-run 'continue', or run 'abort'.")
        }
    } else {
        if (worktreeDirty()) {
            die("No cherry-pick is in progress but the worktree is dirty. Clean it up and re-run 'continue', or run 'abort'.")
        }
        info("No cherry-pick is in progress — the commit is already in place; publishing.")
    }
    publish(state)
}

fun cmdAbort() {
    if (!stateFile.exists()) die("No cherry-pick is in progress — nothing to abort.")
    val state = loadState()
    git("cherry-pick", "--abort")
    restoreWorktree(state)
    clearState()
    git("branch", "--quiet", "-D", state.cherryBranch)
    if (state.origBranch == "HEAD") info("Aborted cherry-pick of PR #${state.pr}; worktree restored to detached HEAD at ${state.origSha.take(10)}.")
    else info("Aborted cherry-pick of PR #${state.pr}; worktree restored to '${state.origBranch}'.")
}

fun cmdStatus() {
    if (!stateFile.exists()) {
        info("No cherry-pick in progress.")
        return
    }
    val state = loadState()
    info("Cherry-pick in progress:")
    info("  PR: #${state.pr} — ${state.title}")
    info("  target release branch: ${state.release}")
    info("  cherry-pick branch: ${state.cherryBranch} (was on: ${state.origBranch}, stashed: ${state.stashSha.isNotEmpty()})")
    if (state.conflictCommit.isNotEmpty()) info("  state: conflict markers committed (${state.conflictCommit.take(10)}) — resolve them, then run 'continue' (or 'abort')")
    else if (File(gitDir, "CHERRY_PICK_HEAD").exists()) info("  state: paused on CONFLICTS — user resolves, then run 'continue' (or 'abort')")
    else info("  state: no cherry-pick in progress — run 'continue' to publish (or 'abort')")
}

fun usage(): Nothing {
    val header = __FILE__.takeIf { it.isFile }?.readLines()
        ?.dropWhile { !it.startsWith("/*") }?.drop(1)?.takeWhile { !it.startsWith(" */") }
        ?.joinToString("\n") { it.removePrefix(" *").removePrefix(" ") }
    System.err.println(header ?: "Usage: kotlin cherry-pick.main.kts detect-release|order|start|commit-conflicts|continue|abort|status")
    throw ScriptExit(EXIT_ERROR)
}

val exitCode = try {
    val command = positional.firstOrNull()
    if (command !in setOf("detect-release", "order", "start", "commit-conflicts", "continue", "abort", "status")) usage()
    initRepository()
    val rest = positional.drop(1)
    when (command) {
        "detect-release" -> cmdDetectRelease()
        "order" -> cmdOrder(rest)
        "start" -> cmdStart(rest)
        "commit-conflicts" -> cmdCommitConflicts()
        "continue" -> cmdContinue()
        "abort" -> cmdAbort()
        "status" -> cmdStatus()
    }
    EXIT_OK
} catch (e: ScriptExit) {
    e.code
}
// The body file is only meaningful while a run is paused (state file present).
if (::stateFile.isInitialized && !stateFile.exists()) bodyFile.delete()
System.out.flush()
exitProcess(exitCode)
