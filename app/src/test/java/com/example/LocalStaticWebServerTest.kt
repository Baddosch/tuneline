package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalStaticWebServerTest {

    @Test
    fun sanitizeAssetPath_resolvesRootAndValidPaths() {
        assertEquals("index.html", LocalStaticWebServer.sanitizeAssetPath("/"))
        assertEquals("index.html", LocalStaticWebServer.sanitizeAssetPath(""))
        assertEquals("index.html", LocalStaticWebServer.sanitizeAssetPath("/index.html"))
        assertEquals("static/host-ui.js", LocalStaticWebServer.sanitizeAssetPath("/static/host-ui.js"))
        assertEquals("decks/manifest.json", LocalStaticWebServer.sanitizeAssetPath("decks/manifest.json"))
    }

    @Test
    fun sanitizeAssetPath_blocksDirectoryTraversalAndInvalidSegments() {
        assertNull(LocalStaticWebServer.sanitizeAssetPath("/../secret.txt"))
        assertNull(LocalStaticWebServer.sanitizeAssetPath("/static/../../etc/passwd"))
        assertNull(LocalStaticWebServer.sanitizeAssetPath("/./index.html"))
        assertNull(LocalStaticWebServer.sanitizeAssetPath("/static//host-ui.js"))
    }

    @Test
    fun mimeTypeForPath_returnsExpectedTypes() {
        assertEquals("text/html; charset=utf-8", LocalStaticWebServer.mimeTypeForPath("index.html"))
        assertEquals("application/javascript; charset=utf-8", LocalStaticWebServer.mimeTypeForPath("app.js"))
        assertEquals("text/css; charset=utf-8", LocalStaticWebServer.mimeTypeForPath("styles.css"))
        assertEquals("application/json; charset=utf-8", LocalStaticWebServer.mimeTypeForPath("decks/manifest.json"))
        assertEquals("image/svg+xml", LocalStaticWebServer.mimeTypeForPath("icon.svg"))
        assertEquals("application/octet-stream", LocalStaticWebServer.mimeTypeForPath("file.bin"))
    }

    @Test
    fun parseQueryParams_andNormalizeRoomCode_workCleanly() {
        val params = LocalStaticWebServer.parseQueryParams("action=send&room=k7-m4%20p9&to=host")
        assertEquals("send", params["action"])
        assertEquals("host", params["to"])
        assertEquals("K7M4P9", LocalStaticWebServer.normalizeRoomCode(params["room"].orEmpty()))
    }

    @Test
    fun normalizeConnectionMode_acceptsDirectAndDefaultsToWebRtc() {
        assertEquals("direct", LocalStaticWebServer.normalizeConnectionMode("direct"))
        assertEquals("direct", LocalStaticWebServer.normalizeConnectionMode("IP"))
        assertEquals("webrtc", LocalStaticWebServer.normalizeConnectionMode("webrtc"))
        assertEquals("webrtc", LocalStaticWebServer.normalizeConnectionMode(null))
        assertEquals("webrtc", LocalStaticWebServer.normalizeConnectionMode("unknown"))
    }
}
