package com.clickey.launcher

import com.clickey.launcher.cli.FileInputRoute
import com.clickey.launcher.cli.ModelFileCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelFileCapabilitiesTest {
    @Test
    fun `text only model uses local extraction and metadata fallback`() {
        val caps = ModelFileCapabilities()
        assertEquals(FileInputRoute.METADATA_ONLY, caps.routeFor("image/png", "png"))
        assertEquals(FileInputRoute.METADATA_ONLY, caps.routeFor("audio/mpeg", "mp3"))
        assertEquals(FileInputRoute.LOCAL_DOCUMENT_TEXT, caps.routeFor("application/pdf", "pdf"))
        assertEquals(FileInputRoute.LOCAL_DOCUMENT_TEXT, caps.routeFor("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx"))
        assertEquals(FileInputRoute.METADATA_ONLY, caps.routeFor("application/zip", "zip"))
        assertFalse(caps.supportsVision)
    }

    @Test
    fun `vision and speech model routes media directly and documents locally`() {
        val caps = ModelFileCapabilities(visionEntry = "vision {file}", transcribeEntry = "asr {file}")
        assertEquals(FileInputRoute.NATIVE_VISION, caps.routeFor("image/jpeg", "jpg"))
        assertEquals(FileInputRoute.NATIVE_SPEECH, caps.routeFor("audio/wav", "wav"))
        assertEquals(FileInputRoute.LOCAL_DOCUMENT_TEXT, caps.routeFor("application/pdf", "pdf"))
        assertTrue(caps.supportsVision)
    }

    @Test
    fun `native document model uploads raw files directly when unrestricted`() {
        val caps = ModelFileCapabilities(documentEntry = "chat --file {file} --message {prompt}")
        assertEquals(FileInputRoute.NATIVE_DOCUMENT, caps.routeFor("application/pdf", "pdf"))
        assertEquals(FileInputRoute.NATIVE_DOCUMENT, caps.routeFor("application/zip", "zip"))
        assertEquals(FileInputRoute.NATIVE_DOCUMENT, caps.routeFor("image/png", "png"))
    }

    @Test
    fun `native document model respects mime allowlist and falls back per type`() {
        val caps = ModelFileCapabilities(
            visionEntry = "vision {file}",
            transcribeEntry = "asr {file}",
            documentEntry = "chat --file {file}",
            documentMimeTypes = listOf("application/pdf", "image/*", ".docx")
        )
        assertEquals(FileInputRoute.NATIVE_DOCUMENT, caps.routeFor("application/pdf", "pdf"))
        assertEquals(FileInputRoute.NATIVE_DOCUMENT, caps.routeFor("image/png", "png"))
        assertEquals(FileInputRoute.NATIVE_DOCUMENT, caps.routeFor("", "docx"))
        assertEquals(FileInputRoute.NATIVE_SPEECH, caps.routeFor("audio/mpeg", "mp3"))
        assertEquals(FileInputRoute.METADATA_ONLY, caps.routeFor("application/zip", "zip"))
    }
}
