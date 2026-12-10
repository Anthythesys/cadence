package com.cadence.app.update

/**
 * A parsed, semver-ish version tag.
 *
 * Cadence tags GitHub releases as `v0.1-alpha`, `v0.2.3` or `v0.2-beta.1`, so the parser
 * accepts the leading `v`, a two- or three-part numeric core (a missing patch defaults to 0)
 * and an optional pre-release suffix (`1.1.0-alpha.2`). Build metadata (`+build`) is accepted
 * and ignored, per semver.
 *
 * @param major      Core major component.
 * @param minor      Core minor component.
 * @param patch      Core patch component (0 when the tag omits it, e.g. `0.1-alpha`).
 * @param prerelease Dot-separated pre-release identifiers, empty for a plain release.
 */
data class SemanticVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val prerelease: List<String>
) {
    /** True when the version carries a pre-release suffix such as `-alpha.1`. */
    val isPrerelease: Boolean get() = prerelease.isNotEmpty()

    /** Human-readable form, used in logs. */
    override fun toString(): String = buildString {
        append(major).append('.').append(minor).append('.').append(patch)
        if (prerelease.isNotEmpty()) append('-').append(prerelease.joinToString("."))
    }
}

/**
 * Version parsing and comparison for in-app updates — pure Kotlin, no Android types, so the
 * whole comparator is unit-testable on the JVM (see `UpdateVersionTest`).
 *
 * Two entry points are provided because they answer two different questions:
 *
 *  * [compare] is a total order used to *rank* versions. It follows semver precedence:
 *    the numeric core wins first and a pre-release sorts *before* its own release
 *    (`1.0.0 < 1.0.1 < 1.1.0-alpha < 1.1.0`).
 *  * [isUpdateAvailable] answers "should Cadence offer *candidate* to a device running
 *    *installed*?" It is deliberately a little more eager than [compare] for one specific
 *    case: the installed `versionName` is a plain release (`0.1.0`) while GitHub's first
 *    published artefact is a *pre-release of that very version* (`v0.1-alpha`). Strict
 *    semver would rank `0.1-alpha` below `0.1.0` and the app would never offer its only
 *    release, so a pre-release that matches the installed core is still offered
 *    (`0.1.0 < 0.1-alpha.1 < 0.2.0`). Everything else defers to the total order above.
 */
object UpdateVersion {

    private val TAG_PREFIX = Regex("^[vV]")

    /**
     * Parses [raw] (`v1.2.3`, `1.2`, `2.0.0-beta.1+build.7`, …) into a [SemanticVersion].
     *
     * Returns null for anything that is not a numeric core plus optional suffix — junk tags
     * must never crash the update path, they simply compare as "unknown".
     */
    fun parse(raw: String?): SemanticVersion? {
        val text = raw?.trim()?.replaceFirst(TAG_PREFIX, "") ?: return null
        if (text.isEmpty()) return null

        val withoutBuild = text.substringBefore('+')
        val corePart = withoutBuild.substringBefore('-')
        val prereleasePart = if (withoutBuild.indexOf('-') >= 0) {
            withoutBuild.substringAfter('-')
        } else {
            null
        }

        val parts = corePart.split('.')
        if (parts.isEmpty() || parts.size > 3) return null
        val numbers = parts.map { part -> part.toIntOrNull() ?: return null }
        if (numbers.any { it < 0 }) return null

        val prerelease = prereleasePart
            ?.split('.')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

        return SemanticVersion(
            major = numbers[0],
            minor = numbers.getOrElse(1) { 0 },
            patch = numbers.getOrElse(2) { 0 },
            prerelease = prerelease
        )
    }

    /** Raw tag without the leading `v` — used for display and file names. */
    fun normalize(raw: String): String = raw.trim().replaceFirst(TAG_PREFIX, "")

    /**
     * Total-order comparison of two tags, semver style.
     *
     * Unparseable input falls back to a case-insensitive string comparison so the caller
     * still gets a stable (if arbitrary) answer instead of an exception.
     *
     * @return negative when [a] is older than [b], 0 when they denote the same version,
     *         positive when [a] is newer.
     */
    fun compare(a: String?, b: String?): Int {
        val left = parse(a)
        val right = parse(b)
        if (left == null || right == null) {
            return (a?.trim() ?: "").compareTo(b?.trim() ?: "", ignoreCase = true)
        }
        compareCores(left, right).let { if (it != 0) return it }
        return comparePrerelease(left, right)
    }

    /**
     * True when [candidateTag] should be offered to a device running [installedName].
     *
     * Read [UpdateVersion] for why the "pre-release over the very same core" case is
     * optimistic on purpose (GitHub's first release, `v0.1-alpha`, vs. `versionName 0.1.0`).
     */
    fun isUpdateAvailable(candidateTag: String?, installedName: String?): Boolean {
        val candidate = parse(candidateTag) ?: return false
        val installed = parse(installedName) ?: return false

        val core = compareCores(candidate, installed)
        if (core != 0) return core > 0
        if (candidate.prerelease.isEmpty() && installed.prerelease.isEmpty()) return false
        if (candidate.prerelease.isEmpty() && installed.prerelease.isNotEmpty()) return true
        if (candidate.prerelease.isNotEmpty() && installed.prerelease.isEmpty()) return true
        return comparePrerelease(candidate, installed) > 0
    }

    private fun compareCores(a: SemanticVersion, b: SemanticVersion): Int {
        if (a.major != b.major) return a.major.compareTo(b.major)
        if (a.minor != b.minor) return a.minor.compareTo(b.minor)
        return a.patch.compareTo(b.patch)
    }

    /**
     * Semver pre-release precedence: a plain release outranks any pre-release of the same
     * core; otherwise identifiers are compared element-wise, numerically when both sides
     * are numeric and lexically otherwise, and a longer identifier list wins on a tie.
     */
    private fun comparePrerelease(a: SemanticVersion, b: SemanticVersion): Int {
        if (a.prerelease.isEmpty() && b.prerelease.isEmpty()) return 0
        if (a.prerelease.isEmpty()) return 1
        if (b.prerelease.isEmpty()) return -1

        val shared = minOf(a.prerelease.size, b.prerelease.size)
        for (i in 0 until shared) {
            val diff = compareIdentifier(a.prerelease[i], b.prerelease[i])
            if (diff != 0) return diff
        }
        return a.prerelease.size.compareTo(b.prerelease.size)
    }

    private fun compareIdentifier(a: String, b: String): Int {
        if (a.equals(b, ignoreCase = true)) return 0
        val aNumber = a.toIntOrNull()
        val bNumber = b.toIntOrNull()
        return when {
            aNumber != null && bNumber != null -> aNumber.compareTo(bNumber)
            // Semver: numeric identifiers always have lower precedence than alphanumeric ones.
            aNumber != null -> -1
            bNumber != null -> 1
            else -> a.compareTo(b, ignoreCase = true)
        }
    }
}