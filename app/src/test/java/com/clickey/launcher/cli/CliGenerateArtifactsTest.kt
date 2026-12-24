package com.clickey.launcher.cli

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生成型产物提取测试。
 *
 * JSON 结构取自 mmx-cli@1.0.31 真实输出。
 */
class CliGenerateArtifactsTest {

    @Test
    fun `image generate saved array is parsed`() {
        val raw = """{"id":"12345","saved":["/tmp/out/image_001.jpg"],"success_count":1,"failed_count":0}"""
        assertEquals(listOf("/tmp/out/image_001.jpg"), CliGenerateArtifacts.parseSavedPaths(raw))
    }

    @Test
    fun `speech synthesize saved is parsed`() {
        val raw = """{"saved":"/tmp/out/a.mp3","duration_ms":1234,"size_bytes":2048,"sample_rate":32000}"""
        assertEquals(listOf("/tmp/out/a.mp3"), CliGenerateArtifacts.parseSavedPaths(raw))
    }

    @Test
    fun `video generate saved is parsed`() {
        val raw = """{"task_id":"77","status":"Success","file_id":"88","saved":"/tmp/out/v.mp4","size":"1.2 MB"}"""
        assertEquals(listOf("/tmp/out/v.mp4"), CliGenerateArtifacts.parseSavedPaths(raw))
    }

    @Test
    fun `non json output yields no saved paths`() {
        assertTrue(CliGenerateArtifacts.parseSavedPaths("执行超时 (600s)").isEmpty())
        assertTrue(CliGenerateArtifacts.parseSavedPaths("").isEmpty())
        assertTrue(CliGenerateArtifacts.parseSavedPaths("[1,2,3]").isEmpty())
    }

    @Test
    fun `error envelope yields no saved paths`() {
        val raw = """{"error":{"code":1,"message":"API error: login fail"}}"""
        assertTrue(CliGenerateArtifacts.parseSavedPaths(raw).isEmpty())
    }

    @Test
    fun `collect prefers files listed in saved`() {
        val dir = createTempDir()
        val saved = File(dir, "image_001.jpg").apply { writeText("x") }
        val other = File(dir, "other.jpg").apply { writeText("y") }
        val raw = """{"saved":["${saved.absolutePath}"],"success_count":1}"""
        val result = CliGenerateArtifacts.collect(raw, dir, File(dir, "fallback.jpg"))
        assertEquals(listOf(saved), result)
        assertTrue(other.absolutePath !in result.map { it.absolutePath })
        dir.deleteRecursively()
    }

    @Test
    fun `collect falls back to output file when saved missing`() {
        val dir = createTempDir()
        val outFile = File(dir, "gen_1.mp3").apply { writeText("audio") }
        val result = CliGenerateArtifacts.collect("""{"duration_ms":10}""", dir, outFile)
        assertEquals(listOf(outFile), result)
        dir.deleteRecursively()
    }

    @Test
    fun `collect falls back to directory listing`() {
        val dir = createTempDir()
        val a = File(dir, "a.jpg").apply { writeText("a") }
        val b = File(dir, "b.jpg").apply { writeText("b") }
        val result = CliGenerateArtifacts.collect("{}", dir, File(dir, "missing.jpg"))
        assertEquals(listOf(a, b), result)
        dir.deleteRecursively()
    }

    @Test
    fun `saved pointing at a directory expands to its files`() {
        val dir = createTempDir()
        val sub = File(dir, "imgs").apply { mkdirs() }
        val one = File(sub, "i1.jpg").apply { writeText("1") }
        val raw = """{"saved":["${sub.absolutePath}"]}"""
        val result = CliGenerateArtifacts.collect(raw, dir, File(dir, "x.jpg"))
        assertEquals(listOf(one), result)
        dir.deleteRecursively()
    }

    private fun createTempDir(): File =
        File.createTempFile("cliproj", "dir").let {
            it.delete()
            it.mkdirs()
            it
        }
}
