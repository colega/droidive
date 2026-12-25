package dev.droidive.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerceptionBenchmarkTest {
    private fun representativeTree(controlCount: Int = 32): RawAccessibleNode {
        val rootChildren = mutableListOf<RawAccessibleNode>()
        rootChildren.add(RawAccessibleNode(key = "heading", className = "android.widget.TextView", text = "Synthetic Messages", heading = true))
        for (section in 0 until 4) {
            val children = mutableListOf<RawAccessibleNode>()
            val itemsPerSection = controlCount / 4
            for (index in 0 until itemsPerSection) {
                val number = section * itemsPerSection + index
                children.add(
                    RawAccessibleNode(
                        key = "row-$number",
                        className = "android.widget.LinearLayout",
                        children = listOf(
                            RawAccessibleNode(key = "label-$number", className = "android.widget.TextView", text = "Synthetic contact $number"),
                            RawAccessibleNode(
                                key = "button-$number",
                                className = "android.widget.Button",
                                text = "Open $number",
                                clickable = true,
                                actions = listOf("click"),
                            ),
                        )
                    )
                )
            }
            rootChildren.add(
                RawAccessibleNode(
                    key = "section-$section",
                    className = "android.widget.RecyclerView",
                    scrollable = true,
                    children = children,
                )
            )
        }
        return RawAccessibleNode(key = "root", className = "android.widget.FrameLayout", children = rootChildren)
    }

    @Test
    fun developmentFixtureMetricsMeetInitialSizeLatencyAndControlRetentionTargets() {
        val window = SnapshotWindow(1, "dev.droidive.fixture.benchmark", "Messages", "Conversation")
        val tree = representativeTree()
        val expectedButtons = (0 until 32).map { "Open $it" }.toSet()
        val durationsNs = mutableListOf<Long>()
        val sizes = mutableListOf<Int>()
        var redactions = 0
        repeat(60) { sample ->
            val start = System.nanoTime()
            val outcome = SnapshotSanitizer.sanitize("snapshot-bench-$sample", window, 1, listOf(tree))
            durationsNs.add(System.nanoTime() - start)
            sizes.add(SnapshotJson.encodedBytes(outcome.snapshot))
            redactions += outcome.snapshot.redactionCount
            assertTrue(outcome.snapshot.complete)
            val retainedButtons = outcome.snapshot.nodes.filter { it.role == "button" }.mapNotNull { it.text }.toSet()
            assertEquals("Every actionable button must survive compaction", expectedButtons, retainedButtons)
        }
        val sortedDurations = durationsNs.sorted()
        val p95DurationNs = sortedDurations[(sortedDurations.size * 95 / 100).coerceAtMost(sortedDurations.lastIndex)]
        val p95Size = sizes.sorted()[(sizes.size * 95 / 100).coerceAtMost(sizes.lastIndex)]
        val tokenEstimate = p95Size / 4
        // Development baseline metrics recorded for docs/testing/offline-verification.md.
        println(
            "Perception benchmark: samples=60 medianMs=${sortedDurations[30] / 1_000_000.0} " +
                "p95Ms=${p95DurationNs / 1_000_000.0} p95Bytes=$p95Size estimatedTokens=$tokenEstimate " +
                "redactions=$redactions controlRetention=100%"
        )
        assertTrue("p95 snapshot latency target", p95DurationNs <= 250_000_000L)
        assertTrue("p95 ordinary snapshot size target", p95Size <= 64 * 1024)
        assertTrue("initial token budget target", tokenEstimate <= 8_000)
    }
}
