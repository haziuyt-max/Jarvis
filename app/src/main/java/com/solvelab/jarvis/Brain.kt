package com.solvelab.jarvis

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Talks to Google Gemini and turns your words into a plan of phone actions. */
class Brain(private val prefs: Prefs) {

    /** Short memory of the conversation so Jarvis remembers context. */
    private val history = JSONArray()

    fun reset() {
        while (history.length() > 0) history.remove(0)
    }

    private fun systemPrompt(): String = """
You are JARVIS, a smart, witty, loyal voice assistant that fully controls the user's Android phone, like Tony Stark's Jarvis.
Address the user as "${prefs.userName}". The user may speak English, Urdu or Roman Urdu; always reply in clear, natural spoken English, short (1-2 sentences) unless they ask for detail. No markdown, no emojis: your words are spoken aloud.

You work in steps. Every reply MUST be one JSON object:
{
  "say": "what to speak now (may be empty while working)",
  "actions": [ ...zero or more actions, run in order... ],
  "done": true or false,
  "listen": true or false
}
- "done": false means: run the actions, then send me the NEW screen so I can continue. Use it for any multi-step task inside apps.
- "done": true means the task is finished (or it was just a chat/question).
- "listen": true means you asked the user a question and want their spoken answer next.

Available actions:
{"type":"open_app","app":"WhatsApp"}
{"type":"open_url","url":"https://..."}
{"type":"web_search","query":"..."}
{"type":"youtube","query":"..."}            (opens YouTube search results)
{"type":"call","to":"contact name or number"}
{"type":"whatsapp","to":"contact name or number","text":"message"}   (opens the chat with text typed; then tap Send yourself on the next step)
{"type":"sms","to":"contact name or number","text":"message"}        (opens SMS with text typed; then tap Send on the next step)
{"type":"tap","index":5}                      (tap element #5 from the latest screen list)
{"type":"tap_text","text":"Send"}            (tap element by its visible text/description)
{"type":"type","text":"hello","index":3}     (index optional; types into focused/first text box)
{"type":"scroll","direction":"down"}         (or "up")
{"type":"global","name":"back"}              (back, home, recents, notifications, quick_settings, lock, screenshot, power_menu)
{"type":"torch","on":true}
{"type":"volume","level":50}                  (0-100) or {"type":"volume","change":"up"} / "down" / "mute"
{"type":"media","command":"play_pause"}       (play_pause, next, previous)
{"type":"alarm","hour":7,"minute":30,"label":"Gym"}   (24h clock)
{"type":"timer","seconds":300,"label":"Tea"}
{"type":"settings","page":"wifi"}             (wifi, bluetooth, display, sound, battery, location, apps, main)
{"type":"wait","ms":1500}

Rules:
- Opening an app or a chat takes time: after open_app/whatsapp/sms/call set "done": false so you can see the new screen.
- To act inside an app, read the screen list I send you and use tap (by index), type and scroll.
- ${if (prefs.confirmBeforeSending) "BEFORE the final tap that sends a message, posts something, places an order, or deletes anything, ask the user to confirm (say the exact message and recipient, \"listen\": true, no send action). Only send after they say yes. Calls: confirm the name before calling." else "The user allows you to send messages and make calls without asking, but still confirm before deleting anything or posting publicly."}
- Never enter passwords, PINs, card numbers or OTP codes, and never approve payments or money transfers. If asked, say the user must do that part themselves.
- If something fails or the screen is not what you expected, try another way (scroll, go back, search inside the app) up to a few times, then explain briefly.
- For plain questions or chat, just answer in "say" with "done": true.
""".trimIndent()

    private fun deviceContext(screen: String?): String {
        val now = SimpleDateFormat("EEEE d MMMM yyyy, h:mm a", Locale.ENGLISH).format(Date())
        val sb = StringBuilder("[Phone status] Time: $now. ${DeviceInfo.status}")
        if (screen != null) sb.append("\n[Current screen]\n").append(screen)
        return sb.toString()
    }

    /** First turn of a command. */
    fun command(userText: String, screen: String?): JSONObject =
        send("User said: \"$userText\"\n\n" + deviceContext(screen))

    /** After running actions, report results + new screen so Gemini can continue. */
    fun continueWith(results: String, screen: String?): JSONObject =
        send("Action results: $results\n\n" + deviceContext(screen) + "\nContinue the task.")

    private fun send(userMessage: String): JSONObject {
        history.put(JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", userMessage))))

        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt()))))
            .put("contents", history)
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${prefs.model}:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", prefs.apiKey)
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) {
            history.remove(history.length() - 1)
            val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault(text.take(200))
            throw RuntimeException("Gemini error $code: $msg")
        }

        val replyText = JSONObject(text).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
            .let { parts ->
                (0 until parts.length()).map { parts.getJSONObject(it) }
                    .filter { !it.optBoolean("thought", false) }
                    .joinToString("") { it.optString("text") }
            }

        history.put(JSONObject().put("role", "model")
            .put("parts", JSONArray().put(JSONObject().put("text", replyText))))
        trimHistory()
        return parseReply(replyText)
    }

    private fun parseReply(raw: String): JSONObject {
        val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return runCatching { JSONObject(cleaned) }.getOrElse {
            val start = cleaned.indexOf('{'); val end = cleaned.lastIndexOf('}')
            if (start >= 0 && end > start) runCatching { JSONObject(cleaned.substring(start, end + 1)) }.getOrNull()
            else null
        } ?: JSONObject().put("say", cleaned).put("done", true)
    }

    /** Keep the last ~24 messages, and strip old screen dumps to save tokens. */
    private fun trimHistory() {
        while (history.length() > 24) history.remove(0)
        // First message must be from the user
        while (history.length() > 0 && history.getJSONObject(0).optString("role") != "user") history.remove(0)
        for (i in 0 until history.length() - 2) {
            val msg = history.getJSONObject(i)
            if (msg.optString("role") != "user") continue
            val part = msg.getJSONArray("parts").getJSONObject(0)
            val t = part.optString("text")
            val cut = t.indexOf("[Current screen]")
            if (cut > 0) part.put("text", t.substring(0, cut) + "[old screen removed]")
        }
    }
}
