package com.personal.mirror.data.mal

import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.LexicalHandler
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.io.StringReader
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException
import javax.xml.parsers.SAXParserFactory

/**
 * Local, bounded, hardened parser for official MyAnimeList anime export XML and XML.gz files.
 *
 * Security & privacy guarantees:
 * - Enforces hard compressed (8 MiB), uncompressed (16 MiB), entry-count (10,000), and field-length caps.
 * - Rejects DOCTYPE declarations, ENTITY declarations, external entities, and custom entity references
 *   both in a deterministic CDATA/comment-aware pre-scan and in the SAX parser configuration.
 * - Ignores personal `<myinfo>` fields (`user_id`, `user_name`) and personal notes (`my_comments`, `my_tags`).
 * - Never logs file paths, user data, or XML snippets.
 */
object MalExportParser {
    const val MAX_COMPRESSED_BYTES = 8 * 1024 * 1024 // 8 MiB
    const val MAX_UNCOMPRESSED_BYTES = 16 * 1024 * 1024 // 16 MiB
    const val MAX_ANIME_ENTRIES = 10_000
    const val MAX_FIELD_CHARS = 4_096

    private val PREDEFINED_ENTITIES = setOf("amp", "lt", "gt", "quot", "apos")

    fun parse(
        inputStream: InputStream,
        maxCompressedBytes: Int = MAX_COMPRESSED_BYTES,
        maxUncompressedBytes: Int = MAX_UNCOMPRESSED_BYTES,
        maxEntries: Int = MAX_ANIME_ENTRIES,
    ): MalParseResult {
        val (xmlText, wasGzipped) = readBoundedXmlText(
            inputStream = inputStream,
            maxCompressedBytes = maxCompressedBytes,
            maxUncompressedBytes = maxUncompressedBytes,
        )
        validateSafeXmlStructure(xmlText)
        return parseValidatedXml(xmlText = xmlText, wasGzipped = wasGzipped, maxEntries = maxEntries)
    }

    private fun readBoundedXmlText(
        inputStream: InputStream,
        maxCompressedBytes: Int,
        maxUncompressedBytes: Int,
    ): Pair<String, Boolean> {
        val pushback = PushbackInputStream(inputStream, 2)
        val header = ByteArray(2)
        val headerRead = readFullyUpTo(pushback, header)
        if (headerRead <= 0) {
            throw MalExportException.InvalidFormat("Selected file is empty.")
        }
        pushback.unread(header, 0, headerRead)

        val isGzip = headerRead >= 2 &&
            (header[0].toInt() and 0xFF) == 0x1F &&
            (header[1].toInt() and 0xFF) == 0x8B

        val rawBytes = if (isGzip) {
            val compressedGuard = BoundedInputStream(
                delegate = pushback,
                maxBytes = maxCompressedBytes,
                limitMessage = "Export file exceeds the ${formatMiB(maxCompressedBytes)} compressed size limit.",
            )
            try {
                GZIPInputStream(compressedGuard).use { gzipIn ->
                    readAllBounded(
                        input = gzipIn,
                        maxBytes = maxUncompressedBytes,
                        limitMessage = "Decompressed export exceeds the ${formatMiB(maxUncompressedBytes)} size limit.",
                    )
                }
            } catch (e: MalExportException) {
                throw e
            } catch (_: ZipException) {
                throw MalExportException.InvalidFormat("Could not decompress GZIP export file.")
            } catch (_: EOFException) {
                throw MalExportException.InvalidFormat("Export GZIP archive appears truncated or corrupt.")
            } catch (e: IOException) {
                val cause = e.cause
                if (cause is MalExportException) throw cause
                throw MalExportException.InvalidFormat("Could not read GZIP export file.")
            }
        } else {
            readAllBounded(
                input = pushback,
                maxBytes = maxUncompressedBytes,
                limitMessage = "Export file exceeds the ${formatMiB(maxUncompressedBytes)} size limit.",
            )
        }

        if (rawBytes.isEmpty()) {
            throw MalExportException.InvalidFormat("Selected file is empty.")
        }
        val text = decodeXmlBytes(rawBytes)
        if (text.isBlank()) {
            throw MalExportException.InvalidFormat("Selected file is empty.")
        }
        return text to isGzip
    }

    private fun decodeXmlBytes(bytes: ByteArray): String {
        val charset: Charset
        val offset: Int
        when {
            bytes.size >= 3 &&
                (bytes[0].toInt() and 0xFF) == 0xEF &&
                (bytes[1].toInt() and 0xFF) == 0xBB &&
                (bytes[2].toInt() and 0xFF) == 0xBF -> {
                charset = Charsets.UTF_8
                offset = 3
            }
            bytes.size >= 2 &&
                (bytes[0].toInt() and 0xFF) == 0xFE &&
                (bytes[1].toInt() and 0xFF) == 0xFF -> {
                charset = Charsets.UTF_16BE
                offset = 2
            }
            bytes.size >= 2 &&
                (bytes[0].toInt() and 0xFF) == 0xFF &&
                (bytes[1].toInt() and 0xFF) == 0xFE -> {
                charset = Charsets.UTF_16LE
                offset = 2
            }
            else -> {
                charset = Charsets.UTF_8
                offset = 0
                // Reject raw binary files quickly (e.g., ZIP, PNG, PDF) before allocating full strings.
                val probeLen = minOf(bytes.size, 4096)
                for (i in 0 until probeLen) {
                    if (bytes[i].toInt() == 0) {
                        throw MalExportException.InvalidFormat("Selected file is not a MyAnimeList XML export.")
                    }
                }
            }
        }
        return String(bytes, offset, bytes.size - offset, charset)
    }

    /**
     * Deterministic, CDATA- and comment-aware structural guard that rejects `<!DOCTYPE`,
     * `<!ENTITY`, and any non-predefined entity reference (`&custom;`) before SAX parsing.
     * This ensures consistent protection across Android's Expat SAX parser and JVM Xerces.
     */
    internal fun validateSafeXmlStructure(xml: String) {
        val len = xml.length
        var i = 0
        var sawOpeningAngle = false
        while (i < len) {
            val ch = xml[i]
            if (ch == '\u0000') {
                throw MalExportException.InvalidFormat("Export contains invalid NUL bytes.")
            }
            if (ch == '<') {
                sawOpeningAngle = true
                if (xml.startsWith("<![CDATA[", i)) {
                    val end = xml.indexOf("]]>", i + 9)
                    if (end < 0) {
                        throw MalExportException.InvalidFormat("Malformed XML: unterminated CDATA section.")
                    }
                    i = end + 3
                    continue
                }
                if (xml.startsWith("<!--", i)) {
                    val end = xml.indexOf("-->", i + 4)
                    if (end < 0) {
                        throw MalExportException.InvalidFormat("Malformed XML: unterminated comment.")
                    }
                    i = end + 3
                    continue
                }
                if (i + 1 < len && xml[i + 1] == '!') {
                    val tail = xml.substring(i, minOf(len, i + 16)).uppercase(Locale.US)
                    if (tail.startsWith("<!DOCTYPE") || tail.startsWith("<!ENTITY")) {
                        throw MalExportException.UnsafeXml(
                            "Export rejected: XML DTD and custom entity declarations are not allowed.",
                        )
                    }
                    throw MalExportException.UnsafeXml(
                        "Export rejected: unsupported XML declaration.",
                    )
                }
            } else if (ch == '&') {
                val semi = xml.indexOf(';', i + 1)
                if (semi < 0 || semi - i > 32) {
                    throw MalExportException.InvalidFormat("Malformed XML entity reference.")
                }
                val ref = xml.substring(i + 1, semi)
                if (!isAllowedEntityReference(ref)) {
                    throw MalExportException.UnsafeXml(
                        "Export rejected: custom XML entities are not allowed.",
                    )
                }
                i = semi + 1
                continue
            }
            i++
        }
        if (!sawOpeningAngle) {
            throw MalExportException.InvalidFormat("Selected file is not a MyAnimeList XML export.")
        }
    }

    private fun isAllowedEntityReference(ref: String): Boolean {
        if (ref.isEmpty()) return false
        if (ref in PREDEFINED_ENTITIES) return true
        if (ref.startsWith("#x") || ref.startsWith("#X")) {
            val hex = ref.substring(2)
            if (hex.isEmpty() || hex.length > 6) return false
            val cp = hex.toIntOrNull(16) ?: return false
            return isValidXmlCodePoint(cp)
        }
        if (ref.startsWith("#")) {
            val dec = ref.substring(1)
            if (dec.isEmpty() || dec.length > 7) return false
            val cp = dec.toIntOrNull(10) ?: return false
            return isValidXmlCodePoint(cp)
        }
        return false
    }

    private fun isValidXmlCodePoint(cp: Int): Boolean =
        cp == 0x9 || cp == 0xA || cp == 0xD ||
            (cp in 0x20..0xD7FF) ||
            (cp in 0xE000..0xFFFD) ||
            (cp in 0x10000..0x10FFFF)

    private fun parseValidatedXml(
        xmlText: String,
        wasGzipped: Boolean,
        maxEntries: Int,
    ): MalParseResult {
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = false
            isValidating = false
            runCatching { isXIncludeAware = false }
            // Hardened JAXP/SAX features (some are JVM Xerces-only and ignored by Android Expat,
            // where validateSafeXmlStructure + LexicalHandler + EntityResolver enforce the same rule).
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }

        val saxParser = factory.newSAXParser()
        val xmlReader = saxParser.xmlReader
        val handler = MalSaxHandler(maxEntries = maxEntries)
        xmlReader.contentHandler = handler
        xmlReader.entityResolver = EntityResolver { _, _ ->
            throw MalExportException.UnsafeXml(
                "Export rejected: external XML entity resolution is disabled.",
            )
        }
        runCatching {
            xmlReader.setProperty(
                "http://xml.org/sax/properties/lexical-handler",
                object : LexicalHandler {
                    override fun startDTD(name: String?, publicId: String?, systemId: String?) {
                        throw MalExportException.UnsafeXml(
                            "Export rejected: XML DTD declarations are not allowed.",
                        )
                    }

                    override fun endDTD() = Unit
                    override fun startEntity(name: String?) {
                        if (name != null && name !in PREDEFINED_ENTITIES) {
                            throw MalExportException.UnsafeXml(
                                "Export rejected: custom XML entities are not allowed.",
                            )
                        }
                    }

                    override fun endEntity(name: String?) = Unit
                    override fun startCDATA() = Unit
                    override fun endCDATA() = Unit
                    override fun comment(ch: CharArray?, start: Int, length: Int) = Unit
                },
            )
        }

        try {
            xmlReader.parse(InputSource(StringReader(xmlText)))
        } catch (e: MalExportException) {
            throw e
        } catch (e: SAXException) {
            val cause = e.exception ?: e.cause
            if (cause is MalExportException) throw cause
            val msg = e.message.orEmpty().lowercase(Locale.US)
            if (msg.contains("doctype") || msg.contains("entity")) {
                throw MalExportException.UnsafeXml(
                    "Export rejected: XML DTD and custom entities are not allowed.",
                )
            }
            throw MalExportException.InvalidFormat("Could not parse MyAnimeList XML export.")
        } catch (e: IOException) {
            val cause = e.cause
            if (cause is MalExportException) throw cause
            throw MalExportException.InvalidFormat("Could not read MyAnimeList XML export.")
        }

        if (!handler.sawRootMyAnimeList) {
            throw MalExportException.InvalidFormat(
                "This file does not look like an official MyAnimeList export (<myanimelist> root missing).",
            )
        }
        if (handler.isMangaExport || (handler.sawMangaElement && handler.entries.isEmpty() && handler.invalidRowCount == 0)) {
            throw MalExportException.UnsupportedExportType(
                "This looks like a MyAnimeList manga export. Please export your Anime List instead.",
            )
        }
        if (handler.entries.isEmpty() && handler.invalidRowCount == 0) {
            throw MalExportException.InvalidFormat(
                "No anime entries were found in this MyAnimeList export.",
            )
        }

        return MalParseResult(
            entries = handler.entries,
            duplicateMalIdCount = handler.duplicateMalIdCount,
            invalidRowCount = handler.invalidRowCount,
            wasGzipped = wasGzipped,
        )
    }

    private class MalSaxHandler(
        private val maxEntries: Int,
    ) : DefaultHandler() {
        var sawRootMyAnimeList: Boolean = false
        var isMangaExport: Boolean = false
        var sawMangaElement: Boolean = false
        var duplicateMalIdCount: Int = 0
        var invalidRowCount: Int = 0
        val entries: MutableList<MalExportEntry> = mutableListOf()

        private val seenMalIds = HashSet<Int>()
        private var depth = 0
        private var inMyInfo = false
        private var inAnime = false
        private var activeField: String? = null
        private val fieldBuffer = StringBuilder(128)

        private var curMalId: Int = 0
        private var curTitle: String = ""
        private var curType: String = ""
        private var curTotalEpisodes: Int = 0
        private var curWatchedEpisodes: Int = 0
        private var curStatus: MalWatchStatus = MalWatchStatus.OTHER
        private var curScore: Int = 0

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            val tag = (qName ?: localName).orEmpty().lowercase(Locale.US)
            depth++
            if (depth == 1) {
                if (tag == "myanimelist") {
                    sawRootMyAnimeList = true
                }
                return
            }
            if (!sawRootMyAnimeList) return

            if (depth == 2) {
                when (tag) {
                    "myinfo" -> inMyInfo = true
                    "manga" -> sawMangaElement = true
                    "anime" -> {
                        if (entries.size + duplicateMalIdCount + invalidRowCount >= maxEntries) {
                            throw MalExportException.TooManyEntries(
                                "Export exceeds the $maxEntries anime entry limit.",
                            )
                        }
                        inAnime = true
                        resetCurrentAnime()
                    }
                }
                return
            }

            if (depth == 3 && inMyInfo && tag == "user_export_type") {
                activeField = tag
                fieldBuffer.setLength(0)
                return
            }

            if (depth == 3 && inAnime && tag in RELEVANT_ANIME_FIELDS) {
                activeField = tag
                fieldBuffer.setLength(0)
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (activeField == null) return
            val remaining = MAX_FIELD_CHARS - fieldBuffer.length
            if (remaining <= 0) return
            val toCopy = minOf(length, remaining)
            fieldBuffer.append(ch, start, toCopy)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val tag = (qName ?: localName).orEmpty().lowercase(Locale.US)
            if (depth == 3 && activeField == tag) {
                val value = fieldBuffer.toString().trim()
                if (inMyInfo && tag == "user_export_type") {
                    if (value == "2" || value.equals("manga", ignoreCase = true)) {
                        isMangaExport = true
                    }
                } else if (inAnime) {
                    when (tag) {
                        "series_animedb_id" -> curMalId = value.toIntOrNull() ?: 0
                        "series_title" -> curTitle = value
                        "series_type" -> curType = value
                        "series_episodes" -> curTotalEpisodes = (value.toIntOrNull() ?: 0).coerceAtLeast(0)
                        "my_watched_episodes" -> curWatchedEpisodes = (value.toIntOrNull() ?: 0).coerceAtLeast(0)
                        "my_status" -> curStatus = MalWatchStatus.fromMalRaw(value)
                        "my_score" -> curScore = (value.toIntOrNull() ?: 0).coerceIn(0, 10)
                    }
                }
                activeField = null
                fieldBuffer.setLength(0)
            } else if (depth == 2) {
                if (tag == "myinfo") {
                    inMyInfo = false
                } else if (tag == "anime" && inAnime) {
                    inAnime = false
                    commitCurrentAnime()
                }
            }
            if (depth > 0) depth--
        }

        private fun resetCurrentAnime() {
            curMalId = 0
            curTitle = ""
            curType = ""
            curTotalEpisodes = 0
            curWatchedEpisodes = 0
            curStatus = MalWatchStatus.OTHER
            curScore = 0
        }

        private fun commitCurrentAnime() {
            if (curMalId <= 0) {
                invalidRowCount++
                return
            }
            if (!seenMalIds.add(curMalId)) {
                duplicateMalIdCount++
                return
            }
            entries.add(
                MalExportEntry(
                    malId = curMalId,
                    title = curTitle.ifBlank { "MAL #$curMalId" },
                    seriesType = curType,
                    totalEpisodes = curTotalEpisodes,
                    watchedEpisodes = curWatchedEpisodes,
                    status = curStatus,
                    score = curScore,
                ),
            )
        }

        companion object {
            private val RELEVANT_ANIME_FIELDS = setOf(
                "series_animedb_id",
                "series_title",
                "series_type",
                "series_episodes",
                "my_watched_episodes",
                "my_status",
                "my_score",
            )
        }
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private val maxBytes: Int,
        private val limitMessage: String,
    ) : InputStream() {
        private var readCount = 0L

        override fun read(): Int {
            val b = delegate.read()
            if (b >= 0) {
                readCount++
                if (readCount > maxBytes) {
                    throw MalExportException.FileTooLarge(limitMessage)
                }
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) {
                readCount += n
                if (readCount > maxBytes) {
                    throw MalExportException.FileTooLarge(limitMessage)
                }
            }
            return n
        }

        override fun close() = delegate.close()
    }

    private fun readFullyUpTo(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun readAllBounded(
        input: InputStream,
        maxBytes: Int,
        limitMessage: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw MalExportException.FileTooLarge(limitMessage)
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun formatMiB(bytes: Int): String {
        val mib = bytes / (1024.0 * 1024.0)
        return if (mib >= 1.0 && bytes % (1024 * 1024) == 0) {
            "${bytes / (1024 * 1024)} MiB"
        } else {
            String.format(Locale.US, "%.1f MiB", mib)
        }
    }
}
