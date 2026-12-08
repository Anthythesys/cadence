package com.cadence.app.data

/**
 * Parses LRC (Lyrics) format strings into timestamped lines.
 *
 * Supported timestamp formats: [mm:ss.xx] and [mm:ss.xxx] (centiseconds and milliseconds)
 * Multiple timestamps per line are supported (each gets the same text).
 * Metadata tags like [ar:Artist], [ti:Title], etc. are ignored.
 * Plain text without timestamps becomes a single unsynced block.
 * Handles CRLF, LF, blank lines, and malformed input gracefully.
 */
object LrcParser {

    /** Matches a leading metadata tag such as `[ar:Artist]` or `[length:3:45]` (a letter right after `[`). */
    private val METADATA_TAG_REGEX = Regex("^\\[[a-zA-Z][a-zA-Z0-9_]*:")

    /**
     * Parses an LRC string into a list of timestamped lines.
     *
     * @param lrc The raw LRC content (may contain CRLF/LF line endings)
     * @return List of lines ordered by timestamp ascending; empty list if no timestamps found
     */
    fun parse(lrc: String?): List<LrcLine> {
        if (lrc.isNullOrBlank()) return emptyList()

        val lines = lrc.split(Regex("\\r?\\n"))
        val parsedLines = mutableListOf<LrcLine>()

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isBlank()) continue

            // Skip metadata tags: [ar:Artist], [ti:Title], [al:Album], [length:...], etc.
            // A real metadata tag starts with a LETTER inside the bracket; timed lines start with a digit.
            if (trimmed.startsWith("[") && METADATA_TAG_REGEX.containsMatchIn(trimmed)) {
                continue
            }

            // Extract all timestamps in this line
            val timestamps = extractTimestamps(trimmed)
            if (timestamps.isEmpty()) {
                // No timestamps on this line → treat as plain text (unsynced)
                continue
            }

            // The text part is everything after the last timestamp bracket
            val textStart = trimmed.lastIndexOf(']') + 1
            val text = trimmed.substring(textStart).trim()
            if (text.isEmpty()) continue

            // Add each timestamp with the same text
            for (ms in timestamps) {
                parsedLines.add(LrcLine(ms, text))
            }
        }

        // Sort by timestamp ascending and deduplicate (keep first occurrence)
        return parsedLines
            .sortedBy { it.ms }
            .distinctBy { it.ms }
    }

    /**
     * Extracts all [mm:ss.xx] or [mm:ss.xxx] timestamps from a line, returning milliseconds.
     * Handles both 2-digit (centiseconds) and 3-digit (milliseconds) fractional parts.
     */
    private fun extractTimestamps(line: String): List<Long> {
        val timestamps = mutableListOf<Long>()
        val pattern = Regex("\\[(\\d{2}):(\\d{2})(?:\\.(\\d{2,3}))?\\]")
        val matcher = pattern.findAll(line)

        for (match in matcher) {
            val minutes = match.groupValues[1]?.toIntOrNull() ?: continue
            val seconds = match.groupValues[2]?.toIntOrNull() ?: continue
            val fraction = match.groupValues[3] ?: "0"

            // Convert to milliseconds
            var ms: Long = minutes.toLong() * 60L * 1000L + seconds.toLong() * 1000L
            if (fraction.length == 2) {
                // Centiseconds (xx) → milliseconds: xx * 10
                ms += (fraction.toIntOrNull() ?: 0).toLong() * 10L
            } else if (fraction.length == 3) {
                // Milliseconds (xxx) → milliseconds
                ms += (fraction.toIntOrNull() ?: 0).toLong()
            }

            timestamps.add(ms)
        }

        return timestamps
    }

    /**
     * Converts synced LRC lyrics to plain text by extracting only the text portions.
     * Preserves line order and concatenates with newlines.
     */
    fun toPlainSync(lyrics: String): String {
        if (lyrics.isBlank()) return ""

        val lines = lyrics.split(Regex("\\r?\\n"))
        val texts = mutableListOf<String>()

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isBlank()) continue

            // Skip metadata tags (letter-in-bracket pattern; timed lines start with a digit)
            if (trimmed.startsWith("[") && METADATA_TAG_REGEX.containsMatchIn(trimmed)) {
                continue
            }

            // Extract text after the last timestamp bracket
            val lastBracket = trimmed.lastIndexOf(']')
            if (lastBracket >= 0 && lastBracket < trimmed.lastIndex) {
                val text = trimmed.substring(lastBracket + 1).trim()
                if (text.isNotBlank()) texts.add(text)
            } else {
                // No timestamps → whole line is text
                texts.add(trimmed)
            }
        }

        return texts.joinToString("\n")
    }

    /**
     * Represents a single line of synced lyrics with its display time.
     */
    data class LrcLine(
        val ms: Long,          // Display time in milliseconds from start of track
        val text: String       // The lyric text to display
    )
}