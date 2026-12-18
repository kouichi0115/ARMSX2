package com.armsx2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** JVM tests for turning typed RAW codes into pnach lines ([ThorCheats.toPnachLines]). */
class ThorCheatsCodeTest {

    @Test
    fun rawCodesBecomeExtendedWrites() {
        val r = ThorCheats.toPnachLines("2012a4c0 000003e7\n  1012A4C4\t0063  ".replace("0063", "00000063"))
        assertNull(r.badLine)
        assertEquals(
            listOf(
                "patch=1,EE,2012A4C0,extended,000003E7",
                "patch=1,EE,1012A4C4,extended,00000063",
            ),
            r.lines,
        )
    }

    @Test
    fun patchLinesPassThroughAndCommentsAreSkipped() {
        val r = ThorCheats.toPnachLines("// infinite HP\n\npatch=1,EE,2012A4C0,extended,000003E7\n")
        assertNull(r.badLine)
        assertEquals(listOf("patch=1,EE,2012A4C0,extended,000003E7"), r.lines)
    }

    @Test
    fun theFirstUnreadableLineIsReported() {
        val r = ThorCheats.toPnachLines("2012A4C0 000003E7\nGIVE ME MONEY\n1012A4C4 00000063")
        assertEquals("GIVE ME MONEY", r.badLine)
    }
}
