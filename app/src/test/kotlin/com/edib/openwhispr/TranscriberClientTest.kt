package com.edib.openwhispr

import org.junit.Assert.*
import org.junit.Test

class TranscriberClientTest {

    @Test fun `parses success response`() {
        val r = TranscriberClient.parseResponse("""{"text": "Hello world"}""")
        assertEquals("Hello world", r.text)
        assertNull(r.error)
    }

    @Test fun `parses error response`() {
        val r = TranscriberClient.parseResponse("""{"error":{"message":"Invalid key","type":"auth"}}""")
        assertNull(r.text)
        assertEquals("Invalid key", r.error)
    }

    @Test fun `handles unknown format`() {
        val r = TranscriberClient.parseResponse("""{"foo":"bar"}""")
        assertNull(r.text)
        assertNotNull(r.error)
    }

    @Test fun `handles malformed json`() {
        val r = TranscriberClient.parseResponse("not json")
        assertNull(r.text)
        assertNotNull(r.error)
    }

    @Test fun `server address is normalised to its root`() {
        val want = "https://pc.example.ts.net:3042"
        assertEquals(want, TranscriberClient.normalizeServerUrl("https://pc.example.ts.net:3042/v1"))
        assertEquals(want, TranscriberClient.normalizeServerUrl("https://pc.example.ts.net:3042/v1/"))
        assertEquals(want, TranscriberClient.normalizeServerUrl(" pc.example.ts.net:3042/ "))
        assertEquals("http://127.0.0.1:3042", TranscriberClient.normalizeServerUrl("http://127.0.0.1:3042"))
        assertNull(TranscriberClient.normalizeServerUrl("  "))
        assertNull(TranscriberClient.normalizeServerUrl(null))
    }

    @Test fun `pc 200 with text is an answer`() {
        val r = TranscriberClient.parsePcResponse(200, """{"text": " Hello "}""")
        assertEquals(TranscriberClient.PcOutcome.Text("Hello"), r)
    }

    @Test fun `pc 200 with empty text means nothing was said, not a failure`() {
        val r = TranscriberClient.parsePcResponse(200, """{"text": ""}""")
        assertEquals(TranscriberClient.PcOutcome.Text(""), r)
    }

    @Test fun `pc errors and junk fail over`() {
        val loading = TranscriberClient.parsePcResponse(503, """{"error":{"message":"loading","type":"not_ready"}}""")
        assertTrue(loading is TranscriberClient.PcOutcome.Failed)
        assertTrue((loading as TranscriberClient.PcOutcome.Failed).reason.contains("503"))
        assertTrue(TranscriberClient.parsePcResponse(200, "not json") is TranscriberClient.PcOutcome.Failed)
        assertTrue(TranscriberClient.parsePcResponse(200, """{"foo":1}""") is TranscriberClient.PcOutcome.Failed)
        assertTrue(TranscriberClient.parsePcResponse(502, "<html>") is TranscriberClient.PcOutcome.Failed)
    }
}
