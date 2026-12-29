package io.pocketosc.updates

import org.junit.Assert.*
import org.junit.Test

class SemanticVersionTest {
    @Test fun followsSemverPrecedenceIncludingNumericIdentifiers() {
        val ordered = listOf("1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta",
            "1.0.0-beta.2", "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0", "1.0.12", "1.10.0", "2.0.0")
            .map { checkNotNull(SemanticVersion.parse(it)) }
        assertEquals(ordered, ordered.reversed().sorted())
        assertEquals(SemanticVersion.parse("1.2.3+abc"), SemanticVersion.parse("1.2.3+456"))
        assertTrue(SemanticVersion.parse("1.0.0--1")!! > SemanticVersion.parse("1.0.0-42")!!)
    }

    @Test fun rejectsAmbiguousVersionsAndOnlyAllowsPrefixesOnReleaseTags() {
        for (malformed in listOf("01.0.0", "1.0.0-01", "1.0.0-beta.01", "v1.2.3", "1.2.3+", "1.0"))
            assertNull(malformed, SemanticVersion.parse(malformed))
        assertEquals(SemanticVersion.parse("1.2.3"), SemanticVersion.parseTag("V1.2.3"))
    }
}
