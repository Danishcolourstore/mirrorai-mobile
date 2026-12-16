package com.mirrorai.studio.core

import com.mirrorai.studio.core.api.PublicKeyFinder
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PublicKeyFinderTest {
    private val server = MockWebServer()

    private fun jwt(role: String, ref: String): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val h = enc.encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray())
        val p = enc.encodeToString("""{"iss":"supabase","ref":"$ref","role":"$role","iat":1700000000}""".toByteArray())
        return "$h.$p.c2lnbmF0dXJlLXNpZ25hdHVyZQ"
    }

    private fun serve(js: String, acceptedKey: String?) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/" -> MockResponse().setBody(
                    """<html><head><script type="module" crossorigin src="/assets/index-abc.js"></script>
                       <script src="https://evil.example/x.js"></script></head><body>Loading</body></html>""",
                )
                request.path == "/assets/index-abc.js" -> MockResponse().setBody(js)
                request.path == "/auth/v1/settings" ->
                    if (acceptedKey != null && request.getHeader("apikey") == acceptedKey) MockResponse().setBody("{}")
                    else MockResponse().setResponseCode(401)
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    @AfterTest fun stop() = server.shutdown()

    @Test fun findsAnonKeyAndSkipsServiceRole() {
        val anon = jwt("anon", "localhost")
        serve("""const a="${jwt("service_role", "localhost")}";const b="$anon";""", anon)
        val base = server.url("/").toString()
        assertEquals(anon, PublicKeyFinder().find(base, base))
    }

    @Test fun findsPublishableKey() {
        val key = "sb_publishable_AbCdEf123456_xyz"
        serve("""createClient(u,"$key")""", key)
        val base = server.url("/").toString()
        assertEquals(key, PublicKeyFinder().find(base, base))
    }

    @Test fun rejectsSecretKeysAndOtherProjects() {
        serve("""x="sb_secret_AbCdEf123456";y="${jwt("service_role", "localhost")}";z="${jwt("anon", "otherproject")}"""", null)
        val base = server.url("/").toString()
        assertNull(PublicKeyFinder().find(base, base))
    }

    @Test fun ignoresKeyTheServerRefuses() {
        serve("""k="sb_publishable_NotAccepted12345"""", "something-else")
        val base = server.url("/").toString()
        assertNull(PublicKeyFinder().find(base, base))
    }
}
