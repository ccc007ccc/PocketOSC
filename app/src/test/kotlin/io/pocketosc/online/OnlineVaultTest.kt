package io.pocketosc.online

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Uses ephemeral JVM AES keys and clearly marked synthetic bearer values, never the Android store. */
class OnlineVaultTest {
    private class Records : OnlineRecords {
        val rows = mutableMapOf<OnlineProvider, OnlineRecord>()
        var failSelection = false
        override var selected = SelectedProviders()
            set(value) {
                if (failSelection) failOnline(OnlineError.STORAGE)
                field = value
            }
        override fun read(provider: OnlineProvider) = rows[provider]
        override fun write(record: OnlineRecord, selected: SelectedProviders) {
            rows[record.profile.provider] = record
            this.selected = selected
        }
        fun write(record: OnlineRecord) = write(record, selected)
    }
    private class Keys : OnlineKeys {
        val aliases = mutableMapOf<OnlineProvider, SecretKey>()
        override fun key(provider: OnlineProvider, create: Boolean): SecretKey {
            if (!create) return aliases.getValue(provider)
            return aliases.getOrPut(provider) { KeyGenerator.getInstance("AES").generateKey() }
        }
        override fun delete(provider: OnlineProvider) { aliases.remove(provider) }
    }

    internal companion object {
        fun ephemeralVault() = OnlineVault(Records(), Keys())
    }

    private val records = Records()
    private val keys = Keys()
    private val vault = OnlineVault(records, keys)
    private val first = OnlineProfile(OnlineProvider.CUSTOM, "https://office.example/api/v1", "model")
    private val other = OnlineProfile(OnlineProvider.OPENAI)

    @Test fun failedRouteWriteDoesNotEnableAnOnlineTask() = runBlocking {
        val accounts = OnlineModels(vault)
        accounts.save(other, "synthetic-credential")
        var local = true to true
        val routing = ModelRouting(accounts, { false }) { speech, text -> local = speech to text }
        records.failSelection = true
        assertFalse(routing.select(false, other))
        assertTrue(routing.storageFailure)
        assertFalse(routing.online)
        assertEquals(true to true, local)
        assertEquals(SelectedProviders(), accounts.selected)
        records.failSelection = false
        assertTrue(routing.select(false, other))
        assertFalse(routing.storageFailure)
        assertEquals(true to false, local)
    }

    private suspend fun expect(reason: OnlineError, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected $reason")
        } catch (e: OnlineException) {
            assertEquals(reason, e.reason)
            assertNull(e.cause)
            assertEquals(reason.name, e.message)
        }
    }

    @Test fun canonicalAddressReusesOnlyItsOwnSecretAndDeleteRevokesIt() = runBlocking {
        assertFalse(vault.hasKey(first))
        vault.save(first.copy(baseUrl = "https://OFFICE.example:443/api/v1/"), "synthetic-first-bearer")
        vault.save(other, "synthetic-second-bearer")
        assertEquals(first, vault.profile(first.provider))
        val record = records.read(first.provider)!!
        assertNotNull(record.sealed)
        assertFalse(record.sealed!!.contains("synthetic"))
        assertFalse(record.profile.toString().contains("synthetic"))
        val authorization = vault.authorization(first)
        assertFalse(authorization.toString().contains("synthetic"))
        expect(OnlineError.UNEXPECTED_RESPONSE) { authorization.checkPublic("echo synthetic-first-bearer") }
        assertTrue(vault.hasKey(first))
        val changed = first.copy(translationModel = "other/text")
        vault.save(changed, "")
        assertEquals(changed, vault.profile(first.provider))
        assertTrue(vault.hasKey(changed))
        for (address in listOf("https://office.example/v1", "https://office.example:444/api/v1",
            "https://different.example/api/v1")) {
            val edited = first.copy(baseUrl = address)
            assertFalse(vault.hasKey(edited))
            expect(OnlineError.KEY_REQUIRED) { vault.authorization(edited) }
            expect(OnlineError.KEY_REQUIRED) { vault.save(edited, "") }
            vault.authorization(edited, "synthetic-preview")
            assertEquals(changed, vault.profile(first.provider))
        }
        vault.deleteKey(first.provider)
        assertFalse(vault.hasKey(changed))
        assertFalse(keys.aliases.containsKey(first.provider))
        assertTrue(vault.hasKey(other))
        assertEquals(changed, vault.profile(first.provider))
        expect(OnlineError.KEY_REQUIRED) { vault.authorization(first) }
        expect(OnlineError.UNEXPECTED_RESPONSE) { vault.authorization(other).checkPublic("synthetic-second-bearer") }
    }

    @Test fun storedCiphertextCannotBeMovedToANewAddressOrAnotherProvider() = runBlocking {
        vault.save(first, "synthetic-ephemeral-a")
        val from = records.read(first.provider)!!
        val another = first.copy(baseUrl = "https://elsewhere.example/api")
        records.write(OnlineRecord(another, from.sealed))
        expect(OnlineError.STORAGE) { vault.authorization(another) }
        keys.aliases[other.provider] = keys.aliases.getValue(first.provider)
        records.write(OnlineRecord(other, from.sealed))
        expect(OnlineError.STORAGE) { vault.authorization(other) }
        records.write(OnlineRecord(first, "!"))
        expect(OnlineError.STORAGE) { vault.authorization(first) }
    }

    @Test fun rejectNewlinesAndNeverSaveAKeyAsAModelOrAddress() = runBlocking {
        for (value in listOf("synthetic\nother", "Bearer synthetic", "  ", "值", "x".repeat(4097))) {
            expect(OnlineError.INVALID_KEY) { vault.save(first, value) }
        }
        expect(OnlineError.INVALID_KEY) { vault.save(first.copy(translationModel = "synthetic"), "synthetic") }
        expect(OnlineError.INVALID_KEY) { vault.save(first.copy(baseUrl = "https://office.example/synthetic"), "synthetic") }
        assertTrue(records.rows.isEmpty())
    }
}
