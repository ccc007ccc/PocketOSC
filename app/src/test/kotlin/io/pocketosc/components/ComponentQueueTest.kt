package io.pocketosc.components

import io.pocketosc.components.ComponentStoreTest.Reply
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ComponentQueueTest {
    @get:Rule val temp = TemporaryFolder()
    private val data = ByteArray(196_608) { (it % 251).toByte() }
    private val digest = MessageDigest.getInstance("SHA-256").digest(data).hex()
    private fun component(id: String, vararg requires: String) = Component(id, id, "1", Kind.MODEL,
        listOf(Artifact("$id.dat", data.size.toLong(), digest, "https://example.org/$id")), requires.toList())
    private val shared = component("shared")
    private val first = component("first", "shared")
    private val second = component("second", "shared")
    private val catalog = Catalog(listOf(shared, first, second, component("third"), component("fourth"),
        component("wrong").copy(incompatibility = "Wrong device"), component("unsupported", "wrong")))
    private val repo get() = ComponentRepository(catalog, temp.root, identity = null)
    private suspend fun until(check: () -> Boolean) {
        withTimeout(5000) { while (!check()) delay(5) }
    }
    private suspend fun ComponentQueue.start() {
        until { states.values.none { it.phase == Phase.CHECKING } }
    }
    private fun queue(scope: CoroutineScope, repository: ComponentRepository = repo,
                      connect: (String) -> HttpURLConnection) =
        ComponentQueue(repository, scope, newTransfer = { Transfer(connect) }, retryDelay = 1)

    @Test fun migratedWeightsNeedOnlyOneSharedDownloadAndSurviveACancelAndRestart() = runBlocking {
        val legacy = temp.newFolder("models")
        for (model in listOf(first, second)) File(legacy, model.files.single().name).writeBytes(data)
        val repository = ComponentRepository(catalog, temp.root, legacy, identity = null)
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val gate = CountDownLatch(1)
        val queue = queue(this, repository) { url ->
            calls += url.substringAfterLast('/')
            check(gate.await(5, TimeUnit.SECONDS))
            Reply(data)
        }
        queue.start()
        assertEquals(0, legacy.list()!!.size)
        assertTrue(calls.isEmpty())
        for (model in listOf(first, second)) {
            val state = queue.states.getValue(model.id)
            assertTrue(state.installed && !state.ready && !state.resumable)
            assertEquals(shared.transferBytes, state.remaining)
            assertTrue(queue.download(model.id))
        }
        until { calls.isNotEmpty() }
        assertTrue(queue.pause("first", discard = true))
        gate.countDown()
        until { queue.states.getValue("second").ready }
        assertTrue(queue.states.getValue("first").ready)
        assertEquals(listOf("shared"), calls.toList())
        val restarted = queue(this, ComponentRepository(catalog, temp.root, legacy, identity = null)) { error("Network after restart") }
        restarted.start()
        assertTrue(restarted.states.getValue("first").ready && restarted.states.getValue("second").ready)
        assertFalse(restarted.remove("shared"))
    }

    @Test fun sharedDependencyGetsOneWriterAndPausingOneRequestDoesNotStopTheOther() = runBlocking {
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val gate = CountDownLatch(1)
        val queue = queue(this) { url ->
            calls += url.substringAfterLast('/')
            check(gate.await(5, TimeUnit.SECONDS))
            Reply(data)
        }
        queue.start()
        assertTrue(queue.download("first"))
        assertTrue(queue.download("second"))
        assertFalse(queue.download("first"))
        until { calls.size == 1 }
        assertFalse(queue.remove("shared"))
        assertTrue(queue.pause("first", discard = true))
        assertTrue(queue.states.getValue("second").busy)
        gate.countDown()
        until { queue.states.getValue("second").ready }
        assertEquals(listOf("shared", "second"), calls.toList())
        val state = queue.states.getValue("first")
        assertFalse(state.busy)
        assertEquals(data.size.toLong(), state.remaining)
        assertEquals(0L, state.ownBytes)
        assertFalse(queue.remove("shared"))
        assertTrue(queue.download("first"))
        until { queue.states.getValue("first").ready }
        assertEquals(listOf("shared", "second", "first"), calls.toList())
        assertTrue(queue.remove("second"))
        until { queue.states.getValue("second").phase == Phase.MISSING }
        assertFalse(queue.remove("shared"))
        assertTrue(queue.remove("first"))
        until { queue.states.getValue("shared").removable }
        assertTrue(queue.remove("shared"))
        until { queue.states.getValue("shared").disk == 0L }
    }

    @Test fun queuedWorkRespectsParallelismAndCanBeCanceledBeforeItStarts() = runBlocking {
        val gate = CountDownLatch(1)
        val started = AtomicInteger()
        val queue = queue(this) {
            started.incrementAndGet()
            check(gate.await(5, TimeUnit.SECONDS))
            Reply(data)
        }
        queue.start()
        listOf("first", "third", "fourth").forEach { assertTrue(queue.download(it)) }
        until { started.get() == 2 }
        assertEquals(Phase.QUEUED, queue.states.getValue("fourth").phase)
        assertTrue(queue.pause("fourth", discard = true))
        assertFalse(queue.download("unsupported"))
        assertEquals(Phase.UNSUPPORTED, queue.states.getValue("unsupported").phase)
        gate.countDown()
        until { queue.states.values.none { it.busy } }
        assertEquals(3, started.get())
        assertEquals(0L, queue.states.getValue("fourth").disk)
    }

    @Test fun interruptedTransferIsRetriedWithRangeAndCancellingClearsPartial() = runBlocking {
        val count = AtomicInteger()
        val gate = CountDownLatch(1)
        val queue = queue(this) { url ->
            if (url.endsWith("fourth")) {
                object : Reply(data) {
                    override fun getInputStream() = object : FilterInputStream(data.inputStream()) {
                        var reads = 0
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (reads++ > 0) check(gate.await(5, TimeUnit.SECONDS))
                            return super.read(b, off, len)
                        }
                    }
                }
            } else if (count.incrementAndGet() == 1) Reply(data.copyOf(251), length = -1)
            else Reply(data.copyOfRange(251, data.size), 206, "bytes 251-${data.size - 1}/${data.size}")
        }
        queue.start()
        assertTrue(queue.download("third"))
        until { queue.states.getValue("third").ready }
        assertEquals(2, count.get())
        assertTrue(queue.download("fourth"))
        until { queue.states.getValue("fourth").bytes > 0 }
        assertTrue(queue.pause("fourth", discard = true))
        gate.countDown()
        until { queue.states.getValue("fourth").phase == Phase.MISSING }
        assertEquals(0L, queue.states.getValue("fourth").disk)
        assertTrue(queue.states.getValue("third").ready)
    }

    @Test fun permanentErrorsPropagateAndManualRetryCanRecoverBothConsumers() = runBlocking {
        val count = AtomicInteger()
        val queue = queue(this) { if (count.incrementAndGet() == 1) Reply(data, 404) else Reply(data) }
        queue.start()
        queue.download("first")
        queue.download("second")
        until { queue.states.getValue("second").phase == Phase.FAILED }
        assertEquals(1, count.get())
        assertTrue(queue.states.getValue("first").error.contains("404"))
        queue.download("first")
        queue.download("second")
        until { queue.states.values.none { it.busy } }
        assertTrue(queue.states.getValue("first").ready && queue.states.getValue("second").ready)
        assertEquals(4, count.get())
    }

    @Test fun failureOfALaterDependencyStopsAnUnrequestedWriter() = sharedFailure(keepEarly = false)

    @Test fun failureOfALaterDependencyKeepsAnIndependentlyRequestedWriter() = sharedFailure(keepEarly = true)

    private fun sharedFailure(keepEarly: Boolean) = runBlocking {
        val early = component("early")
        val both = component("both", "early", "shared")
        val repository = ComponentRepository(Catalog(listOf(early, shared, first, both)), temp.root, identity = null)
        val streaming = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val queue = queue(this, repository) { url ->
            if (url.endsWith("shared")) {
                check(streaming.await(5, TimeUnit.SECONDS))
                Reply(data, 404)
            } else object : Reply(data) {
                override fun getInputStream() = object : FilterInputStream(data.inputStream()) {
                    var reads = 0
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (reads++ == 1) {
                            streaming.countDown()
                            check(finish.await(5, TimeUnit.SECONDS))
                        }
                        return super.read(b, off, len)
                    }
                }
            }
        }
        queue.start()
        try {
            val roots = if (keepEarly) listOf("both", "first", "early") else listOf("both", "first")
            assertTrue(queue.downloadAll(roots))
            until { queue.states.getValue("first").phase == Phase.FAILED }
            assertEquals(if (keepEarly) Phase.DOWNLOADING else Phase.PAUSING, queue.states.getValue("early").phase)
        } finally {
            finish.countDown()
        }
        until { queue.states.values.none { it.busy } }
        assertTrue(queue.states.values.none { it.requested })
        assertTrue(queue.states.getValue("both").error.contains("404"))
        val state = queue.states.getValue("early")
        assertEquals(keepEarly, state.ready)
        assertEquals(!keepEarly, state.resumable)
    }

    @Test fun persistentOfflineStopsAfterThreeRetriesAndDoesNotHangTheQueue() = runBlocking {
        val count = AtomicInteger()
        val queue = queue(this) { count.incrementAndGet(); throw IOException("offline") }
        queue.start()
        queue.download("first")
        until { queue.states.getValue("first").phase == Phase.FAILED }
        assertEquals(4, count.get())
        assertTrue(queue.states.values.none { it.busy })
    }

    @Test fun bundlesAreAtomicAndShareDownloadAndSpaceEstimates() = runBlocking {
        val repository = repo
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val queue = queue(this, repository) { url -> calls += url; Reply(data) }
        queue.start()
        val roots = listOf("first", "second", "first")
        val bytes = shared.transferBytes
        assertEquals(InstallCost(3 * bytes, 3 * bytes, 3 * bytes), repository.estimate(roots, emptySet()))
        assertEquals(2 * bytes, repository.estimate(roots, setOf("shared")).download)
        assertFalse(queue.downloadAll(emptyList()))
        assertFalse(queue.downloadAll(roots + "unsupported"))
        assertFalse(queue.downloadAll(roots + "unknown"))
        assertTrue(queue.states.values.none { it.requested })
        assertTrue(queue.downloadAll(roots))
        until { roots.all { queue.states.getValue(it).ready } }
        assertEquals(3, calls.size)
        assertEquals(InstallCost.NONE, repository.estimate(roots, setOf("first", "second", "shared")))
    }

    @Test fun confirmationAcceptsOnlyForwardProgressOnTheSameFiles() {
        val plan = mapOf("qnn" to 100L, "engine" to 0L)
        assertTrue(plan.acceptsProgress(plan))
        assertTrue(plan.acceptsProgress(mapOf("engine" to 50L, "qnn" to 101L)))
        assertFalse(plan.acceptsProgress(mapOf("qnn" to 99L, "engine" to 500L)))
        assertFalse(plan.acceptsProgress(plan - "engine"))
        assertFalse(plan.acceptsProgress(plan + ("new" to 0L)))
        assertFalse(plan.acceptsProgress(mapOf("qnn" to 100L, "new" to 0L)))
        assertFalse(mapOf("qnn" to -1L).acceptsProgress(mapOf("qnn" to 10L)))
    }

    @Test fun pauseAllDoesNotStartWaitingWriters() = runBlocking {
        val gate = CountDownLatch(1)
        val writers = AtomicInteger()
        val queue = ComponentQueue(repo, this, parallelism = 1, newTransfer = {
            writers.incrementAndGet()
            Transfer { check(gate.await(5, TimeUnit.SECONDS)); Reply(data) }
        })
        queue.start()
        assertTrue(queue.downloadAll(listOf("first", "second", "third", "fourth")))
        queue.pauseAll()
        gate.countDown()
        until { queue.states.values.none { it.busy } }
        assertEquals(1, writers.get())
        assertTrue(queue.states.values.none { it.requested })
    }

    @Test fun activeLeaseBlocksDeletionAndTamperingIsDetectedBeforeOpening() = runBlocking {
        val repository = repo
        val queue = queue(this, repository) { Reply(data) }
        queue.start()
        assertThrows(IllegalStateException::class.java) { repository.acquire("first") }
        queue.download("first")
        until { queue.states.getValue("first").ready }
        val firstLease = repository.acquire("first")
        val other = repository.acquire("first")
        firstLease.close()
        firstLease.close()
        assertFalse(queue.remove("first"))
        assertEquals(data.size, other.map("first", first.files.single()).remaining())
        assertThrows(IllegalArgumentException::class.java) { other.map("first", second.files.single()) }
        other.close()
        val model = File(repository["first"].installed, "first.dat")
        model.setWritable(true)
        model.writeBytes(ByteArray(data.size))
        assertThrows(IllegalStateException::class.java) { repository.acquire("first") }
        assertTrue(queue.remove("first"))
        assertThrows(IllegalStateException::class.java) { repository.acquire("first") }
        until { queue.states.getValue("first").disk == 0L }
    }
}
