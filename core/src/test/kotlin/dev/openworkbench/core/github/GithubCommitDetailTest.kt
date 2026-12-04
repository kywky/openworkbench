package dev.openworkbench.core.github

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GithubCommitDetailTest {
    private lateinit var server: MockWebServer
    private val sha = "a".repeat(40)

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun client() = GithubClient(
        token = { "commit-detail-test-token" },
        baseUrl = server.url("/").toString(),
    )

    private fun json(body: String) = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    @Test
    fun commitDetailDecodesFilesAndNullPatch() : Unit = runBlocking {
        server.enqueue(json("""
            {
              "sha":"$sha",
              "commit":{
                "message":"Fix the changed files view",
                "author":{"name":"Alice","email":"alice@example.test","date":"2025-01-02T03:04:05Z"}
              },
              "files":[
                {"filename":"src/Main.kt","status":"modified","additions":3,"deletions":1,"changes":4,"patch":"@@ -1 +1 @@\n-old\n+new"},
                {"filename":"assets/icon.bin","status":"added","additions":0,"deletions":0,"changes":0,"patch":null}
              ]
            }
        """))

        val response = client().commit("alice", "demo", sha)
        val files = response.value.files

        assertEquals(sha, response.value.sha)
        assertEquals("Fix the changed files view", response.value.commit.message)
        assertEquals(2, files.size)
        assertEquals("src/Main.kt", files[0].filename)
        assertEquals("modified", files[0].status)
        assertEquals(3, files[0].additions)
        assertEquals(1, files[0].deletions)
        assertEquals("@@ -1 +1 @@\n-old\n+new", files[0].patch)
        assertEquals("assets/icon.bin", files[1].filename)
        assertNull(files[1].patch)

        val request = server.takeRequest()
        assertEquals("/repos/alice/demo/commits/$sha", request.path)
    }

    @Test
    fun commitDetailWithoutFilesRemainsBackwardsCompatible() : Unit = runBlocking {
        server.enqueue(json("""
            {
              "sha":"$sha",
              "commit":{"message":"Older response"}
            }
        """))

        val response = client().commit("alice", "demo", sha)

        assertEquals(emptyList(), response.value.files)
        assertEquals("Older response", response.value.commit.message)
        assertEquals(1, server.requestCount)
    }
}
