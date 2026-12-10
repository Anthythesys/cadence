package com.cadence.app.update

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure JVM tests for the [UpdateVersion] comparator — no Android, no network.
 *
 * Two questions are covered, because the comparator answers both:
 *  * [UpdateVersion.compare] is the semver total order used to rank versions.
 *  * [UpdateVersion.isUpdateAvailable] decides whether a GitHub tag is offered to the
 *    installed `versionName`.
 */
class UpdateVersionTest {

    @Test
    fun `semver total order across patch minor and prerelease`() {
        assertTrue(UpdateVersion.compare("1.0.0", "1.0.1") < 0)
        assertTrue(UpdateVersion.compare("1.0.1", "1.1.0") < 0)
        // A pre-release sorts *before* its own release.
        assertTrue(UpdateVersion.compare("1.1.0-alpha", "1.1.0") < 0)
        assertTrue(UpdateVersion.compare("1.1.0", "1.1.0-alpha") > 0)
        // …but after the previous release.
        assertTrue(UpdateVersion.compare("1.0.1", "1.1.0-alpha") < 0)

        val ordered = listOf("1.0.0", "1.0.1", "1.1.0-alpha", "1.1.0")
        for (i in 0 until ordered.size - 1) {
            assertTrue(
                UpdateVersion.compare(ordered[i], ordered[i + 1]) < 0,
                "${ordered[i]} must precede ${ordered[i + 1]}"
            )
        }
        assertEquals(0, UpdateVersion.compare("1.1.0", "1.1.0"))
    }

    @Test
    fun `installed release is offered a pre-release of the same core`() {
        // The exact production case: versionName 0.1.0 vs GitHub's first artefact v0.1-alpha.
        assertTrue(UpdateVersion.isUpdateAvailable("0.1-alpha.1", "0.1.0"))
        assertTrue(UpdateVersion.isUpdateAvailable("0.1-alpha", "0.1.0"))
        assertTrue(UpdateVersion.isUpdateAvailable("v0.1-alpha.1", "0.1.0"))
        assertTrue(UpdateVersion.isUpdateAvailable("0.2.0", "0.1-alpha.1"))
        // The total order itself stays semver-strict: 0.1-alpha.1 precedes 0.1.0. The eager
        // "offered anyway" rule lives in isUpdateAvailable only — see UpdateVersion's docs.
        assertTrue(UpdateVersion.compare("0.1-alpha.1", "0.1.0") < 0)
        assertTrue(UpdateVersion.compare("0.1.0", "0.1-alpha.1") > 0)
    }

    @Test
    fun `equal versions and unreleased tags offer no update`() {
        assertFalse(UpdateVersion.isUpdateAvailable("0.1.0", "0.1.0"))
        assertFalse(UpdateVersion.isUpdateAvailable("v0.1.0", "0.1.0"))
        assertFalse(UpdateVersion.isUpdateAvailable("0.0.9", "0.1.0"))
        assertFalse(UpdateVersion.isUpdateAvailable("0.0.9", "0.1-alpha.1"))
        // Device on 0.1-alpha.1 → the 0.1.0 release *is* an update (release beats pre-release).
        assertTrue(UpdateVersion.isUpdateAvailable("0.1.0", "0.1-alpha.1"))
        // Unparseable junk never offers anything.
        assertFalse(UpdateVersion.isUpdateAvailable("nightly", "0.1.0"))
        assertFalse(UpdateVersion.isUpdateAvailable(null, "0.1.0"))
        assertFalse(UpdateVersion.isUpdateAvailable("0.2.0", null))
    }

    @Test
    fun `pre-release identifiers compare numerically then lexically`() {
        // Numeric identifiers compare numerically, not as strings.
        assertTrue(UpdateVersion.compare("1.0.0-alpha.2", "1.0.0-alpha.10") < 0)
        // A longer identifier list wins when the common prefix is equal.
        assertTrue(UpdateVersion.compare("1.0.0-alpha", "1.0.0-alpha.1") < 0)
        // Numeric identifiers rank below alphanumeric ones.
        assertTrue(UpdateVersion.compare("1.0.0-1", "1.0.0-alpha") < 0)
        assertFalse(UpdateVersion.isUpdateAvailable("1.0.0-alpha.2", "1.0.0-alpha.10"))
        assertTrue(UpdateVersion.isUpdateAvailable("1.0.0-alpha.10", "1.0.0-alpha.2"))
        assertTrue(UpdateVersion.isUpdateAvailable("1.0.0-beta", "1.0.0-alpha"))
        // Release beats a pre-release of the same core.
        assertTrue(UpdateVersion.isUpdateAvailable("1.0.0", "1.0.0-beta"))
    }

    @Test
    fun `two component tags pad the patch and build metadata is ignored`() {
        assertEquals(SemanticVersion(1, 2, 0, emptyList()), UpdateVersion.parse("v1.2"))
        assertEquals(0, UpdateVersion.compare("v1.2", "1.2.0"))
        assertEquals(0, UpdateVersion.compare("1.2.0+build.7", "1.2.0"))
        assertTrue(UpdateVersion.isUpdateAvailable("v1.2", "1.1.9"))
    }

    @Test
    fun `leading v is stripped and malformed tags parse as null`() {
        assertEquals("0.1-alpha", UpdateVersion.normalize("v0.1-alpha"))
        assertEquals("1.2.3", UpdateVersion.normalize("v1.2.3"))
        assertNull(UpdateVersion.parse("v"))
        assertNull(UpdateVersion.parse("vx.y.z"))
        assertNull(UpdateVersion.parse(""))
        assertNull(UpdateVersion.parse(null))
        assertNull(UpdateVersion.parse("1.2.3.4"))
        // A non-parsing candidate degrades to a stable string comparison, never a crash.
        assertTrue(UpdateVersion.compare("nightly", "0.1.0") != 0)
    }
}