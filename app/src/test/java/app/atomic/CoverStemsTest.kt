package app.atomic

import org.junit.Assert.assertEquals
import org.junit.Test

// Alpha.60 — coverStems: the matcher tries the filename stem
// first, then the .gba entry's name inside the zip. The inner
// stem is null when it is empty or equal to the outer stem, so
// the matcher never tries the same stem twice.
// SPDX-License-Identifier: GPL-3.0-or-later
class CoverStemsTest {

    private fun entry(sourceName: String, innerName: String) = GameEntry(
        sha = "abc",
        title = "Test",
        fileName = "test.zip",
        sourceName = sourceName,
        innerName = innerName,
    )

    @Test
    fun `stems are the outer and inner names without extensions`() {
        assertEquals(
            "Outer (USA)" to "Inner (USA)",
            coverStems(entry("Outer (USA).zip", "Inner (USA).gba")),
        )
    }

    @Test
    fun `inner stem equal to the outer stem is dropped`() {
        assertEquals(
            "Same (USA)" to null,
            coverStems(entry("Same (USA).zip", "Same (USA).gba")),
        )
    }

    @Test
    fun `empty inner name is dropped`() {
        assertEquals(
            "Outer (USA)" to null,
            coverStems(entry("Outer (USA).zip", "")),
        )
    }

    @Test
    fun `a plain gba file keeps its stem and no inner stem`() {
        assertEquals(
            "Golden Sun (USA, Europe)" to null,
            coverStems(entry("Golden Sun (USA, Europe).gba", "")),
        )
    }
}
