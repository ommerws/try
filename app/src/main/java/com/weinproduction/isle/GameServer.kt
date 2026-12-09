package com.weinproduction.isle

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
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
    private val chatPage: ByteArray by lazy { ctx.assets.open("chat.html").use { it.readBytes() } }

    // ---- chat: an ordered list of messages, each {id, cid, name, text, t} ----
    private val chatFile = File(ctx.filesDir, "chat.json")
    private val chat = ArrayList<JSONObject>()
    private var chatSeq = 0L

    init {
        try {
            if (file.exists()) {
                val o = JSONObject(file.readText())
                o.keys().forEach { k -> docs[k] = o.getString(k) }
            }
        } catch (_: Exception) { }
        try {
            if (chatFile.exists()) {
                val a = JSONArray(chatFile.readText())
                for (i in 0 until a.length()) chat.add(a.getJSONObject(i))
                chatSeq = chat.lastOrNull()?.optLong("id") ?: 0L
            }
        } catch (_: Exception) { }
    }

    private fun readBody(session: IHTTPSession, max: Int): String? {
        val len = session.headers["content-length"]?.toIntOrNull() ?: 0
        if (len <= 0 || len > max) return null
        val buf = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = session.inputStream.read(buf, read, len - read)
            if (n < 0) break
            read += n
        }
        return String(buf, 0, read, Charsets.UTF_8)
    }

    private fun chatSince(since: Long): String = synchronized(chat) {
        val a = JSONArray()
        chat.filter { it.optLong("id") > since }.takeLast(500).forEach { a.put(it) }
        JSONObject().put("msgs", a).put("last", chatSeq).toString()
    }

    private val prefs = ctx.getSharedPreferences("host", Context.MODE_PRIVATE)

    /** a reply typed in the notification, sent as this phone's own chat user */
    fun postFromHost(text: String) {
        val token = prefs.getString("token", null) ?: "host"
        val name = prefs.getString("name", null) ?: "מארח"
        val body = JSONObject().put("cid", token + "-n" + System.currentTimeMillis().toString(36))
            .put("name", name).put("text", text).toString()
        chatPost(body, true)
    }

    private fun chatPost(body: String, local: Boolean): String {
        val m = JSONObject(body)
        val text = m.optString("text").trim().take(2000)
        val name = m.optString("name").trim().take(24).ifEmpty { "אורח" }
        val cid = m.optString("cid").take(40)
        if (text.isEmpty()) return "{\"error\":\"empty\"}"
        if (local && cid.contains('-')) {
            // remember who uses the chat on this phone, for replies from the notification
            prefs.edit().putString("token", cid.substringBefore('-')).putString("name", name).apply()
        }
        var added: JSONObject? = null
        synchronized(chat) {
            // the same message sent twice (retry after a weak connection) is kept once
            val dup = cid.isNotEmpty() && chat.takeLast(200).any { it.optString("cid") == cid }
            if (!dup) {
                chatSeq++
                added = JSONObject().put("id", chatSeq).put("cid", cid).put("name", name)
                    .put("text", text).put("t", System.currentTimeMillis())
                chat.add(added!!)
                while (chat.size > 3000) chat.removeAt(0)
                try { chatFile.writeText(JSONArray(chat).toString()) } catch (_: Exception) { }
            }
        }
        added?.let { msg -> try { Host.onChat?.invoke(msg, local) } catch (_: Exception) { } }
        return "{\"ok\":true}"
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
                "/api/chat" -> {
                    if (session.method == Method.POST) {
                        val body = readBody(session, 20_000)
                            ?: return json("{\"error\":\"size\"}", Response.Status.BAD_REQUEST)
                        json(chatPost(body, session.remoteIpAddress == "127.0.0.1"))
                    } else {
                        val since = session.parameters["since"]?.firstOrNull()?.toLongOrNull() ?: 0L
                        json(chatSince(since))
                    }
                }
                "/chat", "/chat/" -> newFixedLengthResponse(
                    Response.Status.OK, "text/html; charset=utf-8",
                    ByteArrayInputStream(chatPage), chatPage.size.toLong()
                ).apply { addHeader("Cache-Control", "no-store") }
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
