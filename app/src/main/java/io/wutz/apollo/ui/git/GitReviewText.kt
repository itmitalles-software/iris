package io.wutz.apollo.ui.git

import io.wutz.apollo.data.model.GitRepoStatus
import io.wutz.apollo.data.model.GitReviewFile
import io.wutz.apollo.data.model.GitStatusFile

/** Lines of a diff shown at first and added by every "Show more". */
internal const val DIFF_LINE_STEP = 300

/** A single diff line longer than this is cut (minified files, lock files, data blobs). */
internal const val DIFF_MAX_LINE_CHARS = 400

/**
 * The part of a diff that is rendered: at most [lineLimit] lines of at most [DIFF_MAX_LINE_CHARS]
 * characters, so a multi-megabyte diff never reaches the text layout at once.
 */
internal data class DiffWindow(
    val text: String,
    val shownLines: Int,
    val totalLines: Int,
) {
    val hasMore: Boolean get() = shownLines < totalLines
    val remainingLines: Int get() = totalLines - shownLines
}

/** Cuts [diff] to its first [lineLimit] lines without splitting the whole text into a list. */
internal fun diffWindow(
    diff: String,
    lineLimit: Int,
    maxLineChars: Int = DIFF_MAX_LINE_CHARS,
): DiffWindow {
    val body = diff.trimEnd('\n')
    if (body.isEmpty()) return DiffWindow("", 0, 0)
    val totalLines = body.count { it == '\n' } + 1
    val out = StringBuilder()
    var start = 0
    var shown = 0
    while (shown < lineLimit && start <= body.length) {
        val end = body.indexOf('\n', start).let { if (it < 0) body.length else it }
        if (shown > 0) out.append('\n')
        if (end - start > maxLineChars) {
            out.append(body, start, start + maxLineChars).append(" …")
        } else {
            out.append(body, start, end)
        }
        shown++
        start = end + 1
    }
    return DiffWindow(out.toString(), shown, totalLines)
}

/**
 * Hermes builds the diff of an untracked file from absolute paths (`a/var/tmp/repo/new.txt`).
 * Rewrites the header lines before the first hunk so they name the file relative to [repoPath],
 * like every other diff; hunk content is left untouched.
 */
internal fun relativizeDiffHeaders(
    diff: String,
    repoPath: String,
): String {
    val root = repoPath.trim().trimEnd('/').trimStart('/')
    if (root.isEmpty()) return diff
    val hunkStart = diff.indexOf("\n@@").let { if (it < 0) diff.length else it }
    val header = diff.substring(0, hunkStart)
    if (!header.contains(root)) return diff
    val fixed =
        header
            .split('\n')
            .joinToString("\n") { line ->
                if (line.startsWith("diff --git ") || line.startsWith("--- ") || line.startsWith("+++ ")) {
                    line.replace("a/$root/", "a/").replace("b/$root/", "b/")
                } else {
                    line
                }
            }
    return fixed + diff.substring(hunkStart)
}

/**
 * The repository root for [cwd]: the deepest worktree that contains it. Git reports changed paths
 * relative to that root, and the stage/diff routes resolve a file against the path they are
 * given, so a session started in a subfolder must address the root. Null when no worktree
 * contains [cwd] (then the caller falls back to [cwd] itself).
 */
internal fun repoRootFor(
    cwd: String,
    worktreePaths: List<String>,
): String? {
    val normalized = cwd.trimEnd('/')
    return worktreePaths
        .map { it.trimEnd('/') }
        .filter { it.isNotEmpty() && (normalized == it || normalized.startsWith("$it/")) }
        .maxByOrNull { it.length }
}

/** Staging state of one changed file, as a tri-state checkbox shows it. */
enum class GitStageState { STAGED, PARTIAL, UNSTAGED }

/** One changed file of the review list, merged from the review list and the status flags. */
data class GitChangedFile(
    val path: String,
    val status: String,
    val added: Int,
    val removed: Int,
    val stage: GitStageState,
    val untracked: Boolean,
    val conflicted: Boolean,
) {
    /** Git lists a new folder as one row ("build/") instead of its files. */
    val isFolder: Boolean get() = path.endsWith("/")

    /**
     * Hermes discards with `git checkout HEAD` plus `git clean`, which silently leaves a staged new
     * (A) or renamed/copied (R, C) file as it is (seen live on v0.21.6). Those must be unstaged
     * first; then they are untracked files that discard can delete.
     */
    val canDiscard: Boolean get() = untracked || status !in UNDISCARDABLE_STAGED

    private companion object {
        val UNDISCARDABLE_STAGED = setOf("A", "R", "C")
    }
}

/**
 * Joins `review/list` (every file, with +/- counts and a status letter) with the status flags
 * (which tell a partially staged file apart; capped at 200 rows by the server).
 */
internal fun mergeChangedFiles(
    review: List<GitReviewFile>,
    status: GitRepoStatus,
): List<GitChangedFile> {
    val flags: Map<String, GitStatusFile> = status.files.associateBy { it.path }
    return review.map { row ->
        val flag = flags[row.path]
        val untracked = flag?.untracked ?: (row.status == "?")
        val stage =
            when {
                untracked -> GitStageState.UNSTAGED
                flag == null -> if (row.staged) GitStageState.STAGED else GitStageState.UNSTAGED
                flag.staged && flag.unstaged -> GitStageState.PARTIAL
                flag.staged -> GitStageState.STAGED
                else -> GitStageState.UNSTAGED
            }
        GitChangedFile(
            path = row.path,
            status = row.status,
            added = row.added,
            removed = row.removed,
            stage = stage,
            untracked = untracked,
            conflicted = flag?.conflicted ?: (row.status == "U"),
        )
    }
}
