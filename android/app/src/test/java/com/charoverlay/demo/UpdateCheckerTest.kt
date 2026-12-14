package com.charoverlay.demo

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class UpdateCheckerTest {
    private val sources = listOf(UpdateChecker.Source("cdn", "cdn"), UpdateChecker.Source("raw", "raw"))
    private val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private fun manifest(v: Int) =
        """{"books":[{"id":"book","version":$v,"file":"v$v.txt","sha256":"$digest","bytes":3}]}"""

    private fun checkUpdate(fetch: (String) -> String) =
        UpdateChecker.check(sources, "book", 2) { url, _ -> fetch(url).toByteArray() }

    @Test fun slowerNewerManifestWins() {
        val result = checkUpdate { url -> when (url) {
            "cdn/index.json" -> manifest(2)
            "raw/index.json" -> { Thread.sleep(100); manifest(3) }
            "cdn/v3.txt", "raw/v3.txt" -> "abc"
            else -> error(url)
        } }
        assertEquals(3, result?.entry?.version)
    }

    @Test fun preferCdnEvenWhenRawManifestArrivesFirst() {
        val result = checkUpdate { url -> when (url) {
            "cdn/index.json" -> { Thread.sleep(100); manifest(3) }
            "raw/index.json" -> manifest(3)
            else -> "abc"
        } }
        assertEquals("cdn", result?.sourceLabel)
    }

    @Test fun stalledCdnDoesNotBlockBackup() {
        val backup = CountDownLatch(1)
        val result = checkUpdate { url -> when (url) {
            "raw/index.json" -> { Thread.sleep(50); manifest(3) }
            "cdn/index.json" -> manifest(3)
            "cdn/v3.txt" -> { backup.await(4, TimeUnit.SECONDS); "bad" }
            else -> { backup.countDown(); "abc" }
        } }
        assertEquals("raw", result?.sourceLabel)
        assertTrue(result!!.elapsedMs < 3000)
    }

    @Test fun badHashFallsBackToValidCopy() {
        val result = checkUpdate { url -> when (url) {
            "cdn/v3.txt" -> "bad"
            "raw/v3.txt" -> "abc"
            else -> manifest(3)
        } }
        assertEquals("raw", result?.sourceLabel)
    }

    @Test fun noDownloadWhenAlreadyCurrent() {
        assertNull(checkUpdate { url ->
            require(url.endsWith("index.json"))
            if (url.startsWith("raw")) throw IOException("offline")
            manifest(2)
        })
    }

    @Test fun missingChecksumCannotBypassValidation() {
        assertThrows(UpdateChecker.Failure::class.java) {
            checkUpdate { url -> if (url.endsWith("index.json")) manifest(3).replace(digest, "") else "abc" }
        }
    }

    @Test fun missingBookIsDistinctFromSourceFailure() {
        assertThrows(UpdateChecker.Unpublished::class.java) { checkUpdate { """{"books":[]}""" } }
        assertThrows(UpdateChecker.Failure::class.java) {
            checkUpdate { if (it.startsWith("cdn")) """{"books":[]}""" else throw IOException("offline") }
        }
    }

    @Test fun oneStaleManifestMissingBookDoesNotHidePublication() {
        val result = checkUpdate { url -> when (url) {
            "cdn/index.json" -> """{"books":[]}"""
            "raw/index.json" -> manifest(3)
            else -> "abc"
        } }
        assertEquals(3, result?.entry?.version)
    }
}
