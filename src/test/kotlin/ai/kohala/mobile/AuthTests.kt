package ai.kohala.mobile

import kotlinx.coroutines.runBlocking

object AuthTests {
    val tests: List<Pair<String, () -> Unit>> = listOf(
        "loginParsesToken" to ::loginParsesToken,
        "loginSendsDeviceName" to ::loginSendsDeviceName,
        "loginErrorMapsMessage" to ::loginErrorMapsMessage,
        "pairingStripsQrPrefix" to ::pairingStripsQrPrefix,
        "pairingBareCodeWorks" to ::pairingBareCodeWorks,
        "pairingEmptyCodeThrows" to ::pairingEmptyCodeThrows,
        "meSendsBearerAndUnwrapsUserEnvelope" to ::meSendsBearerAndUnwrapsUserEnvelope,
        "logoutPostsWithToken" to ::logoutPostsWithToken,
        "tokenBalanceParses" to ::tokenBalanceParses,
        "errorHelpersAndBadIds" to ::errorHelpersAndBadIds,
        "errorCodeVsMessageShapes" to ::errorCodeVsMessageShapes,
    )

    private fun loginParsesToken() = runBlocking {
        val t = MockTransport()
        t.stub(201, """{"token":"mk_abc","tokenId":7,"user":{"id":3,"email":"e@x.y"}}""")
        val r = KohalaMobileClient.login("https://kohala.ai", "e@x.y", "pw", transport = t)
        assertEquals("mk_abc", r.token, "token")
        assertEquals(7, r.tokenId, "tokenId")
        assertEquals(3, r.user.id, "user.id")
        assertEquals("/api/mobile/login", t.lastRequest!!.path(), "path")
        assertEquals("POST", t.lastRequest!!.method, "method")
    }

    private fun loginSendsDeviceName() = runBlocking {
        val t = MockTransport()
        t.stub(201, """{"token":"mk_abc","user":{}}""")
        KohalaMobileClient.login("https://kohala.ai", "e@x.y", "pw", deviceName = "Pixel 9", transport = t)
        val body = t.lastRequest!!.body!!.toString(Charsets.UTF_8)
        assertTrue(body.contains("\"deviceName\":\"Pixel 9\""), "deviceName in body")
    }

    private fun loginErrorMapsMessage() = runBlocking {
        val t = MockTransport()
        t.stub(403, """{"error":"Please verify your email before logging in"}""")
        val e = assertThrows<KohalaMobileException> {
            runBlocking { KohalaMobileClient.login("https://kohala.ai", "e@x.y", "pw", transport = t) }
        }
        assertEquals(403, e.status, "status")
        assertTrue(e.isForbidden, "isForbidden")
        assertEquals("Please verify your email before logging in", e.message, "message")
    }

    private fun pairingStripsQrPrefix() = runBlocking {
        val t = MockTransport()
        t.stub(201, """{"sessionToken":"mk_paired","account":{"id":9,"businessName":"Acme"}}""")
        val r = KohalaMobileClient.exchangePairingCode(
            "https://kohala.ai", "kohala-pair:v1:codeXYZ", transport = t,
        )
        assertEquals("mk_paired", r.sessionToken, "sessionToken")
        assertEquals(9, r.accountId, "accountId")
        assertEquals("Acme", r.businessName, "businessName")
        val body = t.lastRequest!!.body!!.toString(Charsets.UTF_8)
        assertTrue(body.contains("\"token\":\"codeXYZ\""), "prefix stripped")
        assertEquals("/api/mobile/session", t.lastRequest!!.path(), "path")
    }

    private fun pairingBareCodeWorks() = runBlocking {
        val t = MockTransport()
        t.stub(201, """{"sessionToken":"mk_paired"}""")
        val r = KohalaMobileClient.exchangePairingCode("https://kohala.ai", "bare", transport = t)
        assertEquals("mk_paired", r.sessionToken, "sessionToken")
        assertNull(r.accountId, "accountId")
    }

    private fun pairingEmptyCodeThrows() {
        val t = MockTransport()
        val e = assertThrows<KohalaMobileException> {
            runBlocking {
                KohalaMobileClient.exchangePairingCode(
                    "https://kohala.ai", "kohala-pair:v1:", transport = t,
                )
            }
        }
        assertEquals(0, e.status, "status")
        assertEquals(0, t.requests.size, "no request sent")
    }

    private fun meSendsBearerAndUnwrapsUserEnvelope() = runBlocking {
        val t = MockTransport()
        // Real server envelope: { user, auth }
        t.stub(200, """{"user":{"id":1,"email":"e@x.y"},"auth":"mobile_token"}""")
        val me = makeClient(t, token = "mk_secret").me()
        assertEquals(1, me.id, "id")
        assertEquals("e@x.y", me.email, "email")
        assertEquals("Bearer mk_secret", t.lastRequest!!.headers["Authorization"], "bearer")
        assertEquals("/api/mobile/me", t.lastRequest!!.path(), "path")
    }

    private fun logoutPostsWithToken() = runBlocking {
        val t = MockTransport()
        t.stub(200, """{"ok":true}""")
        makeClient(t).logout()
        assertEquals("POST", t.lastRequest!!.method, "method")
        assertEquals("/api/mobile/logout", t.lastRequest!!.path(), "path")
    }

    private fun tokenBalanceParses() = runBlocking {
        val t = MockTransport()
        t.stub(200, """{"balance":1234.5}""")
        assertEquals(1234.5, makeClient(t).tokenBalance().balance, "balance")
        assertEquals("/api/token-balance", t.lastRequest!!.path(), "path")
    }

    private fun errorHelpersAndBadIds() {
        val e = KohalaMobileException.from(
            400,
            """{"error":"Some attachments are invalid","badIds":["att_1","att_2"]}""".toByteArray(),
        )
        assertEquals(listOf("att_1", "att_2"), e.badIds, "badIds")
        val auth = KohalaMobileException.from(401, """{"error":"Invalid or revoked mobile token"}""".toByteArray())
        assertTrue(auth.isAuthFailure, "isAuthFailure")
        val rate = KohalaMobileException.from(429, """{"error":"Upload limit reached"}""".toByteArray())
        assertTrue(rate.isRateLimited, "isRateLimited")
        val plain = KohalaMobileException.from(500, "boom".toByteArray())
        assertEquals("boom", plain.message, "non-JSON body")
        val empty = KohalaMobileException.from(502, ByteArray(0))
        assertEquals("HTTP 502", empty.message, "empty body")
    }

    private fun errorCodeVsMessageShapes() {
        val both = KohalaMobileException.from(
            400,
            """{"error":"VALIDATION","message":"Body is malformed"}""".toByteArray(),
        )
        assertEquals("VALIDATION", both.code, "code")
        assertEquals("Body is malformed", both.message, "message")
        val only = KohalaMobileException.from(400, """{"error":"Body is malformed"}""".toByteArray())
        assertNull(only.code, "code is null when error is the message")
        assertEquals("Body is malformed", only.message, "message from error")
    }
}
