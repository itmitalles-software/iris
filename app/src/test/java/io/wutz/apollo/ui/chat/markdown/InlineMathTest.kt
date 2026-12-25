package io.wutz.apollo.ui.chat.markdown

import org.junit.Assert.assertEquals
import org.junit.Test

class InlineMathTest {
    private fun mathIn(text: String): List<String> =
        splitInlineMath(text).filterIsInstance<InlineMathSegment.Math>().map { it.latex }

    @Test
    fun `dollar prices stay text`() {
        listOf(
            "The model costs \$3/\$15 per million tokens",
            "between \$5-\$10",
            "Basic (\$20) or Pro (\$100)",
            "Costs \$5, later \$10 and \$1,000.50.",
            "**\$20**/month or **\$200**/year",
            "a \$ sign and another \$ sign",
            "5\$/10\$ pro Monat",
            "5\$, 10\$ oder 15\$",
            "zwischen 5\$-10\$",
            "medium \$5-\$10 and large 5\$/10\$.",
        ).forEach { text ->
            assertEquals(listOf(InlineMathSegment.Text(text)), splitInlineMath(text))
        }
    }

    @Test
    fun `inline math is still recognized`() {
        assertEquals(listOf("a^2 + b^2 = c^2"), mathIn("Inline \$a^2 + b^2 = c^2\$."))
        assertEquals(listOf("412 / 120 \\approx 3.4"), mathIn("the speed-up is \$412 / 120 \\approx 3.4\$."))
        assertEquals(listOf("k", "n"), mathIn("\$k\$-means and the \$n\$th element"))
        assertEquals(listOf("5"), mathIn("(\$5\$)"))
        assertEquals(listOf("2 \\text{ for } x"), mathIn("\$2 \\text{ for } x\$"))
        assertEquals(listOf("2 x + 3 y"), mathIn("\$2 x + 3 y\$"))
        assertEquals(listOf("\\pi", "x"), mathIn("2\$\\pi\$ and 3\$x\$"))
        assertEquals(listOf("x+1"), mathIn("\\(x+1\\)"))
    }

    @Test
    fun `math next to a price is kept`() {
        assertEquals(listOf("x"), mathIn("It costs \$5 for \$x\$ items"))
    }
}
