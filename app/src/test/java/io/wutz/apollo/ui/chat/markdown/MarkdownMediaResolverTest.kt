package io.wutz.apollo.ui.chat.markdown

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.wutz.apollo.data.local.AuthManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class MarkdownMediaResolverTest {
    @Before
    fun setUp() {
        mockkObject(AuthManager)
        every { AuthManager.isGatedMode() } returns false
    }

    @After
    fun tearDown() {
        unmockkObject(AuthManager)
    }

    @Test
    fun resolveImageUrl_rejectsLocalAndUnknownSchemes() {
        val base = "https://hermes.example"
        assertEquals(
            "",
            MarkdownMediaResolver.resolveImageUrl("file:///data/data/io.wutz.apollo/db", base, "tok", false),
        )
        assertEquals(
            "",
            MarkdownMediaResolver.resolveImageUrl("content://com.android.providers/item/1", base, "tok", false),
        )
        assertEquals("", MarkdownMediaResolver.resolveImageUrl("javascript:alert(1)", base, "tok", false))
        assertEquals("", MarkdownMediaResolver.resolveImageUrl("   ", base, "tok", false))
        // Valid remote host absolute paths still route through GatewayFileClient's download endpoint.
        assertEquals(
            "https://hermes.example/api/files/download?path=%2Fhome%2Fuser%2Fchart.png&token=tok",
            MarkdownMediaResolver.resolveImageUrl("/home/user/chart.png", base, "tok", false),
        )
    }

    @Test
    fun resolveImageUrl_rejectsApiPathTraversalAndOmitsTokenInGatedMode() {
        val base = "https://hermes.example/iris"
        assertEquals("", MarkdownMediaResolver.resolveImageUrl("api/../../other-app/secret.png", base, "tok", false))
        assertEquals("", MarkdownMediaResolver.resolveImageUrl("/api/%2e%2e/secret.png", base, "tok", false))
        assertEquals("", MarkdownMediaResolver.resolveImageUrl("/api/a\\b.png", base, "tok", false))

        assertEquals(
            "https://hermes.example/iris/api/files/img.png?token=tok",
            MarkdownMediaResolver.resolveImageUrl("api/files/img.png", base, "tok", isGatedMode = false),
        )
        assertEquals(
            "https://hermes.example/iris/api/files/img.png",
            MarkdownMediaResolver.resolveImageUrl("api/files/img.png", base, "tok", isGatedMode = true),
        )
    }

    @Test
    fun resolveImageUrl_allowsHttpHttpsAndDataImage() {
        val base = "https://hermes.example"
        assertEquals(
            "https://cdn.example/a.png",
            MarkdownMediaResolver.resolveImageUrl("https://cdn.example/a.png", base, "tok", false),
        )
        assertEquals(
            "data:image/png;base64,AA==",
            MarkdownMediaResolver.resolveImageUrl("data:image/png;base64,AA==", base, "tok", false),
        )
    }

    @Test
    fun externalImageHost_flagsThirdPartyOriginsAndAllowsSameOrigin() {
        val base = "https://hermes.example:9119"
        assertEquals("evil.example", MarkdownMediaResolver.externalImageHost("https://evil.example/video.mp4", base))
        assertNull(MarkdownMediaResolver.externalImageHost("https://hermes.example:9119/api/media/video.mp4", base))
        assertEquals(
            "hermes.example",
            MarkdownMediaResolver.externalImageHost("http://hermes.example:9119/v.mp4", base),
        )
    }
}
