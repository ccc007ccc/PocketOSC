package io.pocketosc.online

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ModelRoutingTest {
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
