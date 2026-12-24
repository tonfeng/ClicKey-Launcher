package com.clickey.launcher

import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.AiPermissionLevel
import com.clickey.launcher.data.SafFileAccess
import com.clickey.launcher.data.defaultCapabilityLevels
import com.clickey.launcher.data.exposedNodeCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafFileAccessTest {
    @Test
    fun `files capability defaults to off and requires folder grant for ai exposure`() {
        val defaults = defaultCapabilityLevels()
        assertEquals(AiPermissionLevel.OFF, defaults[AiCapability.FILES])
        assertTrue(AiCapability.FILES.dangerous)
        assertTrue(AiCapability.FILES.runtimePermissions(35).isEmpty())

        val levels = defaults.toMutableMap().apply { put(AiCapability.FILES, AiPermissionLevel.AI) }
        assertFalse(exposedNodeCommands(levels, localMode = false) { it != AiCapability.FILES }.contains("files.read"))
        val exposed = exposedNodeCommands(levels, localMode = false) { true }
        assertTrue(exposed.containsAll(listOf("files.list", "files.read", "files.write")))
        assertTrue(exposedNodeCommands(levels, localMode = true) { true }.isEmpty())
    }

    @Test
    fun `relative path normalization blocks traversal and absolute paths`() {
        assertEquals("", SafFileAccess.normalizeRelativePath(null))
        assertEquals("", SafFileAccess.normalizeRelativePath(""))
        assertEquals("", SafFileAccess.normalizeRelativePath(" . "))
        assertEquals("", SafFileAccess.normalizeRelativePath("/"))
        assertEquals("docs/a.txt", SafFileAccess.normalizeRelativePath("docs/a.txt"))
        assertEquals("docs/a.txt", SafFileAccess.normalizeRelativePath("docs//./a.txt"))
        assertEquals("docs/a.txt", SafFileAccess.normalizeRelativePath("docs\\a.txt"))

        assertNull(SafFileAccess.normalizeRelativePath(".."))
        assertNull(SafFileAccess.normalizeRelativePath("../secret"))
        assertNull(SafFileAccess.normalizeRelativePath("docs/../secret"))
        assertNull(SafFileAccess.normalizeRelativePath("docs/.."))
        assertNull(SafFileAccess.normalizeRelativePath("/etc/passwd"))
        assertNull(SafFileAccess.normalizeRelativePath("C:/Windows"))
        assertNull(SafFileAccess.normalizeRelativePath("a\u0000b"))
        assertNull(SafFileAccess.normalizeRelativePath((1..17).joinToString("/") { "d$it" }))
        assertEquals(16, SafFileAccess.normalizeRelativePath((1..16).joinToString("/") { "d$it" })?.split("/")?.size)
    }

    @Test
    fun `file name validation rejects separators and dot segments`() {
        assertTrue(SafFileAccess.isValidFileName("note.txt"))
        assertTrue(SafFileAccess.isValidFileName("你好.md"))
        assertFalse(SafFileAccess.isValidFileName(""))
        assertFalse(SafFileAccess.isValidFileName("   "))
        assertFalse(SafFileAccess.isValidFileName("."))
        assertFalse(SafFileAccess.isValidFileName(".."))
        assertFalse(SafFileAccess.isValidFileName("a/b.txt"))
        assertFalse(SafFileAccess.isValidFileName("a\\b.txt"))
    }
}
