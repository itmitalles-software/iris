package io.wutz.apollo.ui.chat.markdown

/** The block list [io.wutz.apollo.ui.chat.MarkdownText] renders for a settled (non-streaming) text. */
internal fun renderedMarkdownBlocks(text: String): List<MdBlock> = coalesceBulletRuns(parseBlocks(text))

/**
 * Bounded, thread-safe LRU of parsed Markdown blocks keyed by the exact source text.
 *
 * Settled messages are parsed once and then served from here, both when a chat row is
 * composed again after scrolling and when [prewarm] parsed it on a background thread before
 * the row was ever shown. Bounded by entry count and by the total length of the cached texts;
 * a text longer than [maxEntryChars] is never cached. Parsing runs outside the lock, so a
 * background prewarm never blocks a lookup on the main thread for longer than a map access.
 */
internal class MarkdownBlockCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxChars: Int = DEFAULT_MAX_CHARS,
    private val maxEntryChars: Int = maxChars / 4,
    private val parse: (String) -> List<MdBlock> = ::renderedMarkdownBlocks,
) {
    private val entries = LinkedHashMap<String, List<MdBlock>>(16, 0.75f, true)
    private var cachedChars = 0L

    val size: Int
        @Synchronized get() = entries.size

    val totalChars: Long
        @Synchronized get() = cachedChars

    /** How many texts [blocksFor] had to parse on its caller's thread (cache misses). */
    var misses: Int = 0
        @Synchronized get
        private set

    @Synchronized
    fun get(text: String): List<MdBlock>? = entries[text]

    /** The cached blocks for [text], parsing (and caching) them on the calling thread on a miss. */
    fun blocksFor(text: String): List<MdBlock> {
        get(text)?.let { return it }
        synchronized(this) { misses++ }
        val blocks = parse(text)
        put(text, blocks)
        return blocks
    }

    /**
     * Parses every text in [texts] that is not cached yet, in the given order (closest to the
     * viewport first). Call it off the main thread; [isActive] lets a cancelled caller stop early.
     * Returns how many texts were parsed.
     */
    fun prewarm(
        texts: Sequence<String>,
        isActive: () -> Boolean = { true },
    ): Int {
        var parsed = 0
        for (text in texts) {
            if (!isActive()) break
            if (text.length > maxEntryChars || get(text) != null) continue
            put(text, parse(text))
            parsed++
        }
        return parsed
    }

    @Synchronized
    fun clear() {
        entries.clear()
        cachedChars = 0
        misses = 0
    }

    @Synchronized
    private fun put(
        text: String,
        blocks: List<MdBlock>,
    ) {
        if (text.length > maxEntryChars) return
        val previous = entries.put(text, blocks)
        if (previous == null) cachedChars += text.length
        val iterator = entries.entries.iterator()
        while ((entries.size > maxEntries || cachedChars > maxChars) && iterator.hasNext()) {
            val eldest = iterator.next()
            iterator.remove()
            cachedChars -= eldest.key.length
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 256
        const val DEFAULT_MAX_CHARS = 1_000_000

        /** The process-wide cache [io.wutz.apollo.ui.chat.MarkdownText] reads. */
        val shared = MarkdownBlockCache()
    }
}
