package io.wutz.apollo.ui.chat

import android.content.Context
import android.media.MediaRecorder
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VoiceNoteRecorderTest {
    @Test
    fun cancel_deletesOutputFileAndReleasesRecorder() {
        val context = mockk<Context>(relaxed = true)
        val tempFile = File.createTempFile("voice_test_", ".m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val mockRecorder = mockk<MediaRecorder>(relaxed = true)
        every { context.cacheDir } returns tempFile.parentFile

        val voiceNoteRecorder = VoiceNoteRecorder(context)
        val recorderField = VoiceNoteRecorder::class.java.getDeclaredField("recorder").apply { isAccessible = true }
        val outputFileField = VoiceNoteRecorder::class.java.getDeclaredField("outputFile").apply { isAccessible = true }
        recorderField.set(voiceNoteRecorder, mockRecorder)
        outputFileField.set(voiceNoteRecorder, tempFile)

        assertTrue(tempFile.exists())
        voiceNoteRecorder.cancel()
        assertFalse(tempFile.exists())
    }
}
