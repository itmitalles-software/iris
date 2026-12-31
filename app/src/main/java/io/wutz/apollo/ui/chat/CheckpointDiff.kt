package io.wutz.apollo.ui.chat

/**
 * One file in a checkpoint's changes (checkpoint versus the working tree, as `rollback.diff` reports them).
 *
 * @property pathExact false when only git's shortened `--stat` name is known (`.../x.kt`, `a => b`, quoted
 *   names); such a path must never be sent to `rollback.restore`.
 * @property diffText the unified diff of this file, or null when the gateway cut the diff off before it.
 * @property diffCut true when [diffText] ends early (gateway limit or the local preview cap).
 */
data class CheckpointChangedFile(
    val path: String,
    val pathExact: Boolean,
    val renamed: Boolean,
    /** The file did not exist at the checkpoint, so there is nothing to restore it from. */
    val created: Boolean,
    val binary: Boolean,
    val additions: Int?,
    val deletions: Int?,
    val changedLines: Int?,
    val diffText: String?,
    val diffCut: Boolean,
) {
    /**
     * A single file may be restored only when its exact path is known and the checkpoint holds a version of it:
     * the gateway refuses a path the checkpoint does not know (live check on Hermes v0.21.6).
     */
    val canRestoreAlone: Boolean get() = pathExact && !renamed && !created
}

data class CheckpointChanges(
    val files: List<CheckpointChangedFile>,
    /** The gateway shortened the diff (it sends at most [GATEWAY_DIFF_LIMIT] characters). */
    val truncated: Boolean,
    /** git's summary line, e.g. `2 files changed, 3 insertions(+)`, when present. */
    val summary: String?,
)

/** The gateway keeps the first 4000 characters of the diff (`rollback.diff`). */
const val GATEWAY_DIFF_LIMIT = 4000

/** Never hand more than this many characters of one file to the diff renderer. */
const val PREVIEW_CHARS_PER_FILE = 20_000

private val DIFF_HEADER = Regex("^diff --git ")
private val STAT_LINE = Regex("""^\s*(.+?)\s+\|\s+(Bin\b.*|\d+)\s*([+\-]*)\s*$""")
private val STAT_SUMMARY = Regex("""^\s*\d+ files? changed.*$""")

/** Parses `rollback.diff`'s [stat] and [diff] into per-file entries; pure and total (garbage in, fewer files out). */
fun parseCheckpointChanges(
    stat: String,
    diff: String,
    gatewayLimit: Int = GATEWAY_DIFF_LIMIT,
): CheckpointChanges {
    val truncated = diff.length >= gatewayLimit
    val chunks = splitDiff(diff)
    val statEntries = parseStat(stat)

    val fromDiff =
        chunks.mapIndexed { index, chunk ->
            val isLast = index == chunks.lastIndex
            val cut = (truncated && isLast) || chunk.text.length > PREVIEW_CHARS_PER_FILE
            val text = chunk.text.take(PREVIEW_CHARS_PER_FILE)
            // Only hunk lines count: a deleted line that reads `-- x` would look like a `---` header otherwise.
            val hunkLines = text.lines().dropWhile { !it.startsWith("@@") }
            val statEntry = statEntries.firstOrNull { it.matches(chunk.path) }
            CheckpointChangedFile(
                path = chunk.path,
                pathExact = chunk.pathExact,
                renamed = chunk.renamed,
                created = chunk.created,
                binary = chunk.binary || statEntry?.binary == true,
                additions = if (cut) null else hunkLines.count { it.startsWith("+") },
                deletions = if (cut) null else hunkLines.count { it.startsWith("-") },
                changedLines = statEntry?.changed,
                diffText = text.trimEnd('\n'),
                diffCut = cut,
            )
        }

    val statOnly =
        statEntries
            .filter { entry -> fromDiff.none { entry.matches(it.path) } }
            .map { entry ->
                CheckpointChangedFile(
                    path = entry.name,
                    pathExact = entry.exact,
                    renamed = entry.name.contains("=>"),
                    created = false,
                    binary = entry.binary,
                    additions = null,
                    deletions = null,
                    changedLines = entry.changed,
                    diffText = null,
                    diffCut = false,
                )
            }

    val summary = stat.lines().lastOrNull { STAT_SUMMARY.matches(it) }?.trim()
    return CheckpointChanges(files = fromDiff + statOnly, truncated = truncated, summary = summary)
}

private class DiffChunk(
    val path: String,
    val pathExact: Boolean,
    val renamed: Boolean,
    val created: Boolean,
    val binary: Boolean,
    val text: String,
)

private fun splitDiff(diff: String): List<DiffChunk> {
    if (diff.isBlank()) return emptyList()
    val chunks = mutableListOf<MutableList<String>>()
    for (line in diff.lines()) {
        if (DIFF_HEADER.containsMatchIn(line)) chunks += mutableListOf(line) else chunks.lastOrNull()?.add(line)
    }
    return chunks.mapNotNull { lines ->
        val renameTo = lines.firstOrNull { it.startsWith("rename to ") }?.removePrefix("rename to ")
        val plusPath = headerValue(lines, "+++ ")?.removePrefix("b/")
        val minusPath = headerValue(lines, "--- ")?.removePrefix("a/")
        val headerPath = pathFromHeader(lines.first().removePrefix("diff --git "))
        val path = (renameTo ?: plusPath ?: minusPath ?: headerPath)?.trim().orEmpty()
        if (path.isEmpty()) {
            null
        } else {
            DiffChunk(
                path = path,
                pathExact = !path.startsWith("\""),
                renamed = renameTo != null,
                created = lines.any { it.startsWith("new file mode") },
                binary = lines.any { it.startsWith("Binary files ") || it.startsWith("GIT binary patch") },
                text = lines.joinToString("\n"),
            )
        }
    }
}

/** The value of a `--- ` / `+++ ` header line; git appends a tab when the path contains spaces. */
private fun headerValue(
    lines: List<String>,
    prefix: String,
): String? =
    lines
        .firstOrNull { it.startsWith(prefix) }
        ?.removePrefix(prefix)
        ?.substringBefore('\t')
        ?.takeUnless { it == "/dev/null" }

/** `a/x b/x` -> `x`; only trusted when both sides name the same path (no spaces in it, no rename). */
private fun pathFromHeader(header: String): String? {
    val half = header.length / 2
    val left = header.substring(0, half).trim()
    val right = header.substring(half).trim()
    val samePath = left.startsWith("a/") && right.startsWith("b/") && left.drop(2) == right.drop(2)
    return if (samePath) right.drop(2) else null
}

private class StatEntry(
    val name: String,
    val changed: Int?,
    val binary: Boolean,
) {
    /** git shortens long names with a leading `...`; a quoted or renamed name is not a plain path either. */
    val exact: Boolean get() = !name.startsWith("...") && !name.contains("=>") && !name.startsWith("\"")

    /** The stat name of a rename reads `old => new` or `dir/{old => new}/f`; only its new side names the path. */
    fun matches(path: String): Boolean =
        when {
            name.startsWith("...") -> path.endsWith(name.removePrefix("..."))
            name.contains("=>") -> path.endsWith(name.substringAfter("=>").trim().replace("}", ""))
            else -> name == path
        }
}

private fun parseStat(stat: String): List<StatEntry> =
    stat.lines().mapNotNull { line ->
        val match = STAT_LINE.matchEntire(line) ?: return@mapNotNull null
        val name = match.groupValues[1]
        val amount = match.groupValues[2]
        val binary = amount.startsWith("Bin")
        StatEntry(name = name, changed = if (binary) null else amount.toIntOrNull(), binary = binary)
    }
