package io.wutz.apollo.ui.settings

import io.wutz.apollo.data.update.isNewerVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure parts of the downloaded-APK check: digest extraction and the update trust rules. */
class ApkUpdateVerificationTest {
    private val certA = "certificate-a".toByteArray()
    private val certB = "certificate-b".toByteArray()
    private val certC = "certificate-c".toByteArray()

    private fun single(
        current: ByteArray,
        vararg lineage: ByteArray,
    ): SigningIdentity =
        signingIdentity(
            contentsSigners = listOf(current),
            history = lineage.toList().ifEmpty { listOf(current) },
            legacySignatures = null,
            multipleSigners = false,
        )

    private fun trusted(
        installed: SigningIdentity,
        archive: SigningIdentity,
        installedCode: Long = 10203,
        archiveCode: Long = 10203,
        archivePackage: String = RELEASE_APPLICATION_ID,
    ): Boolean =
        isTrustedUpdate(
            installedPackageName = RELEASE_APPLICATION_ID,
            installedVersionCode = installedCode,
            installed = installed,
            archivePackageName = archivePackage,
            archiveVersionCode = archiveCode,
            archive = archive,
        )

    @Test
    fun digestsAreSha256HexOfTheCertificateBytes() {
        val identity = signingIdentity(listOf("abc".toByteArray()), null, null, multipleSigners = false)
        assertEquals(setOf("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"), identity.current)
        assertTrue(identity.history.isEmpty())
    }

    @Test
    fun missingOrEmptySigningInfoFallsBackToLegacySignatures() {
        val fromNull = signingIdentity(null, null, listOf(certA), multipleSigners = false)
        val fromEmpty = signingIdentity(emptyList(), emptyList(), listOf(certA), multipleSigners = false)
        val modern = signingIdentity(listOf(certA), listOf(certA), null, multipleSigners = false)

        assertEquals(modern.current, fromNull.current)
        assertEquals(modern.current, fromEmpty.current)
        assertTrue(signingIdentity(null, null, null, multipleSigners = false).current.isEmpty())
    }

    @Test
    fun multipleSignersCarryNoRotationHistory() {
        val identity = signingIdentity(listOf(certA, certB), listOf(certA, certB), null, multipleSigners = true)
        assertEquals(2, identity.current.size)
        assertTrue(identity.history.isEmpty())
    }

    @Test
    fun releaseCandidatesAndTheFinalShareOneVersionCodeAndStillUpdate() {
        // release.yml: versionCode = MAJOR*10000 + MINOR*100 + PATCH, the -rc.N suffix is ignored.
        val chain = listOf("1.2.3-rc.1", "1.2.3-rc.2", "1.2.3")
        for ((from, to) in chain.zipWithNext()) {
            assertTrue("$to must be offered over $from", isNewerVersion("v$to", from))
            assertTrue("$from -> $to must install", trusted(single(certA), single(certA)))
        }
        assertFalse(isNewerVersion("v1.2.3-rc.1", "1.2.3"))
    }

    @Test
    fun lowerVersionCodeOrForeignPackageIsRejected() {
        assertFalse(trusted(single(certA), single(certA), installedCode = 10204, archiveCode = 10203))
        assertTrue(trusted(single(certA), single(certA), installedCode = 10203, archiveCode = 10204))
        assertFalse(trusted(single(certA), single(certA), archivePackage = "$RELEASE_APPLICATION_ID.dev"))
    }

    @Test
    fun rotatedKeyWhoseLineageContainsTheInstalledCertificateIsAccepted() {
        assertTrue(trusted(installed = single(certA), archive = single(certB, certA, certB)))
        // Already rotated on both sides: identical current signer.
        assertTrue(trusted(installed = single(certB, certA, certB), archive = single(certB, certA, certB)))
    }

    @Test
    fun differentSignerIsRejected() {
        assertFalse(trusted(installed = single(certA), archive = single(certC)))
        // A lineage that never contained the installed certificate.
        assertFalse(trusted(installed = single(certA), archive = single(certB, certC, certB)))
        // Nothing readable on either side fails closed.
        val empty = signingIdentity(null, null, null, multipleSigners = false)
        assertFalse(trusted(installed = empty, archive = single(certA)))
        assertFalse(trusted(installed = single(certA), archive = empty))
    }

    @Test
    fun multipleSignersMustMatchExactly() {
        val ab = signingIdentity(listOf(certA, certB), null, null, multipleSigners = true)
        val ac = signingIdentity(listOf(certA, certC), null, null, multipleSigners = true)
        assertTrue(trusted(installed = ab, archive = ab))
        assertFalse(trusted(installed = ab, archive = ac))
        assertFalse(trusted(installed = single(certA), archive = ab))
    }
}
