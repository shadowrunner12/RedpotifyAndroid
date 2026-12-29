package io.redpotify.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.redpotify.app.data.youtube.WebViewEjsEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Chromium WebView instrumented regression test for [WebViewEjsEngine] + `ejs_runner.html`:
 * 1. Exercises `globalThis.trustedTypes` (Chromium Window WebIDL getter that threw `Illegal invocation`
 *    under `Object.create(globalThis)` in v1.1.10).
 * 2. Exercises `yt-dlp/ejs`'s exact `setup.ts` location assignments (`globalThis.location = new URL(...)`
 *    and `globalThis.window.location = globalThis.location`) that reloaded `runner.html` in v1.1.9.
 * 3. Waits 600ms and sends a follow-up `type="warm"` job (without resending player code) to prove
 *    the WebView did NOT reload and `window._ejsPreprocCache` remained intact across calls.
 */
@RunWith(AndroidJUnit4::class)
class EjsWebViewSolverTest {

    @Test
    fun webViewEjsEngineHandlesTrustedTypesAndPreservesWarmCacheWithoutReload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = WebViewEjsEngine(context)
        val json = Json { ignoreUnknownKeys = true }

        val preprocessedPayload = """
            if (typeof globalThis.XMLHttpRequest === "undefined") {
              globalThis.XMLHttpRequest = { prototype: {} };
            }
            if (typeof URL === "undefined") {
              globalThis.location = { href: "https://www.youtube.com/watch?v=yt-dlp-wins" };
            } else {
              globalThis.location = new URL("https://www.youtube.com/watch?v=yt-dlp-wins");
            }
            globalThis.window.location = globalThis.location;
            var _tt = globalThis.trustedTypes;
            var _host = window.location.hostname.split(".").slice(-2).join(".");
            _result.n = function(v) { return "n_" + _host + "_" + v; };
            _result.sig = function(v) { return "sig_" + (typeof _tt) + "_" + v; };
        """.trimIndent()

        val job1 = json.encodeToString(
            buildJsonObject {
                put("cache_key", "test_tcl_e03ac44d")
                put("return_preprocessed", false)
                put("type", "preprocessed")
                put("preprocessed_player", preprocessedPayload)
                put("requests", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "n")
                        put("challenges", buildJsonArray { add(JsonPrimitive("chal1")) })
                    })
                    add(buildJsonObject {
                        put("type", "sig")
                        put("challenges", buildJsonArray { add(JsonPrimitive("sig1")) })
                    })
                })
            }
        )

        val out1Raw = engine.executeJob(job1, timeoutMs = 12_000L)
        val out1 = json.parseToJsonElement(out1Raw) as JsonObject
        assertEquals("result", out1["type"]?.jsonPrimitive?.contentOrNull)
        val res1 = out1["responses"] as JsonArray
        val n1 = ((res1[0] as JsonObject)["data"] as JsonObject)["chal1"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val s1 = ((res1[1] as JsonObject)["data"] as JsonObject)["sig1"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertTrue("Unexpected n1=$n1", n1.startsWith("n_") && n1.endsWith("_chal1"))
        assertTrue("Unexpected s1=$s1", s1.startsWith("sig_") && s1.endsWith("_sig1"))

        // Give WebView time to commit any accidental reload triggered by setup.ts
        delay(600L)

        // Job 2: warm call WITHOUT player code — must hit window._ejsPreprocCache cleanly!
        val job2 = json.encodeToString(
            buildJsonObject {
                put("cache_key", "test_tcl_e03ac44d")
                put("return_preprocessed", false)
                put("type", "warm")
                put("requests", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "n")
                        put("challenges", buildJsonArray { add(JsonPrimitive("chal2")) })
                    })
                    add(buildJsonObject {
                        put("type", "sig")
                        put("challenges", buildJsonArray { add(JsonPrimitive("sig2")) })
                    })
                })
            }
        )

        val out2Raw = engine.executeJob(job2, timeoutMs = 12_000L)
        val out2 = json.parseToJsonElement(out2Raw) as JsonObject
        assertEquals("Warm job must NOT return cache_miss or error: $out2Raw", "result", out2["type"]?.jsonPrimitive?.contentOrNull)
        val res2 = out2["responses"] as JsonArray
        val n2 = ((res2[0] as JsonObject)["data"] as JsonObject)["chal2"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val s2 = ((res2[1] as JsonObject)["data"] as JsonObject)["sig2"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertTrue("Unexpected n2=$n2", n2.startsWith("n_") && n2.endsWith("_chal2"))
        assertTrue("Unexpected s2=$s2", s2.startsWith("sig_") && s2.endsWith("_sig2"))
    }
}
