package io.pocketosc.online

import io.pocketosc.extensions.*
import io.pocketosc.sharing.ModelOffer
import io.pocketosc.sharing.ModelPeer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ModelRoutingTest {
    @Test fun extensionOwnsItsTaskUntilAnExplicitChangeEvenWhenMissingOrAccountsChange() = runBlocking {
        val accounts = OnlineModels(OnlineVaultTest.ephemeralVault())
        val profile = OnlineProfile(OnlineProvider.GROQ)
        accounts.save(profile, "synthetic-account")
        val store = object : ExtensionRouteStore {
            val data = mutableMapOf<String, String>()
            override fun get(key: String) = data[key]
            var writable = true
            override fun save(speech: String?, translation: String?): Boolean {
                if (!writable) return false
                data.clear()
                speech?.let { data[ExtensionRouting.SPEECH_KEY] = it }
                translation?.let { data[ExtensionRouting.TRANSLATION_KEY] = it }
                return true
            }
        }
        val registry = ExtensionRegistry()
        val id = "org.example.cloud"
        val record = ExtensionRecord(ExtensionManifest(id, "Example", version = "1.0.0",
            capabilities = ExtensionCapability.entries.toSet(), runtimes = setOf(ExtensionRuntime.CLOUD)))
        registry.put(record)
        val overrides = ExtensionRouting(store, registry)
        val routes = ModelRouting(accounts, { false }, overrides) { _, _ -> }
        assertTrue(routes.select(false, profile))
        assertTrue(overrides.select(ExtensionTask.TRANSLATION, id))
        assertTrue(routes.external && routes.cloud(false))
        assertNull(routes.translation)
        assertEquals(profile.provider, accounts.selected.text)
        store.writable = false
        assertFalse(routes.select(false, null))
        assertTrue(overrides.storageFailure)
        assertEquals(profile.provider, accounts.selected.text)
        assertEquals(id, routes.extension(false)?.id)
        store.writable = true
        overrides.dismissStorageFailure()
        registry.remove(id)
        assertTrue(routes.external && !routes.local(false))
        assertEquals(ModelRoute.Extension(id, null), routes.current(false))
        val reopened = ModelRouting(accounts, { false }, ExtensionRouting(store, registry)) { _, _ -> }
        assertNull(reopened.translation)
        assertEquals(routes.current(false), reopened.current(false))
        assertTrue(routes.select(true, profile))
        accounts.deleteKey(profile.provider, routes::accountChanged)
        assertTrue(routes.local(true))
        assertEquals(id, routes.extension(false)?.id)
        assertTrue(routes.select(false, null))
        assertTrue(routes.local(false) && !overrides.hasSelection)
        registry.put(record)
        assertTrue(overrides.select(ExtensionTask.SPEECH, id))
        val peer = ModelPeer(ModelOffer("ASR", "MT"), "local")
        assertTrue(routes.selectPeer(peer, false, true))
        assertEquals(id, routes.extension(true)?.id)
        assertSame(peer, routes.peer(false))
        routes.clear()
        assertFalse(routes.external)
        assertFalse(overrides.hasSelection)
    }

    @Test fun lanGrantsArePerTaskSessionOnlyAndNeverRestoreAPaidFallback() = runBlocking {
        val accounts = OnlineModels(OnlineVaultTest.ephemeralVault())
        val profile = OnlineProfile(OnlineProvider.GROQ)
        accounts.save(profile, "synthetic-account-key")
        var busy = false
        val local = mutableListOf<Pair<Boolean, Boolean>>()
        fun open() = ModelRouting(accounts, { busy }) { speech, text -> local.add(speech to text) }
        val routes = open()
        assertTrue(routes.select(true, profile))
        assertTrue(routes.select(false, profile))
        val peer = ModelPeer(ModelOffer("ASR", "MT"), "synthetic")
        val speechOnly = ModelPeer(ModelOffer("ASR", ""), "synthetic")
        assertFalse(routes.selectPeer(speechOnly, true, true))
        assertFalse(routes.selectPeer(peer, false, false))
        busy = true
        assertFalse(routes.selectPeer(peer, true, true))
        busy = false
        assertTrue(routes.selectPeer(speechOnly, true, false))
        assertEquals(profile, routes.translation)
        assertSame(speechOnly, routes.peer(true))
        assertTrue(routes.shared && routes.online)
        assertEquals(false to false, local.last())
        assertNull(open().speech)
        assertEquals(profile, open().translation)
        assertTrue(routes.selectPeer(peer, true, true))
        assertFalse(routes.online)
        assertFalse(open().external)
        routes.accountChanged(profile.provider)
        assertSame(peer, routes.peer(false))
        routes.returnToLocal(true)
        assertEquals(true to false, local.last())
        routes.clear()
        assertEquals(true to true, local.last())
        assertFalse(routes.external)
    }

    @Test fun confirmedChoicesSurviveRestartButNeverFollowAnAccountEdit() = runBlocking {
        val accounts = OnlineModels(OnlineVaultTest.ephemeralVault())
        val speech = OnlineProfile(OnlineProvider.DASHSCOPE)
        val text = OnlineProfile(OnlineProvider.CUSTOM, "https://translation.example/v1", "custom-text")
        val local = mutableListOf<Pair<Boolean, Boolean>>()
        var busy = false
        fun session() = ModelRouting(accounts, { busy }) { a, b -> local.add(a to b) }
        val routing = session()
        assertTrue(routing.available(true).isEmpty())
        assertFalse(routing.select(true, speech))
        accounts.save(speech, "synthetic-speech-token")
        accounts.save(text, "synthetic-text-token")
        assertFalse(routing.online)
        assertTrue(local.isEmpty())
        assertFalse(routing.select(true, text))
        assertTrue(routing.select(false, text))
        assertEquals(true to false, local.last())
        busy = true
        assertFalse(routing.select(false, null))
        assertFalse(routing.select(true, speech))
        busy = false
        assertTrue(routing.select(true, speech))
        assertEquals(false to false, local.last())
        val reopened = session()
        assertEquals(speech, reopened.speech)
        assertEquals(text, reopened.translation)
        accounts.save(text.copy(translationModel = "new-id"), invalidate = routing::accountChanged)
        assertEquals(speech, routing.speech)
        assertNull(routing.translation)
        assertNull(session().translation)
        assertEquals(speech, session().speech)
        assertFalse(routing.select(false, text))
        assertEquals(false to true, local.last())
        accounts.deleteKey(speech.provider, routing::accountChanged)
        assertFalse(routing.online)
        assertEquals(true to true, local.last())
        assertFalse(routing.select(true, speech))
        assertFalse(session().online)
    }

    @Test fun aLocalChoiceAndClearingBothAlsoPersist() = runBlocking {
        val accounts = OnlineModels(OnlineVaultTest.ephemeralVault())
        val provider = OnlineProfile(OnlineProvider.GROQ)
        accounts.save(provider, "synthetic-account-key")
        fun open() = ModelRouting(accounts, { false }) { _, _ -> }
        assertFalse(open().online)
        assertTrue(open().select(true, provider))
        assertTrue(open().select(false, provider))
        open().returnToLocal(true)
        assertNull(open().speech)
        assertEquals(provider, open().translation)
        assertTrue(open().select(false, null))
        assertFalse(open().online)
        assertTrue(open().select(true, provider))
        assertTrue(open().select(false, provider))
        open().clear()
        assertFalse(open().online)
        assertTrue(accounts.hasKey(provider))
    }

    @Test fun missingOrIncompatibleAccountsAndReplacedKeysCannotReactivate() = runBlocking {
        val accounts = OnlineModels(OnlineVaultTest.ephemeralVault())
        val text = OnlineProfile(OnlineProvider.MOONSHOT)
        fun open() = ModelRouting(accounts, { false }) { _, _ -> }
        accounts.save(text, "synthetic-1")
        accounts.selected = SelectedProviders(text.provider, OnlineProvider.CUSTOM)
        assertFalse(open().online)
        assertEquals(SelectedProviders(), accounts.selected)
        assertTrue(open().select(false, text))
        accounts.save(text, "synthetic-2")
        assertFalse(open().online)
        assertTrue(open().select(false, text))
        accounts.deleteKey(text.provider)
        assertFalse(open().online)
        accounts.save(text, "synthetic-3")
        assertFalse(open().online)
    }

    @Test fun cancelledAccountChangeRequiresFreshConsentWithoutOverwritingExistingSettings() = runBlocking {
        val accounts = OnlineModels(OnlineVaultTest.ephemeralVault())
        val first = OnlineProfile(OnlineProvider.DASHSCOPE)
        accounts.save(first, "synthetic-account")
        val routing = ModelRouting(accounts, { false }) { _, _ -> }
        assertTrue(routing.select(true, first))
        assertTrue(routing.select(false, first))
        val initialRevision = routing.accountsRevision
        try {
            accounts.save(first.copy(translationModel = "changed")) { provider ->
                assertFalse(routing.editable)
                routing.accountChanged(provider)
                assertFalse(routing.online)
                assertFalse(routing.select(false, first))
                throw CancellationException("Simulated editor teardown")
            }
            fail("Account write was not cancelled")
        } catch (_: CancellationException) { }
        assertTrue(routing.editable)
        assertFalse(routing.online)
        assertEquals(SelectedProviders(), accounts.selected)
        assertTrue(routing.accountsRevision > initialRevision)
        assertEquals(first, accounts.profile(first.provider))
        assertTrue(routing.select(false, first))
    }
}
