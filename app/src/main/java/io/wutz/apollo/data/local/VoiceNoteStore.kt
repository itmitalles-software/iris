package io.wutz.apollo.data.local

import java.io.File
import java.security.MessageDigest

/**
 * Voice notes that are not transcribed yet. A clip moves here before the upload and is deleted only when
 * the server has answered, so an error, a missing connection or the end of the process does not lose it.
 * Every server and profile sees only its own clips; logout removes all of them.
 */
class VoiceNoteStore(
    filesDir: File,
) {
    private val directory = File(filesDir, VOICE_NOTES_DIRECTORY)

    /** Takes over [clip]. Returns its new place, or [clip] itself when it cannot be moved. */
    fun keep(
        clip: File,
        scope: DataScope?,
    ): File {
        directory.mkdirs()
        val kept = File(directory, "${prefix(scope)}${System.currentTimeMillis()}_${clip.name}")
        if (clip.renameTo(kept)) return kept
        return runCatching {
            clip.copyTo(kept, overwrite = true)
            clip.delete()
            kept
        }.getOrElse {
            kept.delete()
            clip
        }
    }

    /** The kept clips of [scope], oldest first. */
    fun list(scope: DataScope?): List<File> {
        val prefix = prefix(scope)
        return directory.listFiles { file -> file.name.startsWith(prefix) }.orEmpty().sortedBy { it.name }
    }

    fun clear() {
        directory.deleteRecursively()
    }

    private fun prefix(scope: DataScope?): String {
        val key = scope?.persistentKey().orEmpty().toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(key).take(8)
        return hash.joinToString("", postfix = "_") { "%02x".format(it) }
    }
}

private const val VOICE_NOTES_DIRECTORY = "voice_notes"
