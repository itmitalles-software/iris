package io.wutz.apollo.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/*
 * Shapes of the Hermes git review routes (`hermes_cli/web_routers/git.py`, logic in
 * `hermes_cli/web_git.py`, Hermes v0.21.6). The responses are camelCase (`defaultBranch`,
 * `isMain`), unlike the rest of the dashboard API, so the GET routes are fetched as raw
 * [JsonElement] and decoded with [GitReviewJson] instead of the snake_case Retrofit converter.
 */

/** Decoder for the camelCase git payloads; never the app-wide snake_case [Json]. */
val GitReviewJson: Json = Json { ignoreUnknownKeys = true }

/** One row of `GET /api/git/status`; the server caps `files` at 200 rows. */
@Serializable
data class GitStatusFile(
    val path: String,
    val staged: Boolean = false,
    val unstaged: Boolean = false,
    val untracked: Boolean = false,
    val conflicted: Boolean = false,
)

/** `GET /api/git/status?path=`: `null` when the path is not inside a git work tree. */
@Serializable
data class GitRepoStatus(
    val branch: String? = null,
    val defaultBranch: String? = null,
    val detached: Boolean = false,
    val ahead: Int = 0,
    val behind: Int = 0,
    val staged: Int = 0,
    val unstaged: Int = 0,
    val untracked: Int = 0,
    val conflicted: Int = 0,
    val changed: Int = 0,
    val added: Int = 0,
    val removed: Int = 0,
    val files: List<GitStatusFile> = emptyList(),
)

/** One row of `GET /api/git/review/list` (scope `uncommitted`): `status` is M, A, D, R, C, ? or U. */
@Serializable
data class GitReviewFile(
    val path: String,
    val added: Int = 0,
    val removed: Int = 0,
    val status: String = "M",
    val staged: Boolean = false,
)

@Serializable
data class GitReviewList(
    val files: List<GitReviewFile> = emptyList(),
    val base: String? = null,
)

@Serializable
data class GitWorktree(
    val path: String,
    val branch: String? = null,
    val isMain: Boolean = false,
    val detached: Boolean = false,
)

@Serializable
data class GitWorktrees(
    val worktrees: List<GitWorktree> = emptyList(),
)

/** `GET /api/git/file-diff`: the working tree against HEAD, an all-add diff for an untracked file. */
@Serializable
data class GitFileDiff(
    val diff: String = "",
)

/**
 * Body of the stage, unstage and revert routes. [file] is required here although the server
 * treats a missing file as "every file" (`git add -A`, `git reset`, revert of the whole tree):
 * the app only ever acts on one file the user picked.
 */
@Serializable
data class GitFileRequest(
    val path: String,
    val file: String,
)

/** Body of `POST /api/git/review/commit`; the app pushes separately, behind its own confirmation. */
@Serializable
data class GitCommitRequest(
    val path: String,
    val message: String,
    val push: Boolean = false,
)

@Serializable
data class GitPathRequest(
    val path: String,
)

/** Decodes a git status payload; `null` means "not a git repository" (the server answers JSON `null`). */
fun JsonElement.toGitRepoStatus(): GitRepoStatus? =
    if (this is JsonNull) null else GitReviewJson.decodeFromJsonElement(GitRepoStatus.serializer(), this)

fun JsonElement.toGitReviewList(): GitReviewList =
    if (this is JsonNull) GitReviewList() else GitReviewJson.decodeFromJsonElement(GitReviewList.serializer(), this)

fun JsonElement.toGitWorktrees(): GitWorktrees =
    if (this is JsonNull) GitWorktrees() else GitReviewJson.decodeFromJsonElement(GitWorktrees.serializer(), this)

fun JsonElement.toGitFileDiff(): GitFileDiff =
    if (this is JsonNull) GitFileDiff() else GitReviewJson.decodeFromJsonElement(GitFileDiff.serializer(), this)
