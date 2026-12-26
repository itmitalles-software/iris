package io.wutz.apollo.ui.chat.markdown

/**
 * Golden corpus for the incremental streaming parser: every construct the batch parser knows,
 * plus the cases where a later character changes an earlier block.
 */
internal object MarkdownStreamingCorpus {
    val paragraphs =
        """
        First paragraph with **bold**, *italic*, ***both***, ~~strike~~, ==mark== and `code`.
        It continues on a second line with a [link](https://example.org/a_(b)) and a bare URL https://example.org/x.

        Second paragraph after a blank line.


        Third paragraph after two blank lines, with an escaped \*star\* and a dollar \$5 amount.
        """.trimIndent()

    val headings =
        """
        # Heading one
        Text under it.
        ## Heading two
        ### Heading three ###
        #### Four
        ##### Five
        ###### Six
        ####### Seven is clamped
        #572 is not a heading

        Setext style title
        ===

        Another setext title
        ---

        Plain line
        - - -
        """.trimIndent()

    val lists =
        """
        - tight one
        - tight two
          continuation of two
        - tight three

        - loose one

        - loose two

            indented paragraph inside loose two

        1. first
        2. second
           1. nested ordered
           2. nested again
              - deep bullet
                * deeper star
        3. third
        10. jumps to ten
        7. lower number continues

        * star bullet
        + plus bullet
        - [ ] open task
        - [x] done task
        - [X] done upper
          - [ ] nested task
        """.trimIndent()

    val quotes =
        """
        > A quote line
        > continues here
        >
        > after an empty quote line
        > - with a list
        > ```
        > code in quote
        > ```
        Not quoted anymore.

        >No space quote
        """.trimIndent()

    val codeFences =
        """
        Before the code.

        ```kotlin
        fun main() {
            println("hello")

            val x = 1 // blank line above stays inside the fence
        }
        ```

        ~~~python
        print("tilde fence")
        ```
        still inside the tilde fence
        ~~~

        ````
        four backticks
        ```
        three do not close four
        ````

        ```js title="x"
        let a = 1
        ```
        After the code.

        - item with code:
          ```bash
          echo hi

          echo after blank
          ```
        - next item

        ```
        unterminated fence at the end
        """.trimIndent()

    val indentedCode =
        """
        Paragraph before.

            indented code line one
            indented code line two

        Paragraph after.
        """.trimIndent()

    val tables =
        """
        Intro line.

        | Name | Value | Note |
        |:-----|------:|:----:|
        | a | 1 | left |
        | b | 22 | right |
        | c | 333 | `code` |

        after table

        Header only | no pipe delimiter yet
        Plain | line
        ---|---
        x | y

        | lone pipe row |
        """.trimIndent()

    val rulesImagesLinks =
        """
        Above the rule.

        ---

        ***
        ___

        ![A cat](https://example.org/cat.png)

        ![clip](https://example.org/clip.mp4)

        Text with ![inline image](https://example.org/i.png) inside.

        [ref]: https://example.org/ref
        A reference [link][ref] and [another] one.

        [another]: https://example.org/another "Title"
        """.trimIndent()

    val footnotesMathDefs =
        """
        Text with a footnote[^1] and another[^note].

        [^1]: The first footnote.
        Middle paragraph.

        Inline math ${'$'}a^2 + b^2 = c^2${'$'} and \(x\).

        ${'$'}${'$'}
        \int_0^1 x\,dx
        ${'$'}${'$'}

        \[
        E = mc^2
        \]

        ${'$'}${'$'}E=mc^2${'$'}${'$'}

        Term
        : definition one
        : definition two

        [^note]: The second footnote, defined last.
        """.trimIndent()

    val inlineCuts =
        """
        A **bold sentence that is cut** in the middle, a `code span that is cut`, an *italic
        run* across lines, a [link text](https://example.org/very/long/path?query=1&x=2) and ~~strike~~.
        Unclosed **bold and unclosed `code and unclosed [link(
        """.trimIndent()

    val unicode =
        """
        Emoji 😀👍🏽 and a family 👨‍👩‍👧 in a paragraph.

        # Überschrift mit Umlauten äöü ß

        - 中文列表项
        - 日本語の項目
        - 한국어 항목

        Combining marks: é (e + U+0301), ñ, Å, and a zero-width joiner.

        | 列 | 値 |
        |---|---|
        | 🍣 | 寿司 |

        العربية نص من اليمين إلى اليسار
        """.trimIndent()

    val longSingleLine = "This is one very long line without a newline. ".repeat(60).trim()

    val endsWithBlankLines = "Paragraph followed by blank lines.\n\n\n"

    val realReplyOne =
        """
        Sure! Here's how to set up the reverse proxy and verify it works.

        ## 1. Install Caddy

        On Debian or Ubuntu:

        ```bash
        sudo apt install -y debian-keyring debian-archive-keyring apt-transport-https
        curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' | sudo gpg --dearmor -o /usr/share/keyrings/caddy.gpg
        sudo apt update && sudo apt install caddy
        ```

        ## 2. Configure the site

        Edit `/etc/caddy/Caddyfile`:

        ```caddyfile
        example.org {
            reverse_proxy 127.0.0.1:8080

            encode zstd gzip
            header {
                Strict-Transport-Security "max-age=31536000"
            }
        }
        ```

        Then reload:

        1. Validate the config: `caddy validate --config /etc/caddy/Caddyfile`
        2. Reload the service: `sudo systemctl reload caddy`
        3. Check the logs:
           ```bash
           journalctl -u caddy -n 50 --no-pager
           ```

        ## 3. Compare the options

        | Option | TLS | Config size | Hot reload |
        |:-------|:---:|------------:|:----------:|
        | Caddy | automatic | small | yes |
        | nginx | certbot | medium | yes |
        | Traefik | automatic | large | yes |

        > **Note:** if port 80 is blocked, the ACME HTTP challenge fails. Use the DNS
        > challenge instead.

        ### Checklist

        - [x] DNS points to the server
        - [x] Ports 80 and 443 open
        - [ ] Monitoring configured

        That's it. Let me know if you want the nginx variant too.
        """.trimIndent()

    val realReplyTwo =
        """
        I looked at the failing test. The problem is a race between the two coroutines:

        1. `load()` starts a request on `Dispatchers.IO`.
        2. `refresh()` cancels the job **before** the first emission.
        3. The cancelled job still writes its *partial* result into `_state`.

        The fix is to check `isActive` before the write:

        ```kotlin
        private suspend fun load() {
            val result = repository.fetch()
            ensureActive()
            _state.value = result
        }
        ```

        Why this works
        : `ensureActive()` throws `CancellationException` when the job was cancelled.
        : The write is skipped, so only the newest request updates the state.

        Some numbers from the benchmark run:

        Run | Before | After
        ---|---|---
        cold | 412 ms | 120 ms
        warm | 95 ms | 31 ms

        ---

        Alternatives I considered:

        * A `Mutex` around the whole load — simpler but serializes unrelated requests.
        * `flatMapLatest` on a trigger flow — the cleanest, but a larger refactor.
            * It would also change the error handling.

        Math check: the expected speed-up is ${'$'}412 / 120 \approx 3.4${'$'}.

        ${'$'}${'$'}
        speedup = \frac{t_{before}}{t_{after}}
        ${'$'}${'$'}

        See the docs[^docs] for details.

        [^docs]: https://kotlinlang.org/docs/cancellation-and-timeouts.html
        """.trimIndent()

    val realReplyThree =
        """
        ### Summary of the changes

        The migration touches three areas:

        - **Database**: a new `sessions.archived_at` column (nullable, indexed).
        - **API**: `GET /api/sessions?archived=true` filters on it.
        - **App**: the session list gets an "Archived" filter chip.

        #### Database

        ```sql
        ALTER TABLE sessions ADD COLUMN archived_at INTEGER;
        CREATE INDEX idx_sessions_archived_at ON sessions(archived_at);
        ```

        #### API

        ```diff
        - def list_sessions(limit: int = 50):
        + def list_sessions(limit: int = 50, archived: bool = False):
        ```

        #### Risks

        1. Old clients ignore the new field — fine.
        2. The index adds about 2 MB per million rows.
           - Acceptable for our sizes.
           - Revisit at ten million rows.
        3. Rollback: drop the index first, then the column.

        ![Session list with the archived chip](https://example.org/screens/archived.png)

        | Step | Owner | Status |
        |---|---|---|
        | Migration | backend | done |
        | Endpoint | backend | in review |
        | UI | app | open |

        ~~~
        Rollback script lives in scripts/rollback_archived.sql
        ~~~

        Let me know which part you want me to start with.
        """.trimIndent()

    private val core =
        listOf(
            "paragraphs" to paragraphs,
            "headings" to headings,
            "lists" to lists,
            "quotes" to quotes,
            "codeFences" to codeFences,
            "indentedCode" to indentedCode,
            "tables" to tables,
            "rulesImagesLinks" to rulesImagesLinks,
            "footnotesMathDefs" to footnotesMathDefs,
            "inlineCuts" to inlineCuts,
            "unicode" to unicode,
            "longSingleLine" to longSingleLine,
            "endsWithBlankLines" to endsWithBlankLines,
            "realReplyOne" to realReplyOne,
            "realReplyTwo" to realReplyTwo,
            "realReplyThree" to realReplyThree,
        )

    /** The corpus, plus CRLF and lone-CR variants of the documents where line endings matter. */
    val documents: List<Pair<String, String>> =
        core +
            listOf(
                "lists-crlf" to lists.replace("\n", "\r\n"),
                "codeFences-crlf" to codeFences.replace("\n", "\r\n"),
                "tables-crlf" to tables.replace("\n", "\r\n"),
                "realReplyOne-crlf" to realReplyOne.replace("\n", "\r\n"),
                "realReplyTwo-cr" to realReplyTwo.replace("\n", "\r"),
            )

    /** A long reply (about 25k characters) assembled from the real replies. */
    fun longReply(targetChars: Int = 25_000): String {
        val parts = listOf(realReplyOne, realReplyTwo.substringBefore("[^docs]:"), realReplyThree, lists, tables)
        val out = StringBuilder()
        var i = 0
        while (out.length < targetChars) {
            out.append("## Part ${i + 1}\n\n").append(parts[i % parts.size]).append("\n\n")
            i++
        }
        return out.toString().trimEnd()
    }
}
