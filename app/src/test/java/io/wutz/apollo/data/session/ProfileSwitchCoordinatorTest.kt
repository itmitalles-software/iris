package io.wutz.apollo.data.session

import io.mockk.Ordering
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.SetActiveProfileRequest
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.data.ws.HermesWsConnection
import io.wutz.apollo.testutil.MainDispatcherRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response

/**
 * The switch coordinator is the single atomic profile-switch flow — every
 * surface (Profiles screen, future quick-switch) routes through it. These
 * tests pin the ORDER of operations, because chat's fresh-session behavior
 * depends on the switch broadcast landing BEFORE the socket re-dial.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProfileSwitchCoordinatorTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher
    private lateinit var mockApi: HermesApiService
    private lateinit var mockWs: HermesWsConnection

    @Before
    fun setUp() {
        // setMain is REQUIRED, and it is NOT the thing that used to bleed.
        //
        // The leak was mockkStatic(Dispatchers::class) -- absent here, keep it that
        // way. Avoiding setMain as well was the actual bug: with no setMain,
        // Dispatchers.Main is the JVM's "missing" dispatcher, and switchProfile's
        // _switched.tryEmit resumes collectors onto Main. Once ANY earlier class in
        // the same test JVM has installed and then reset a TestMainDispatcher,
        // dispatching to Main throws -- which is exactly why this class passed 5/5
        // in isolation but lost 4 tests in full-suite runs (2x DispatchException
        // "Dispatchers.Main threw an exception", 2x "test body did not run to
        // completion"). Every other test class here already does this.
        // Drive the coordinator's network hops on the test dispatcher instead of a
        // live IO thread pool. With real Dispatchers.IO the mocked calls were
        // recorded from a different thread and the Ordering.SEQUENCE assertions
        // became load-dependent -- green on an idle machine, 2 failures while the
        // emulator saturated the CPU.
        ProfileSwitchCoordinator.ioDispatcher = testDispatcher

        mockkObject(ApiClient)
        mockApi = mockk(relaxed = true)
        every { ApiClient.hermesApi } returns mockApi

        mockkObject(AuthManager)
        every { AuthManager.setActiveProfileId(any()) } returns Unit

        mockWs = mockk(relaxed = true)
        every { mockWs.disconnect(any()) } returns Unit
        every { mockWs.connect() } returns Unit
        ProfileSwitchCoordinator.wsClient = mockWs
    }

    @After
    fun tearDown() {
        ProfileSwitchCoordinator.ioDispatcher = Dispatchers.IO
        ProfileSwitchCoordinator.wsClient = HermesWsClient
        unmockkAll()
    }

    @Test
    fun `success flips server then persists selection then re-dials socket`() =
        runTest {
            coEvery { mockApi.setActiveProfile(any()) } returns Response.success(Unit)

            val result = ProfileSwitchCoordinator.switchProfile("meow")

            assertTrue(result is NetworkResult.Success)
            coVerify { mockApi.setActiveProfile(SetActiveProfileRequest("meow")) }
            // Ordering.ORDERED, not SEQUENCE: the point of this test is the relative
            // ORDER of the switch steps. SEQUENCE also demands that NO other call
            // touches the mocked objects in between, which is untestable in a shared
            // test JVM -- real-thread tests (HermesWsClientTest) leave background
            // ticket-mint retries calling AuthManager.getBaseUrl()/getServerStore()
            // for the rest of the process. Under load those 18 foreign calls landed
            // inside the verification window and failed the exact-count check even
            // though all 5 steps fired in the correct order (proven by the MockK
            // call trace: 1) setActiveProfileId 2) rebuild ... 21) sync 22)
            // disconnect 23) connect). ORDER keeps the order-pinning and ignores
            // foreign traffic.
            verify(ordering = Ordering.ORDERED) {
                AuthManager.setActiveProfileId("meow")
                mockWs.disconnect(clearPendingMessages = true)
                mockWs.connect()
            }
        }

    @Test
    fun `success broadcasts the switch so chat wipes before the re-dial`() =
        runTest {
            coEvery { mockApi.setActiveProfile(any()) } returns Response.success(Unit)
            // Subscribe BEFORE the switch — exactly how ChatViewModel does it.
            val received = Channel<String>(Channel.UNLIMITED)
            backgroundScope.launch {
                ProfileSwitchCoordinator.switched.collect { received.send(it) }
            }
            runCurrent()

            ProfileSwitchCoordinator.switchProfile("meow")
            runCurrent()

            // The broadcast is buffered with capacity 1, so chat observes the
            // wipe BEFORE gateway.ready arrives on the re-dialed socket and
            // auto-creates the fresh session (desktop requestFreshSession).
            assertEquals("meow", received.tryReceive().getOrNull())
        }

    @Test
    fun `failure touches nothing`() =
        runTest {
            coEvery { mockApi.setActiveProfile(any()) } returns errorResponse(500)

            val result = ProfileSwitchCoordinator.switchProfile("meow")

            assertTrue(result is NetworkResult.Failure)
            verify(exactly = 0) { AuthManager.setSelectedProfileId(any()) }
            verify(exactly = 0) { AuthManager.setActiveProfileId(any()) }
            verify(exactly = 0) { mockWs.disconnect(any()) }
            verify(exactly = 0) { mockWs.connect() }
        }

    @Test
    fun `connection switch re-homes selection retrofit and socket in order`() =
        runTest {
            every { AuthManager.setSelectedProfileId(any()) } returns Unit
            every { ApiClient.rebuild() } returns Unit
            coEvery { AuthManager.syncCookieStoreForProfile(any()) } returns Unit

            ProfileSwitchCoordinator.switchConnectionProfile("prof-2")

            // Disconnect first so no in-flight socket can observe a partially
            // switched REST/cookie configuration. Selection and cookie sync must
            // complete before Retrofit is rebuilt and the switch is broadcast.
            coVerify(ordering = Ordering.ORDERED) {
                mockWs.disconnect(clearPendingMessages = true)
                AuthManager.setSelectedProfileId("prof-2")
                AuthManager.syncCookieStoreForProfile("prof-2")
                ApiClient.rebuild()
            }
            coVerify(exactly = 1) { mockWs.connect() }
        }

    @Test
    fun `prepare connection profile rehomes state without dialing socket`() =
        runTest {
            every { AuthManager.setSelectedProfileId(any()) } returns Unit
            every { ApiClient.rebuild() } returns Unit
            coEvery { AuthManager.syncCookieStoreForProfile(any()) } returns Unit

            ProfileSwitchCoordinator.prepareConnectionProfile("prof-2")

            coVerify(ordering = Ordering.ORDERED) {
                mockWs.disconnect(clearPendingMessages = true)
                AuthManager.setSelectedProfileId("prof-2")
                AuthManager.syncCookieStoreForProfile("prof-2")
                ApiClient.rebuild()
            }
            verify(exactly = 0) { mockWs.connect() }
        }

    @Test
    fun `connection switch broadcasts so chat wipes before the re-dial`() =
        runTest {
            every { AuthManager.setSelectedProfileId(any()) } returns Unit
            every { ApiClient.rebuild() } returns Unit
            coEvery { AuthManager.syncCookieStoreForProfile(any()) } returns Unit
            // Subscribe BEFORE the switch — exactly how ChatViewModel does it.
            val received = Channel<String>(Channel.UNLIMITED)
            backgroundScope.launch {
                ProfileSwitchCoordinator.connectionSwitched.collect { received.send(it) }
            }
            runCurrent()

            ProfileSwitchCoordinator.switchConnectionProfile("prof-2")
            runCurrent()

            assertEquals("prof-2", received.tryReceive().getOrNull())
        }

    private fun <T> errorResponse(code: Int): Response<T> = Response.error(code, "{}".toResponseBody(null))

    @Test
    fun `renaming the active profile moves the app to the normalized new name`() =
        runTest {
            every { AuthManager.activeProfileId } returns MutableStateFlow("work")
            coEvery { mockApi.setActiveProfile(any()) } returns Response.success(Unit)

            ProfileSwitchCoordinator.followProfileChange("work", " Office ")

            coVerify(exactly = 1) { mockApi.setActiveProfile(SetActiveProfileRequest("office")) }
            verify(ordering = Ordering.ORDERED) {
                AuthManager.setActiveProfileId("office")
                mockWs.disconnect(clearPendingMessages = true)
                mockWs.connect()
            }
        }

    @Test
    fun `deleting the active profile falls back to default even when the server call fails`() =
        runTest {
            every { AuthManager.activeProfileId } returns MutableStateFlow("work")
            coEvery { mockApi.setActiveProfile(any()) } returns errorResponse(400)

            ProfileSwitchCoordinator.followProfileChange("work")

            verify(exactly = 1) { AuthManager.setActiveProfileId("default") }
            verify(exactly = 1) { mockWs.connect() }
        }

    @Test
    fun `changing another profile or the display name of default does not switch`() =
        runTest {
            val active = MutableStateFlow<String?>("work")
            every { AuthManager.activeProfileId } returns active

            ProfileSwitchCoordinator.followProfileChange("play", "games")
            active.value = "default"
            ProfileSwitchCoordinator.followProfileChange("default", "Home")

            coVerify(exactly = 0) { mockApi.setActiveProfile(any()) }
            verify(exactly = 0) { AuthManager.setActiveProfileId(any()) }
            verify(exactly = 0) { mockWs.disconnect(any()) }
        }
}
