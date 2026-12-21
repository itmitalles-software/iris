package io.wutz.apollo.data.remote

import io.wutz.apollo.data.model.CustomEndpointRequest
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/** Routes, methods and bodies of the custom-endpoints calls against a mock server (issue #38). */
class CustomEndpointsApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: HermesApiService

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api =
            Retrofit
                .Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(OkHttpProvider.json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(HermesApiService::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun ok(body: String = """{"endpoints":[],"current":{}}""") =
        MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun `list is a GET on the collection`() =
        runBlocking {
            server.enqueue(ok("""{"endpoints":[{"id":"a","name":"A"}],"current":{"provider":"a"}}"""))
            val body = api.getCustomEndpoints().body()!!
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/api/providers/custom-endpoints", request.path)
            assertEquals("a", body.endpoints.single().id)
        }

    @Test
    fun `validate and save are POSTs with the key in the body only`() =
        runBlocking {
            val payload = CustomEndpointRequest(name = "N", baseUrl = "http://h/v1", model = "m", apiKey = "sk-1")
            server.enqueue(ok("""{"ok":true,"reachable":true,"message":"","models":["m"]}"""))
            server.enqueue(ok("""{"endpoints":[],"current":{},"ok":true,"id":"n"}"""))

            assertTrue(api.validateCustomEndpoint(payload).body()!!.ok)
            api.saveCustomEndpoint(payload)

            val validate = server.takeRequest()
            assertEquals("POST", validate.method)
            assertEquals("/api/providers/custom-endpoints/validate", validate.path)
            assertTrue(validate.body.readUtf8().contains(""""api_key":"sk-1""""))
            val save = server.takeRequest()
            assertEquals("POST", save.method)
            assertEquals("/api/providers/custom-endpoints", save.path)
        }

    @Test
    fun `activate and delete address the endpoint by its escaped id`() =
        runBlocking {
            server.enqueue(ok("""{"ok":true,"provider":"Local 8000","model":"m"}"""))
            server.enqueue(ok("""{"endpoints":[],"current":{},"ok":true}"""))

            val activated = api.activateCustomEndpoint("Local 8000").body()!!
            api.deleteCustomEndpoint("local-127.0.0.1:8283")

            val activate = server.takeRequest()
            assertEquals("POST", activate.method)
            assertEquals("/api/providers/custom-endpoints/Local%208000/activate", activate.path)
            assertEquals("m", activated.model)
            val delete = server.takeRequest()
            assertEquals("DELETE", delete.method)
            assertEquals("/api/providers/custom-endpoints/local-127.0.0.1:8283", delete.path)
        }
}
