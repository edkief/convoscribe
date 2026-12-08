package com.convoscribe.ui.session

import com.convoscribe.sync.ShareApi
import com.convoscribe.sync.ShareLink
import com.convoscribe.sync.SyncException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** [ShareLinkViewModel] (issue #197) against a fake [ShareApi]. */
@OptIn(ExperimentalCoroutinesApi::class)
class ShareLinkViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private class FakeApi(var offered: Boolean = true) : ShareApi {
        val links = mutableListOf<ShareLink>()
        var failure: SyncException? = null
        var offeredCalls = 0
        val created = mutableListOf<Pair<Boolean, Boolean>>()
        private var next = 0

        private fun check() {
            failure?.let { throw it }
        }

        override suspend fun sharingOffered(): Boolean {
            offeredCalls++
            check()
            return offered
        }

        override suspend fun shares(syncId: String): List<ShareLink> {
            check()
            return links.filter { it.syncId == syncId }
        }

        override suspend fun createShare(syncId: String, includeAudio: Boolean, allowQuestions: Boolean): ShareLink {
            check()
            created += includeAudio to allowQuestions
            val link = link("l${next++}", syncId, includeAudio, allowQuestions)
            links.add(0, link)
            return link
        }

        override suspend fun revokeShare(id: String) {
            check()
            links.removeAll { it.id == id }
        }
    }

    companion object {
        fun link(id: String, syncId: String = "s1", includeAudio: Boolean = true, allowQuestions: Boolean = false) =
            ShareLink(id, syncId, "Stand-up", "https://sync.example.com/s/$id", includeAudio, allowQuestions, 1_000L)
    }

    private val syncId = MutableStateFlow<String?>("s1")
    private val synced = MutableStateFlow(setOf("s1"))

    private fun vm(api: ShareApi?) = ShareLinkViewModel(syncId, synced) { api }

    @Test
    fun `is available for a synced session on a server that shares`() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = vm(api)
        advanceUntilIdle()
        assertTrue(vm.state.value.available)

        synced.value = emptySet()
        advanceUntilIdle()
        assertFalse(vm.state.value.available)
        synced.value = setOf("s1")
        advanceUntilIdle()
        assertTrue(vm.state.value.available)
        assertEquals("the server is asked once", 1, api.offeredCalls)
    }

    @Test
    fun `is not available before syncing, without a server, or where it doesn't share`() = runTest(dispatcher) {
        synced.value = emptySet()
        val api = FakeApi()
        val notSynced = vm(api)
        advanceUntilIdle()
        assertFalse(notSynced.state.value.available)
        assertEquals("nothing asked before the session syncs", 0, api.offeredCalls)

        synced.value = setOf("s1")
        val noServer = vm(null)
        val notOffered = vm(FakeApi(offered = false))
        val offline = vm(FakeApi().apply { failure = SyncException("down") })
        advanceUntilIdle()
        assertFalse(noServer.state.value.available)
        assertFalse(notOffered.state.value.available)
        assertFalse(offline.state.value.available)
    }

    @Test
    fun `loads the session's links`() = runTest(dispatcher) {
        val api = FakeApi().apply { links += link("a") }
        api.links += link("other", syncId = "s2")
        val vm = vm(api)
        advanceUntilIdle()
        vm.load()
        advanceUntilIdle()
        assertTrue(vm.state.value.loaded)
        assertEquals(listOf("a"), vm.state.value.links.map { it.id })
    }

    @Test
    fun `makes a link with the options chosen, and sends it`() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = vm(api)
        advanceUntilIdle()
        val sent = mutableListOf<String>()
        val collector = launch { vm.sendLink.collect { sent += it } }
        vm.create(includeAudio = false, allowQuestions = true)
        advanceUntilIdle()
        assertEquals(listOf(false to true), api.created)
        assertEquals(listOf("https://sync.example.com/s/l0"), sent)
        assertEquals(listOf("l0"), vm.state.value.links.map { it.id })
        assertFalse(vm.state.value.busy)

        vm.send(vm.state.value.links.first())
        advanceUntilIdle()
        assertEquals(2, sent.size)
        collector.cancel()
    }

    @Test
    fun `revokes a link`() = runTest(dispatcher) {
        val api = FakeApi().apply { links += link("a") }
        val vm = vm(api)
        advanceUntilIdle()
        vm.load()
        advanceUntilIdle()
        vm.revoke(vm.state.value.links.first())
        advanceUntilIdle()
        assertEquals(emptyList<ShareLink>(), vm.state.value.links)
        assertEquals(emptyList<ShareLink>(), api.links)
    }

    @Test
    fun `says why a request failed, and changes nothing`() = runTest(dispatcher) {
        val api = FakeApi().apply { links += link("a") }
        val vm = vm(api)
        advanceUntilIdle()
        vm.load()
        advanceUntilIdle()

        api.failure = SyncException("offline")
        vm.revoke(vm.state.value.links.first())
        advanceUntilIdle()
        assertEquals(ShareLinkError.OFFLINE, vm.state.value.error)
        assertEquals(listOf("a"), vm.state.value.links.map { it.id })

        api.failure = SyncException("gone", code = 404)
        vm.create(includeAudio = true, allowQuestions = false)
        advanceUntilIdle()
        assertEquals(ShareLinkError.NOT_ON_SERVER, vm.state.value.error)

        api.failure = SyncException("boom", code = 500)
        vm.load()
        advanceUntilIdle()
        assertEquals(ShareLinkError.FAILED, vm.state.value.error)
        assertEquals(listOf("a"), vm.state.value.links.map { it.id })

        vm.dismissError()
        assertNull(vm.state.value.error)
        assertEquals(1, vm.state.value.links.size)
        assertTrue(vm.state.first().available)
    }
}
