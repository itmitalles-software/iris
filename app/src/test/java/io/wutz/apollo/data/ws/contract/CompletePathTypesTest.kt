package io.wutz.apollo.data.ws.contract

import io.wutz.apollo.data.remote.OkHttpProvider
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompletePathTypesTest {
    private val json = OkHttpProvider.json

    @Test
    fun paramsEncodeWordAndSessionAndOmitUnsetKeys() {
        assertEquals(
            buildJsonObject {
                put("word", "@file:src/")
                put("session_id", "s1")
            },
            json.encodeToJsonElement(
                CompletePathParams.serializer(),
                CompletePathParams(word = "@file:src/", sessionId = "s1"),
            ),
        )
    }

    @Test
    fun resultDecodesTheGatewayShapeWithDefaultsAndUnknownKeys() {
        val result =
            json.decodeFromString(
                CompletionItemsResult.serializer(),
                """{"items":[
                    {"text":"@file:a.kt","display":"a.kt","meta":"src"},
                    {"text":"@diff","display":"@diff","meta":"git diff","kind":null,"future":1},
                    {"text":"@folder:src/"}
                ]}""",
            )
        assertEquals(3, result.items.size)
        assertEquals(CompletionItem("@file:a.kt", "a.kt", "src", null), result.items[0])
        assertEquals("", result.items[2].display)
        assertEquals("", result.items[2].meta)
        assertEquals(emptyList<CompletionItem>(), json.decodeFromString(CompletionItemsResult.serializer(), "{}").items)
    }

    @Test
    fun descriptorIsRegisteredWithTheContractName() {
        assertTrue(RpcMethods.COMPLETE_PATH in RpcMethods.all)
        assertEquals("complete.path", RpcMethods.COMPLETE_PATH.name)
    }
}
