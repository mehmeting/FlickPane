package com.flickpane.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/** JVM tests for the wire contract in docs/01-architecture-contract.md v1.2. */
class FlickPaneConfigTest {

    private val validUrl = "https://files.catbox.moe/q29poh.png"

    // --- Room codes -------------------------------------------------------------------------

    @Test
    fun generatedRoomsAreSixDigitsIncludingLeadingZeros() {
        val random = SecureRandom()
        repeat(500) {
            val room = FlickPaneConfig.generateRoom(random)
            assertTrue("Unexpected room: $room", FlickPaneConfig.isValidRoom(room))
            assertEquals(6, room.length)
            assertTrue(room.all { it in '0'..'9' })
        }

        val zeroRandom = object : SecureRandom() {
            override fun nextInt(bound: Int): Int {
                assertEquals(1_000_000, bound)
                return 0
            }
        }
        val maxRandom = object : SecureRandom() {
            override fun nextInt(bound: Int): Int {
                assertEquals(1_000_000, bound)
                return 999_999
            }
        }
        assertEquals("000000", FlickPaneConfig.generateRoom(zeroRandom))
        assertEquals("999999", FlickPaneConfig.generateRoom(maxRandom))
    }

    @Test
    fun roomValidationEnforcesExactlySixAsciiDigits() {
        assertTrue(FlickPaneConfig.isValidRoom("000000"))
        assertTrue(FlickPaneConfig.isValidRoom("482913"))
        assertTrue(FlickPaneConfig.isValidRoom("999999"))
        assertFalse(FlickPaneConfig.isValidRoom("48291"))
        assertFalse(FlickPaneConfig.isValidRoom("4829130"))
        assertFalse(FlickPaneConfig.isValidRoom("48291a"))
        assertFalse(FlickPaneConfig.isValidRoom("482-913"))
        assertFalse(FlickPaneConfig.isValidRoom(" 482913"))
        assertFalse(FlickPaneConfig.isValidRoom("482913 "))
        assertFalse(FlickPaneConfig.isValidRoom("flick-482913"))
        assertFalse(FlickPaneConfig.isValidRoom("-12345"))
        assertFalse(FlickPaneConfig.isValidRoom(null))
        assertFalse(FlickPaneConfig.isValidRoom(""))
    }

    @Test
    fun normalizeRoomInputAcceptsCodeLegacyPrefixAndPastedNtfyUrl() {
        val code = "482913"

        assertEquals(code, FlickPaneConfig.normalizeRoomInput(code))
        assertEquals(code, FlickPaneConfig.normalizeRoomInput("  $code  "))
        assertEquals(code, FlickPaneConfig.normalizeRoomInput("flick-$code"))
        assertEquals(code, FlickPaneConfig.normalizeRoomInput("https://ntfy.sh/$code"))
        assertEquals(code, FlickPaneConfig.normalizeRoomInput("https://ntfy.sh/$code/sse?since=none"))
        assertEquals(code, FlickPaneConfig.normalizeRoomInput("http://ntfy.sh/$code/"))
        assertEquals(code, FlickPaneConfig.normalizeRoomInput("https://ntfy.sh/flick-$code"))
        assertEquals("000000", FlickPaneConfig.normalizeRoomInput("000000"))
    }

    @Test
    fun normalizeRoomInputRejectsWrongLengthLettersAndForeignHosts() {
        assertNull(FlickPaneConfig.normalizeRoomInput(null))
        assertNull(FlickPaneConfig.normalizeRoomInput(""))
        assertNull(FlickPaneConfig.normalizeRoomInput("48291"))
        assertNull(FlickPaneConfig.normalizeRoomInput("4829130"))
        assertNull(FlickPaneConfig.normalizeRoomInput("48291a"))
        assertNull(FlickPaneConfig.normalizeRoomInput("flick-abc123"))
        assertNull(FlickPaneConfig.normalizeRoomInput("flick-0000000"))
        assertNull(FlickPaneConfig.normalizeRoomInput("flick-" + "a".repeat(24)))
        assertNull(FlickPaneConfig.normalizeRoomInput("other-482913"))
        assertNull(FlickPaneConfig.normalizeRoomInput("https://evil.example/482913"))
        assertNull(FlickPaneConfig.normalizeRoomInput("two words in a room code"))
    }

    // --- Catbox response validation ----------------------------------------------------------

    @Test
    fun acceptsExactDirectCatboxUrls() {
        assertEquals(validUrl, FlickPaneConfig.validateCatboxResponse(validUrl))
        assertEquals(validUrl, FlickPaneConfig.validateCatboxResponse("  $validUrl\r\n"))
        assertEquals(validUrl, FlickPaneConfig.validateCatboxResponse("\t$validUrl\n"))
        assertEquals(
            "https://files.catbox.moe/a",
            FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe/a")
        )
        assertEquals(
            "https://files.catbox.moe/A_Z-09.png",
            FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe/A_Z-09.png")
        )
        val maxName = "https://files.catbox.moe/" + "a".repeat(128)
        assertNotNull(FlickPaneConfig.validateCatboxResponse(maxName))
    }

    @Test
    fun rejectsErrorTextAndHtmlResponses() {
        assertNull(FlickPaneConfig.validateCatboxResponse(""))
        assertNull(FlickPaneConfig.validateCatboxResponse("   \r\n"))
        assertNull(FlickPaneConfig.validateCatboxResponse("No file!"))
        assertNull(FlickPaneConfig.validateCatboxResponse("No files given."))
        assertNull(FlickPaneConfig.validateCatboxResponse("<html><body>403 Forbidden</body></html>"))
        assertNull(FlickPaneConfig.validateCatboxResponse("<!doctype html><html><title>403</title></html>"))
        assertNull(FlickPaneConfig.validateCatboxResponse("$validUrl\n$validUrl"))
        assertNull(FlickPaneConfig.validateCatboxResponse("URL: $validUrl"))
        assertNull(FlickPaneConfig.validateCatboxResponse("{\"url\":\"$validUrl\"}"))
    }

    @Test
    fun rejectsWrongSchemeHostPortAndCredentials() {
        assertNull(FlickPaneConfig.validateCatboxResponse("http://files.catbox.moe/q29poh.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe.evil.example/q29poh.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://evil.example/files.catbox.moe/q29poh.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe@evil.example/q29poh.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://user:pass@files.catbox.moe/q29poh.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe:8443/q29poh.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://sub.files.catbox.moe/q29poh.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe\\@evil.example/q29poh.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://litter.catbox.moe/q29poh.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://catbox.moe/q29poh.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://catbox.moe/user/api.php"))
    }

    @Test
    fun rejectsQueryFragmentTraversalAndBadPaths() {
        assertNull(FlickPaneConfig.validateCatboxResponse("$validUrl?download=1"))
        assertNull(FlickPaneConfig.validateCatboxResponse("$validUrl#fragment"))
        assertNull(FlickPaneConfig.validateCatboxResponse("$validUrl/"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe/..%2Fsecret.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe/a..b.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe/"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe/-leading.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe/.hidden.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe/sub/q29poh.png"))
        assertNull(FlickPaneConfig.validateCatboxResponse("https://files.catbox.moe/q29poh.png\"onmouseover=\"x"))
    }

    @Test
    fun rejectsOversizedResponses() {
        val tooLongName = "https://files.catbox.moe/" + "a".repeat(129)
        assertNull(FlickPaneConfig.validateCatboxResponse(tooLongName))

        val padded = validUrl + " ".repeat(2048)
        assertNull(FlickPaneConfig.validateCatboxResponse(padded))

        val hugeBody = "a".repeat(2049)
        assertNull(FlickPaneConfig.validateCatboxResponse(hugeBody))
    }

    // --- Other contract helpers --------------------------------------------------------------

    @Test
    fun publishUrlUsesPlainNtfyTopicUrl() {
        val room = "482913"
        assertEquals("https://ntfy.sh/$room", FlickPaneConfig.publishUrl(room))
    }

    @Test
    fun uploadFileNameIsSafeAndStable() {
        val name = FlickPaneConfig.uploadFileName(1_797_766_050_123L)
        assertTrue(name.matches(Regex("^flick-\\d{8}-\\d{6}-\\d{3}\\.jpg$")))
        assertTrue(name.startsWith("flick-"))
        assertTrue(name.endsWith(".jpg"))
    }
}
