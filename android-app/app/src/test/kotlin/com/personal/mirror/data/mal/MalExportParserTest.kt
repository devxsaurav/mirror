package com.personal.mirror.data.mal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class MalExportParserTest {

    private val sampleXml = """
        <?xml version="1.0" encoding="UTF-8" ?>
        <!--
         Created by MyAnimeList.net's XML Export feature
        -->
        <myanimelist>
            <myinfo>
                <user_id>987654</user_id>
                <user_name>private_user_handle</user_name>
                <user_export_type>1</user_export_type>
            </myinfo>
            <anime>
                <series_animedb_id>1</series_animedb_id>
                <series_title><![CDATA[Cowboy Bebop & Space<!DOCTYPE ignored-inside-cdata>]]></series_title>
                <series_type>TV</series_type>
                <series_episodes>26</series_episodes>
                <my_watched_episodes>26</my_watched_episodes>
                <my_score>10</my_score>
                <my_status>Completed</my_status>
                <my_comments><![CDATA[Private personal comment]]></my_comments>
            </anime>
            <anime>
                <series_animedb_id>21</series_animedb_id>
                <series_title><![CDATA[One Piece]]></series_title>
                <series_type>TV</series_type>
                <series_episodes>0</series_episodes>
                <my_watched_episodes>1105</my_watched_episodes>
                <my_score>9</my_score>
                <my_status>Watching</my_status>
            </anime>
            <anime>
                <series_animedb_id>5114</series_animedb_id>
                <series_title>Fullmetal Alchemist: Brotherhood &amp; Friends</series_title>
                <series_type>TV</series_type>
                <series_episodes>64</series_episodes>
                <my_watched_episodes>0</my_watched_episodes>
                <my_score>0</my_score>
                <my_status>Plan to Watch</my_status>
            </anime>
            <anime>
                <series_animedb_id>5114</series_animedb_id>
                <series_title>Duplicate Entry</series_title>
                <series_type>TV</series_type>
                <series_episodes>64</series_episodes>
                <my_watched_episodes>0</my_watched_episodes>
                <my_status>Plan to Watch</my_status>
            </anime>
            <anime>
                <series_animedb_id>999</series_animedb_id>
                <series_title>Paused Show</series_title>
                <series_type>TV</series_type>
                <series_episodes>12</series_episodes>
                <my_watched_episodes>3</my_watched_episodes>
                <my_status>On-Hold</my_status>
            </anime>
            <anime>
                <series_animedb_id>0</series_animedb_id>
                <series_title>Broken Row</series_title>
                <my_status>Watching</my_status>
            </anime>
        </myanimelist>
    """.trimIndent()

    @Test
    fun parsesOfficialAnimeXmlAndDeduplicatesMalIds() {
        val result = MalExportParser.parse(ByteArrayInputStream(sampleXml.toByteArray(Charsets.UTF_8)))

        assertFalse(result.wasGzipped)
        assertEquals(4, result.entries.size)
        assertEquals(1, result.duplicateMalIdCount)
        assertEquals(1, result.invalidRowCount)

        val bebop = result.entries[0]
        assertEquals(1, bebop.malId)
        assertEquals("Cowboy Bebop & Space<!DOCTYPE ignored-inside-cdata>", bebop.title)
        assertEquals(26, bebop.totalEpisodes)
        assertEquals(26, bebop.watchedEpisodes)
        assertEquals(MalWatchStatus.COMPLETED, bebop.status)
        assertEquals(10, bebop.score)

        val onePiece = result.entries[1]
        assertEquals(21, onePiece.malId)
        assertEquals(0, onePiece.totalEpisodes)
        assertEquals(1105, onePiece.watchedEpisodes)
        assertEquals(MalWatchStatus.WATCHING, onePiece.status)

        val fmab = result.entries[2]
        assertEquals(5114, fmab.malId)
        assertEquals("Fullmetal Alchemist: Brotherhood & Friends", fmab.title)
        assertEquals(MalWatchStatus.PLAN_TO_WATCH, fmab.status)

        val onHold = result.entries[3]
        assertEquals(MalWatchStatus.ON_HOLD, onHold.status)
    }

    @Test
    fun parsesGzipCompressedXmlGzExport() {
        val gzBytes = gzip(sampleXml.toByteArray(Charsets.UTF_8))
        val result = MalExportParser.parse(ByteArrayInputStream(gzBytes))

        assertTrue(result.wasGzipped)
        assertEquals(4, result.entries.size)
        assertEquals(1, result.entries[0].malId)
    }

    @Test
    fun parsesUtf8BomPrefixedXml() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val payload = bom + sampleXml.toByteArray(Charsets.UTF_8)
        val result = MalExportParser.parse(ByteArrayInputStream(payload))
        assertEquals(4, result.entries.size)
    }

    @Test
    fun rejectsDoctypeAndExternalEntities() {
        val xxeXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE myanimelist [
                <!ENTITY xxe SYSTEM "file:///etc/passwd">
            ]>
            <myanimelist>
                <anime>
                    <series_animedb_id>1</series_animedb_id>
                    <series_title>&xxe;</series_title>
                    <my_status>Plan to Watch</my_status>
                </anime>
            </myanimelist>
        """.trimIndent()

        try {
            MalExportParser.parse(ByteArrayInputStream(xxeXml.toByteArray(Charsets.UTF_8)))
            fail("Expected UnsafeXml for DOCTYPE / ENTITY")
        } catch (_: MalExportException.UnsafeXml) {
            // expected
        }
    }

    @Test
    fun rejectsCustomEntityReferenceWithoutDoctype() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <myanimelist>
                <anime>
                    <series_animedb_id>1</series_animedb_id>
                    <series_title>Hello &lol9;</series_title>
                    <my_status>Plan to Watch</my_status>
                </anime>
            </myanimelist>
        """.trimIndent()

        try {
            MalExportParser.parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
            fail("Expected UnsafeXml for custom entity reference")
        } catch (_: MalExportException.UnsafeXml) {
            // expected
        }
    }

    @Test
    fun rejectsOversizedXmlAndGzipBomb() {
        val hugeXml = "<myanimelist>" + " ".repeat(2048) + "</myanimelist>"
        try {
            MalExportParser.parse(
                inputStream = ByteArrayInputStream(hugeXml.toByteArray(Charsets.UTF_8)),
                maxUncompressedBytes = 512,
            )
            fail("Expected FileTooLarge for uncompressed XML")
        } catch (_: MalExportException.FileTooLarge) {
            // expected
        }

        // Highly compressible payload simulating a gzip bomb exceeding uncompressed cap
        val bombPayload = ("<myanimelist>" + "A".repeat(32_768) + "</myanimelist>").toByteArray(Charsets.UTF_8)
        val compressed = gzip(bombPayload)
        assertTrue(compressed.size < 1024)
        try {
            MalExportParser.parse(
                inputStream = ByteArrayInputStream(compressed),
                maxCompressedBytes = 4096,
                maxUncompressedBytes = 4096,
            )
            fail("Expected FileTooLarge for gzip bomb")
        } catch (_: MalExportException.FileTooLarge) {
            // expected
        }
    }

    @Test
    fun rejectsMangaExportWithClearError() {
        val mangaXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <myanimelist>
                <myinfo>
                    <user_export_type>2</user_export_type>
                </myinfo>
                <manga>
                    <manga_mangadb_id>2</manga_mangadb_id>
                    <manga_title>Berserk</manga_title>
                </manga>
            </myanimelist>
        """.trimIndent()

        try {
            MalExportParser.parse(ByteArrayInputStream(mangaXml.toByteArray(Charsets.UTF_8)))
            fail("Expected UnsupportedExportType for manga export")
        } catch (_: MalExportException.UnsupportedExportType) {
            // expected
        }
    }

    @Test
    fun rejectsNonMyAnimeListRootAndEntryCountOverflow() {
        val otherXml = """<?xml version="1.0"?><feed><item>hi</item></feed>"""
        try {
            MalExportParser.parse(ByteArrayInputStream(otherXml.toByteArray(Charsets.UTF_8)))
            fail("Expected InvalidFormat for non-MAL root")
        } catch (_: MalExportException.InvalidFormat) {
            // expected
        }

        try {
            MalExportParser.parse(
                inputStream = ByteArrayInputStream(sampleXml.toByteArray(Charsets.UTF_8)),
                maxEntries = 2,
            )
            fail("Expected TooManyEntries when entry cap exceeded")
        } catch (_: MalExportException.TooManyEntries) {
            // expected
        }
    }

    private fun gzip(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(raw) }
        return out.toByteArray()
    }
}
