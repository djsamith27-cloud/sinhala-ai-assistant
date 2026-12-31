package com.sinhala.aiassistant.ai

import com.sinhala.aiassistant.control.AssistantAccessibilityService
import com.sinhala.aiassistant.control.PhoneController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AgentResult(
    val replySinhala: String,
    val actionsTaken: List<String>
)

class GeminiAgent(private val phoneController: PhoneController) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val systemPrompt = """
        ඔබ Android දුරකථනයක සම්පූර්ණ පාලනය ඇති බුද්ධිමත් "සිංහල AI සහායක" (Sinhala AI Assistant) වේ.
        පරිශීලකයා සිංහලෙන් හෝ ඉංග්‍රීසියෙන් කතා කළ විට, ඔබ:
        1. අවශ්‍ය නම් ලබා දී ඇති tools (functions) භාවිතා කර දුරකථනයේ අදාළ ක්‍රියාවන් (App open කිරීම, Call ගැනීම, SMS යැවීම, Screen එක කියවා buttons click කිරීම, Type කිරීම, Scroll කිරීම, Flashlight, Alarm, Volume ආදිය) සිදු කරන්න.
        2. App එකක් ඇතුළේ වැඩක් කිරීමට අවශ්‍ය නම්, පළමුව open_app භාවිතා කර, මදක් රැඳී get_screen_content මගින් තිරය පරීක්ෂා කර, click_on_screen හෝ type_on_screen භාවිතා කරන්න.
        3. අවසාන පිළිතුර සැමවිටම සරල, පැහැදිලි, ආචාරශීලී **සිංහල භාෂාවෙන්** (හඬින් කියවීමට සුදුසු ලෙස කෙටියෙන්) ලබා දෙන්න.
    """.trimIndent()

    suspend fun processCommand(
        apiKey: String,
        userText: String,
        onActionLog: (String) -> Unit = {}
    ): AgentResult = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext AgentResult(
                "කරුණාකර මුලින්ම Settings වෙත ගොස් ඔබේ Gemini API Key එක ඇතුළත් කරන්න.",
                emptyList()
            )
        }

        val actionsTaken = mutableListOf<String>()
        val contents = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", userText))
                })
            })
        }

        // Allow up to 6 tool-calling steps for multi-step UI automation
        for (step in 0 until 6) {
            val responseJson = callGeminiApi(apiKey, contents)
                ?: return@withContext AgentResult(
                    "AI සේවාව සමඟ සම්බන්ධ වීමට නොහැකි විය. අන්තර්ජාලය හෝ API Key එක පරීක්ෂා කරන්න.",
                    actionsTaken
                )

            if (responseJson.has("error")) {
                val errMsg = responseJson.getJSONObject("error").optString("message", "Unknown error")
                return@withContext AgentResult("දෝෂයකි: $errMsg", actionsTaken)
            }

            val candidates = responseJson.optJSONArray("candidates")
            val candidate = candidates?.optJSONObject(0)
            val content = candidate?.optJSONObject("content")
            val parts = content?.optJSONArray("parts")

            if (content == null || parts == null || parts.length() == 0) {
                return@withContext AgentResult("පිළිතුරක් ලබා ගැනීමට නොහැකි විය.", actionsTaken)
            }

            // Append model turn to conversation
            contents.put(content)

            val functionCalls = mutableListOf<JSONObject>()
            val textParts = mutableListOf<String>()

            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                if (part.has("functionCall")) {
                    functionCalls.add(part.getJSONObject("functionCall"))
                } else if (part.has("text")) {
                    textParts.add(part.getString("text"))
                }
            }

            if (functionCalls.isEmpty()) {
                val reply = textParts.joinToString(" ").trim()
                    .ifEmpty { "කාර්යය සම්පූර්ණයි." }
                return@withContext AgentResult(reply, actionsTaken)
            }

            // Execute each requested function call
            val functionResponseParts = JSONArray()
            for (fc in functionCalls) {
                val name = fc.getString("name")
                val args = fc.optJSONObject("args") ?: JSONObject()
                val resultStr = executeTool(name, args)
                val logEntry = "$name → $resultStr"
                actionsTaken.add(logEntry)
                withContext(Dispatchers.Main) { onActionLog(logEntry) }

                // Small pause after UI actions so the screen settles
                if (name in setOf("open_app", "click_on_screen", "type_on_screen", "scroll_screen", "press_system_button")) {
                    delay(900)
                }

                functionResponseParts.put(JSONObject().apply {
                    put("functionResponse", JSONObject().apply {
                        put("name", name)
                        put("response", JSONObject().put("result", resultStr))
                    })
                })
            }

            contents.put(JSONObject().apply {
                put("role", "user")
                put("parts", functionResponseParts)
            })
        }

        AgentResult("කාර්යයන් කිහිපයක් සිදු කරන ලදී.", actionsTaken)
    }

    private fun executeTool(name: String, args: JSONObject): String {
        val acc = AssistantAccessibilityService.instance
        return when (name) {
            "open_app" -> phoneController.openApp(args.optString("app_name"))
            "make_call" -> phoneController.makeCall(args.optString("contact_or_number"))
            "send_sms" -> phoneController.sendSms(
                args.optString("contact_or_number"),
                args.optString("message")
            )
            "toggle_flashlight" -> phoneController.toggleFlashlight(args.optBoolean("enable", true))
            "set_alarm" -> phoneController.setAlarm(
                args.optInt("hour", 7),
                args.optInt("minute", 0),
                args.optString("label", "")
            )
            "open_url_or_search" -> phoneController.openUrlOrSearch(args.optString("query"))
            "adjust_volume" -> phoneController.adjustVolume(args.optString("action", "UP"))
            "device_status" -> phoneController.getDeviceStatus()
            "get_screen_content" -> {
                acc?.getScreenSummary()
                    ?: "Accessibility Service සක්‍රීය කර නැත. කරුණාකර Settings වලින් 'සිංහල AI දුරකථන පාලනය' සක්‍රීය කරන්න."
            }
            "click_on_screen" -> {
                val target = args.optString("text_or_description")
                if (acc == null) {
                    "Accessibility Service සක්‍රීය කර නැත."
                } else if (acc.clickNodeByText(target)) {
                    "'$target' click කරන ලදී."
                } else {
                    "තිරයේ '$target' හමු නොවීය."
                }
            }
            "type_on_screen" -> {
                val text = args.optString("text")
                if (acc == null) {
                    "Accessibility Service සක්‍රීය කර නැත."
                } else if (acc.typeText(text)) {
                    "'$text' type කරන ලදී."
                } else {
                    "Type කිරීමට input box එකක් හමු නොවීය."
                }
            }
            "scroll_screen" -> {
                val dir = args.optString("direction", "down")
                if (acc == null) {
                    "Accessibility Service සක්‍රීය කර නැත."
                } else if (acc.scroll(dir)) {
                    "$dir දිශාවට scroll කරන ලදී."
                } else {
                    "Scroll කිරීමට නොහැකි විය."
                }
            }
            "press_system_button" -> {
                val btn = args.optString("button", "BACK")
                if (acc == null) {
                    "Accessibility Service සක්‍රීය කර නැත."
                } else if (acc.pressSystemButton(btn)) {
                    "$btn බොත්තම ඔබන ලදී."
                } else {
                    "$btn බොත්තම එබීමට නොහැකි විය."
                }
            }
            else -> "නොදන්නා tool එකකි: $name"
        }
    }

    private fun callGeminiApi(apiKey: String, contents: JSONArray): JSONObject? {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
        val bodyJson = JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            })
            put("contents", contents)
            put("tools", JSONArray().put(JSONObject().put("functionDeclarations", buildToolDeclarations())))
        }

        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return try {
            client.newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (raw.isBlank()) null else JSONObject(raw)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildToolDeclarations(): JSONArray = JSONArray().apply {
        put(tool("open_app", "Open any installed app on the phone by name", mapOf("app_name" to "STRING")))
        put(tool("make_call", "Call a contact name or phone number", mapOf("contact_or_number" to "STRING")))
        put(tool("send_sms", "Send an SMS message to a contact or number", mapOf("contact_or_number" to "STRING", "message" to "STRING")))
        put(tool("toggle_flashlight", "Turn phone flashlight on or off", mapOf("enable" to "BOOLEAN")))
        put(tool("set_alarm", "Set an alarm on the phone", mapOf("hour" to "INTEGER", "minute" to "INTEGER", "label" to "STRING")))
        put(tool("open_url_or_search", "Open a URL or search Google in browser", mapOf("query" to "STRING")))
        put(tool("adjust_volume", "Adjust media volume: UP, DOWN, or MUTE", mapOf("action" to "STRING")))
        put(tool("device_status", "Get current battery level and time", emptyMap()))
        put(tool("get_screen_content", "Read visible text and clickable buttons on the current phone screen", emptyMap()))
        put(tool("click_on_screen", "Click a button or UI element on the current screen matching text or description", mapOf("text_or_description" to "STRING")))
        put(tool("type_on_screen", "Type text into the focused or editable field on the current screen", mapOf("text" to "STRING")))
        put(tool("scroll_screen", "Scroll the current screen: down, up, left, or right", mapOf("direction" to "STRING")))
        put(tool("press_system_button", "Press system navigation button: BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS", mapOf("button" to "STRING")))
    }

    private fun tool(name: String, description: String, params: Map<String, String>): JSONObject {
        val props = JSONObject()
        val req = JSONArray()
        for ((pName, pType) in params) {
            props.put(pName, JSONObject().put("type", pType))
            req.put(pName)
        }
        return JSONObject().apply {
            put("name", name)
            put("description", description)
            if (params.isNotEmpty()) {
                put("parameters", JSONObject().apply {
                    put("type", "OBJECT")
                    put("properties", props)
                    put("required", req)
                })
            }
        }
    }
}
