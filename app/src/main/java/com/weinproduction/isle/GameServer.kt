package com.weinproduction.isle

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Tiny local server: serves the game page and keeps the shared game documents.
 * The page talks to it with GET/POST /api/doc?p=<path> and polls for changes.
 */
class GameServer(private val ctx: Context, port: Int) : NanoHTTPD(port) {
    private val docs = ConcurrentHashMap<String, String>()
    private val file = File(ctx.filesDir, "docs.json")
    private val page: ByteArray by lazy { ctx.assets.open("index.html").use { it.readBytes() } }

    init {
        try {
            if (file.exists()) {
                val o = JSONObject(file.readText())
                o.keys().forEach { k -> docs[k] = o.getString(k) }
            }
        } catch (_: Exception) { }
    }

    private fun save() {
        try {
            val o = JSONObject()
            docs.forEach { (k, v) -> o.put(k, v) }
            file.writeText(o.toString())
        } catch (_: Exception) { }
    }

    private fun json(body: String, status: Response.Status = Response.Status.OK): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", body).apply {
            addHeader("Cache-Control", "no-store")
        }

    override fun serve(session: IHTTPSession): Response {
        return try {
            when (session.uri) {
                "/api/ping" -> newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", "isle-ok").apply {
                    addHeader("Cache-Control", "no-store")
                }
                "/api/doc" -> {
                    val p = session.parameters["p"]?.firstOrNull()
                        ?: return json("{\"error\":\"missing p\"}", Response.Status.BAD_REQUEST)
                    if (p.length > 200) return json("{\"error\":\"bad p\"}", Response.Status.BAD_REQUEST)
                    if (session.method == Method.POST) {
                        val len = session.headers["content-length"]?.toIntOrNull() ?: 0
                        if (len <= 0 || len > 300_000) return json("{\"error\":\"size\"}", Response.Status.BAD_REQUEST)
                        val buf = ByteArray(len)
                        var read = 0
                        while (read < len) {
                            val n = session.inputStream.read(buf, read, len - read)
                            if (n < 0) break
                            read += n
                        }
                        val body = String(buf, 0, read, Charsets.UTF_8)
                        JSONObject(body) // must be a JSON object
                        synchronized(this) {
                            docs[p] = body
                            save()
                        }
                        json("{\"ok\":true}")
                    } else {
                        json(docs[p] ?: "null")
                    }
                }
                else -> newFixedLengthResponse(
                    Response.Status.OK, "text/html; charset=utf-8",
                    ByteArrayInputStream(page), page.size.toLong()
                ).apply { addHeader("Cache-Control", "no-store") }
            }
        } catch (e: Exception) {
            json("{\"error\":\"server\"}", Response.Status.INTERNAL_ERROR)
        }
    }
}
