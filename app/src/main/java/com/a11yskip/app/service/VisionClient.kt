package com.a11yskip.app.service

import android.util.Base64
import android.util.Log
import com.a11yskip.app.core.Rect01
import com.a11yskip.app.core.UiNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Client for the self-hosted vision service.
 *
 * Two rules from the protocol matter more than the transport:
 *  - the model answers with a *candidate index* or a nine-cell anchor, never a raw
 *    coordinate, so a wrong answer is a wrong index (visible, bounded) rather than a tap
 *    somewhere random on the screen;
 *  - anything the service rejects comes back as ok=false, and the caller treats it as
 *    "no help available" instead of guessing.
 */
class VisionClient(private val baseUrl: String) {

    data class Result(
        val bounds: Rect01,
        val kind: String,
        val confidence: Double,
        val anchor: String?,
        val target: Int?,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun analyze(
        png: ByteArray,
        pkg: String,
        screenWidth: Int,
        screenHeight: Int,
        nodes: List<UiNode>,
        failedRuleId: String? = null,
        failedPoint: Rect01? = null,
    ): Result? = withContext(Dispatchers.IO) {
        val candidates = buildCandidates(nodes)
        val payload = JSONObject().apply {
            put("image", Base64.encodeToString(png, Base64.NO_WRAP))
            put("pkg", pkg)
            put("screen", JSONArray().put(screenWidth).put(screenHeight))
            put("candidates", candidates)
            if (failedRuleId != null || failedPoint != null) {
                put("failed", JSONObject().apply {
                    failedRuleId?.let { put("rule_id", it) }
                    failedPoint?.let { put("point", "[${it.centerX},${it.centerY}]") }
                })
            }
        }

        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/analyze")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        runCatching {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    Log.w(TAG, "analyze http ${response.code}: $body")
                    return@withContext null
                }
                val json = JSONObject(body)
                if (!json.optBoolean("ok")) {
                    Log.i(TAG, "analyze rejected: ${json.optString("reason")} ${json.optString("detail")}")
                    return@withContext null
                }
                val bounds = json.optJSONArray("bounds") ?: return@withContext null
                if (bounds.length() != 4) return@withContext null
                Result(
                    bounds = Rect01(
                        bounds.getDouble(0).toFloat(),
                        bounds.getDouble(1).toFloat(),
                        bounds.getDouble(2).toFloat(),
                        bounds.getDouble(3).toFloat(),
                    ),
                    kind = json.optString("kind", "none"),
                    confidence = json.optDouble("confidence", 0.0),
                    anchor = json.optString("anchor", "").takeIf { it.isNotBlank() && it != "null" },
                    target = if (json.isNull("target")) null else json.optInt("target"),
                )
            }
        }.onFailure { Log.w(TAG, "analyze failed: ${it.message}") }.getOrNull()
    }

    /**
     * Candidate list for the model: clickable, sane-sized rectangles only.
     *
     * When there are fewer than two, the page is self-drawn and the list is sent empty on
     * purpose — the service then asks for a coarse anchor instead of a numbered box.
     */
    private fun buildCandidates(nodes: List<UiNode>): JSONArray {
        // A full-bleed textless layer means this page is drawn rather than composed, and
        // every node behind it belongs to the previous screen. Sending those would both
        // mislead the model and force the numbered-candidate path on a page that has no
        // numbered candidates worth offering.
        val selfDrawn = nodes.any { it.leaf && it.readable.isBlank() && it.bounds.area >= 0.5f }
        if (selfDrawn) return JSONArray()

        val usable = nodes
            .filter { it.bounds.isSane && it.bounds.area <= 0.5f }
            .sortedBy { it.bounds.area }
            .take(40)

        if (usable.size < 2) return JSONArray()

        return JSONArray().apply {
            usable.forEachIndexed { index, node ->
                put(JSONObject().apply {
                    put("id", index)
                    put("bounds", JSONArray().apply {
                        put(round(node.bounds.l)); put(round(node.bounds.t))
                        put(round(node.bounds.r)); put(round(node.bounds.b))
                    })
                    put("text", node.readable.take(60))
                    put("cls", node.className.substringAfterLast('.'))
                })
            }
        }
    }

    private fun round(value: Float): Double = (Math.round(value * 1000.0) / 1000.0)

    private companion object {
        const val TAG = "VisionClient"
    }
}
