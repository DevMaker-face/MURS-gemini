package com.example

import com.example.capabilities.updates.GitHubUpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubUpdateCheckerTest {

    @Test
    fun normalizeRepoSlug_acceptsSlugAndFullUrls() {
        assertEquals("DevMaker-face/MUR", GitHubUpdateChecker.normalizeRepoSlug("DevMaker-face/MUR"))
        assertEquals("DevMaker-face/MUR", GitHubUpdateChecker.normalizeRepoSlug("https://github.com/DevMaker-face/MUR"))
        assertEquals("DevMaker-face/MUR", GitHubUpdateChecker.normalizeRepoSlug("https://github.com/DevMaker-face/MUR.git"))
        assertEquals("DevMaker-face/MUR", GitHubUpdateChecker.normalizeRepoSlug("http://www.github.com/DevMaker-face/MUR/releases"))
        assertEquals("", GitHubUpdateChecker.normalizeRepoSlug("solo-repo"))
        assertEquals("", GitHubUpdateChecker.normalizeRepoSlug("usuario invalido/MUR"))
        assertEquals("", GitHubUpdateChecker.normalizeRepoSlug(""))
    }

    @Test
    fun compareVersions_handlesSemverMultiDigitAndPrerelease() {
        assertTrue(GitHubUpdateChecker.compareVersions("v1.2.0", "1.1.0") > 0)
        assertTrue(GitHubUpdateChecker.compareVersions("1.1.10", "1.1.2") > 0)
        assertTrue(GitHubUpdateChecker.compareVersions("2.0", "1.9.9") > 0)
        assertEquals(0, GitHubUpdateChecker.compareVersions("v1.1.0", "1.1.0"))
        assertEquals(0, GitHubUpdateChecker.compareVersions("mur-1.1", "1.1.0"))
        assertTrue(GitHubUpdateChecker.compareVersions("1.2.0", "1.2.0-beta.1") > 0)
        assertTrue(GitHubUpdateChecker.compareVersions("1.2.0-beta.1", "1.2.0") < 0)
        assertTrue(GitHubUpdateChecker.compareVersions("1.0.9", "1.1.0") < 0)
    }

    @Test
    fun parseReleaseJson_extractsHttpsApkAssetAndNotes() {
        val json = """
            {
              "tag_name": "v1.2.0",
              "name": "MUR v1.2.0 — Tablón y Enjambre",
              "body": "Mejoras en Enjambre y Networking.",
              "html_url": "https://github.com/DevMaker-face/MUR/releases/tag/v1.2.0",
              "published_at": "2026-12-20T18:00:00Z",
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://github.com/DevMaker-face/MUR/releases/download/v1.2.0/checksums.txt"
                },
                {
                  "name": "mur-insecure.apk",
                  "browser_download_url": "http://example.com/mur-insecure.apk"
                },
                {
                  "name": "MUR-v1.2.0-release.apk",
                  "browser_download_url": "https://github.com/DevMaker-face/MUR/releases/download/v1.2.0/MUR-v1.2.0-release.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = GitHubUpdateChecker.parseReleaseJson(json)
        assertNotNull(parsed)
        assertEquals("1.2.0", parsed!!.tagVersion)
        assertEquals("MUR v1.2.0 — Tablón y Enjambre", parsed.title)
        assertEquals("Mejoras en Enjambre y Networking.", parsed.notes)
        assertEquals("2026-12-20", parsed.publishedAt)
        assertEquals(
            "https://github.com/DevMaker-face/MUR/releases/download/v1.2.0/MUR-v1.2.0-release.apk",
            parsed.apkDownloadUrl,
        )
    }

    @Test
    fun parseFirstReleaseArrayJson_skipsDrafts() {
        val json = """
            [
              {
                "tag_name": "v1.3.0-draft",
                "draft": true,
                "name": "Borrador",
                "html_url": "https://github.com/DevMaker-face/MUR/releases/tag/v1.3.0-draft"
              },
              {
                "tag_name": "v1.2.1",
                "draft": false,
                "name": "MUR v1.2.1",
                "html_url": "https://github.com/DevMaker-face/MUR/releases/tag/v1.2.1"
              }
            ]
        """.trimIndent()

        val parsed = GitHubUpdateChecker.parseFirstReleaseArrayJson(json)
        assertNotNull(parsed)
        assertEquals("1.2.1", parsed!!.tagVersion)
        assertNull(parsed.apkDownloadUrl)
    }

    @Test
    fun parseFirstTagArrayJson_buildsTagReleaseInfo() {
        val json = """
            [
              {"name": "v1.4.0"}
            ]
        """.trimIndent()

        val parsed = GitHubUpdateChecker.parseFirstTagArrayJson(json, "DevMaker-face/MUR")
        assertNotNull(parsed)
        assertEquals("1.4.0", parsed!!.tagVersion)
        assertEquals("https://github.com/DevMaker-face/MUR/releases/tag/v1.4.0", parsed.htmlUrl)
        assertNull(parsed.apkDownloadUrl)
    }
}
