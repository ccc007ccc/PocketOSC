package io.pocketosc.extensions

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import org.junit.Assert.*
import org.junit.Test

class ExtensionRoutingTest {
    private class Store : ExtensionRouteStore {
        val values = mutableMapOf<String, String>()
        override fun get(key: String): String? = values[key]
        override fun put(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private fun manifest(id: String = "org.example.speech", capabilities: Set<ExtensionCapability> = setOf(ExtensionCapability.SPEECH_RECOGNITION)) =
        ExtensionManifest(id, "Example", version = "1.0.0", capabilities = capabilities,
            runtimes = setOf(ExtensionRuntime.OFFLINE))

    @Test fun routesAreIndependentAndPersisted() {
        val store = Store()
        val registry = ExtensionRegistry()
        assertTrue(registry.register(ExtensionRecord(manifest())))
        assertTrue(registry.register(ExtensionRecord(manifest("org.example.translate", setOf(ExtensionCapability.TRANSLATION)))))
        val routes = ExtensionRouting(store, registry)
        assertTrue(routes.select(ExtensionTask.SPEECH, "org.example.speech"))
        assertTrue(routes.select(ExtensionTask.TRANSLATION, "org.example.translate"))
        assertEquals("org.example.speech", routes.speech.extensionId)
        assertEquals("org.example.translate", routes.translation.extensionId)
        assertEquals("org.example.speech", store.values[ExtensionRouting.SPEECH_KEY])
        assertEquals("org.example.translate", store.values[ExtensionRouting.TRANSLATION_KEY])

        val reopened = ExtensionRouting(store, registry)
        assertEquals(routes.speech, reopened.speech)
        assertEquals(routes.translation, reopened.translation)
        assertTrue(reopened.clear(ExtensionTask.SPEECH))
        assertNull(reopened.speech.extensionId)
        assertEquals("org.example.translate", reopened.translation.extensionId)
    }

    @Test fun incompatibleOrBusySelectionIsRejected() {
        val store = Store()
        val registry = ExtensionRegistry()
        assertTrue(registry.register(ExtensionRecord(manifest())))
        val routes = ExtensionRouting(store, registry) { true }
        assertFalse(routes.select(ExtensionTask.SPEECH, "org.example.speech"))
        assertTrue(registry.register(ExtensionRecord(manifest("org.example.bad", setOf(ExtensionCapability.TRANSLATION)))))
        val idle = ExtensionRouting(store, registry)
        assertFalse(idle.select(ExtensionTask.SPEECH, "org.example.bad"))
        assertFalse(idle.select(ExtensionTask.SPEECH, "missing.extension"))
    }

    @Test fun unavailableSelectionRemainsVisibleButIsNotAvailable() {
        val store = Store()
        store.values[ExtensionRouting.SPEECH_KEY] = "org.example.speech"
        val registry = ExtensionRegistry()
        val routes = ExtensionRouting(store, registry)
        assertEquals("org.example.speech", routes.speech.extensionId)
        assertFalse(routes.isAvailable(ExtensionTask.SPEECH))
    }

    @Test fun acceptedRouteChangesNotifyTheRuntimeOwner() {
        val registry = ExtensionRegistry()
        assertTrue(registry.register(ExtensionRecord(manifest())))
        var changes = 0
        val routes = ExtensionRouting(Store(), registry, changed = { changes++ })

        assertFalse(routes.select(ExtensionTask.SPEECH, "missing.extension"))
        assertEquals(0, changes)
        assertTrue(routes.select(ExtensionTask.SPEECH, "org.example.speech"))
        assertEquals(1, changes)
        assertTrue(routes.clearAll())
        assertEquals(2, changes)
    }
    @Test fun changingASelectionInvalidatesComposeAndIgnoresRepeatedTaps() {
        val registry = ExtensionRegistry()
        registry.put(ExtensionRecord(manifest()))
        var notifications = 0
        val routes = ExtensionRouting(Store(), registry, changed = { notifications++ })
        val observer = SnapshotStateObserver { it() }
        var invalidated = false
        observer.start()
        try {
            Snapshot.sendApplyNotifications()
            observer.observeReads(Unit, { invalidated = true }) { routes.speech.extensionId }
            repeat(2) { assertTrue(routes.select(ExtensionTask.SPEECH, "org.example.speech")) }
            Snapshot.sendApplyNotifications()
            assertTrue(invalidated)
            assertEquals(1, notifications)
        } finally { observer.stop() }
    }
}
