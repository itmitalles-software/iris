package io.wutz.apollo.ui.chat

import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Confirms FileProvider exposes sent files under chat-send/ and rejects paths outside it (#205). */
@RunWith(AndroidJUnit4::class)
class SentFileProviderDeviceTest {
    @Test
    fun fileProviderServesChatSendAndRejectsOutsidePaths() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val authority = "${context.packageName}.fileprovider"
        val sentDir = File(context.filesDir, "chat-send/test-msg")
        val sentFile = File(sentDir, "sample.txt")
        val outsideFile = File(context.filesDir, "outside-secret.txt")
        val payload = "iris-sent-file-check".toByteArray(Charsets.UTF_8)
        try {
            sentDir.mkdirs()
            sentFile.writeBytes(payload)
            outsideFile.writeBytes(payload)

            val uri = FileProvider.getUriForFile(context, authority, sentFile)
            assertEquals("content", uri.scheme)
            val actual = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            assertArrayEquals(payload, actual)

            var rejected = false
            try {
                FileProvider.getUriForFile(context, authority, outsideFile)
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("Expected FileProvider to reject files outside chat-send/", rejected)
        } finally {
            sentFile.delete()
            sentDir.delete()
            outsideFile.delete()
        }
    }
}
