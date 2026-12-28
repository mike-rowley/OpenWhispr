package com.edib.openwhispr

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

object TranscriberClient {
    data class Result(val text: String?, val error: String?)

    private val client = OkHttpClient()

    fun parseResponse(json: String): Result = try {
        val obj = JSONObject(json)
        when {
            obj.has("text") -> Result(obj.getString("text"), null)
            obj.has("error") -> Result(null, obj.getJSONObject("error").getString("message"))
            else -> Result(null, "Unknown response")
        }
    } catch (e: Exception) {
        Result(null, e.message ?: "Parse error")
    }

    fun transcribe(wavData: ByteArray, apiKey: String, callback: (Result) -> Unit) {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", "whisper-large-v3")
            .addFormDataPart("file", "audio.wav", wavData.toRequestBody("audio/wav".toMediaType()))
            .build()

        val request = Request.Builder()
            .url("https://api.groq.com/openai/v1/audio/transcriptions")
            .header("Authorization", "Bearer $apiKey")
            .post(body)
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = callback(Result(null, e.message))
            override fun onResponse(call: Call, response: Response) =
                callback(parseResponse(response.body?.string() ?: ""))
        })
    }

    // --- The user's own transcription server (OpenAI-compatible, no key) ---
    // Reachable only sometimes (e.g. a PC over Tailscale), so every call has
    // short limits and any failure is reported as Failed for the caller to
    // fall back on. It never gets the Groq key or any other credential.

    const val PC_MODEL_CLEAN = "cohere-transcribe-2.0-nano-clean"
    const val PC_MODEL_VERBATIM = "cohere-transcribe-2.0-nano"

    sealed class PcOutcome {
        /** The server answered. Empty text means nothing was said. */
        data class Text(val text: String) : PcOutcome()
        /** Unreachable, timed out, or answered with anything but a usable 200. */
        data class Failed(val reason: String) : PcOutcome()
    }

    /** The server root from what the user typed: adds https:// when there's
     * no scheme, drops a trailing slash and a trailing /v1. Null if blank. */
    fun normalizeServerUrl(input: String?): String? {
        var s = input?.trim().orEmpty()
        if (s.isEmpty()) return null
        if (!s.contains("://")) s = "https://$s"
        s = s.trimEnd('/')
        if (s.endsWith("/v1")) s = s.removeSuffix("/v1").trimEnd('/')
        return s
    }

    fun parsePcResponse(code: Int, body: String): PcOutcome {
        if (code != 200) {
            val msg = try {
                JSONObject(body).getJSONObject("error").getString("message")
            } catch (_: Exception) { null }
            return PcOutcome.Failed("HTTP $code${if (msg != null) ": $msg" else ""}")
        }
        return try {
            val obj = JSONObject(body)
            if (obj.has("text")) PcOutcome.Text(obj.getString("text").trim())
            else PcOutcome.Failed("No text in the answer")
        } catch (e: Exception) {
            PcOutcome.Failed("Unreadable answer")
        }
    }

    private val pcClient = client.newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .build()

    /** Blocking. True only for a 200 from /health (the model is loaded). */
    fun pcHealthy(serverRoot: String): Boolean = try {
        val request = Request.Builder().url("$serverRoot/health").get().build()
        pcClient.newBuilder().callTimeout(2, TimeUnit.SECONDS).build()
            .newCall(request).execute().use { it.code == 200 }
    } catch (_: Exception) {
        false
    }

    fun transcribePc(
        wavData: ByteArray,
        serverRoot: String,
        clean: Boolean,
        clipSeconds: Int,
        callback: (PcOutcome) -> Unit
    ) {
        val request = try {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", if (clean) PC_MODEL_CLEAN else PC_MODEL_VERBATIM)
                .addFormDataPart("file", "audio.wav", wavData.toRequestBody("audio/wav".toMediaType()))
                .build()
            Request.Builder().url("$serverRoot/v1/audio/transcriptions").post(body).build()
        } catch (e: IllegalArgumentException) {
            callback(PcOutcome.Failed("Bad server address")); return
        }
        // 10 s plus a third of the clip, as the server's guide suggests.
        val call = pcClient.newBuilder()
            .callTimeout(10L + clipSeconds / 3, TimeUnit.SECONDS)
            .build()
            .newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) =
                callback(PcOutcome.Failed(e.message ?: e.javaClass.simpleName))
            override fun onResponse(call: Call, response: Response) = response.use {
                callback(parsePcResponse(it.code, it.body?.string() ?: ""))
            }
        })
    }
}
