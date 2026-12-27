package io.pocketfbt.translation

import io.pocketfbt.components.Catalog
import io.pocketfbt.components.Kind
import io.pocketfbt.pose.poseComponents
import org.junit.Assert.*
import org.junit.Test

class TranslationCatalogTest {
    @Test fun manualTranslationDoesNotNeedSpeechOrTrackingComponents() {
        val catalog = Catalog(translationComponents())
        val mt = catalog[MT_COMPONENT]
        assertEquals(Kind.MODEL, mt.kind)
        assertEquals(listOf(MT_COMPONENT), catalog.plan(MT_COMPONENT))
        assertTrue(poseComponents().none { it.id == mt.id })
        val artifact = mt.files.single()
        assertEquals(1_348_432_160L, artifact.bytes)
        assertEquals("$MT_SOURCE/$MT_FILE".replace("/tree/", "/resolve/"), artifact.url)
        assertNull(artifact.slice)
    }
}
