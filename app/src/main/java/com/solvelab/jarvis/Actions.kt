package com.solvelab.jarvis

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONObject

/** Live phone status that is sent to Gemini with each request. */
object DeviceInfo {
    @Volatile var status: String = ""
    fun refresh(ctx: Context) {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val vol = am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 /
            am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        status = "Battery $pct%${if (charging) " (charging)" else ""}. Media volume $vol%. " +
            "Screen control: ${if (JarvisAccessibility.isOn()) "ON" else "OFF (ask user to enable Jarvis in Accessibility settings)"}."
    }
}

/** Executes the actions Gemini decides on. Returns a short result for each. */
class Actions(private val ctx: Context) {

    private var torchOn = false

    fun run(action: JSONObject): String {
        val type = action.optString("type")
        return try {
            when (type) {
                "open_app" -> openApp(action.optString("app"))
                "open_url" -> launch(Intent(Intent.ACTION_VIEW, Uri.parse(action.optString("url"))), "opened url")
                "web_search" -> launch(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(action.optString("query")))),
                    "searched")
                "youtube" -> launch(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(action.optString("query")))),
                    "opened YouTube results")
                "call" -> call(action.optString("to"))
                "whatsapp" -> whatsapp(action.optString("to"), action.optString("text"))
                "sms" -> sms(action.optString("to"), action.optString("text"))
                "tap" -> needA11y { it.tapIndex(action.optInt("index", -1)).ok("tapped #${action.optInt("index")}") }
                "tap_text" -> needA11y { it.tapText(action.optString("text")).ok("tapped '${action.optString("text")}'") }
                "type" -> needA11y {
                    val idx = if (action.has("index")) action.optInt("index") else null
                    it.typeText(action.optString("text"), idx).ok("typed text")
                }
                "scroll" -> needA11y { it.scroll(action.optString("direction", "down") != "up").ok("scrolled") }
                "global" -> needA11y { it.global(action.optString("name")).ok("did ${action.optString("name")}") }
                "torch" -> torch(action.optBoolean("on", !torchOn))
                "volume" -> volume(action)
                "media" -> media(action.optString("command", "play_pause"))
                "alarm" -> launch(Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, action.optInt("hour"))
                    putExtra(AlarmClock.EXTRA_MINUTES, action.optInt("minute"))
                    putExtra(AlarmClock.EXTRA_MESSAGE, action.optString("label", "Jarvis alarm"))
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                }, "alarm set")
                "timer" -> launch(Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, action.optInt("seconds", 60))
                    putExtra(AlarmClock.EXTRA_MESSAGE, action.optString("label", "Jarvis timer"))
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                }, "timer started")
                "settings" -> settings(action.optString("page", "main"))
                "wait" -> { Thread.sleep(action.optLong("ms", 1000).coerceIn(0, 8000)); "waited" }
                else -> "unknown action '$type'"
            }
        } catch (e: Exception) {
            "$type failed: ${e.message}"
        }
    }

    private fun Boolean.ok(msg: String) = if (this) msg else "FAILED: $msg"

    private fun needA11y(block: (JarvisAccessibility) -> String): String {
        val a = JarvisAccessibility.instance ?: return "FAILED: screen control is off. Enable Jarvis in Accessibility settings."
        return block(a)
    }

    /** Start activities from the accessibility service when possible (allowed from background). */
    private fun launch(intent: Intent, okMsg: String): String {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val starter: Context = JarvisAccessibility.instance ?: ctx
        return try {
            starter.startActivity(intent); okMsg
        } catch (e: ActivityNotFoundException) {
            "FAILED: no app can handle that"
        }
    }

    private fun openApp(name: String): String {
        val pm = ctx.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(main, 0)
        val q = name.lowercase().trim()
        fun label(i: android.content.pm.ResolveInfo) = i.loadLabel(pm).toString().lowercase()
        val match = apps.firstOrNull { label(it) == q }
            ?: apps.firstOrNull { label(it).startsWith(q) }
            ?: apps.firstOrNull { label(it).contains(q) }
            ?: apps.firstOrNull { it.activityInfo.packageName.lowercase().contains(q.replace(" ", "")) }
            ?: return "FAILED: no app named '$name' is installed"
        val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return "FAILED: cannot open $name"
        return launch(intent, "opened ${match.loadLabel(pm)}")
    }

    /** Turns "Ali" or "0300 1234567" into a phone number. */
    private fun resolveNumber(to: String): String? {
        val digits = to.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 7) return digits
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(to))
        ctx.contentResolver.query(
            uri, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null
        )?.use { c -> if (c.moveToFirst()) return c.getString(0) }
        return null
    }

    /** WhatsApp needs full international format, e.g. 923001234567 for Pakistan. */
    private fun internationalize(num: String): String {
        var n = num.filter { it.isDigit() || it == '+' }
        if (n.startsWith("+")) return n.drop(1)
        if (n.startsWith("00")) return n.drop(2)
        if (n.startsWith("0")) n = "92" + n.drop(1)
        return n
    }

    private fun call(to: String): String {
        val num = resolveNumber(to) ?: return "FAILED: couldn't find a number for '$to' (contacts permission needed?)"
        val hasCall = ctx.checkSelfPermission(android.Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val intent = Intent(if (hasCall) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(num)))
        return launch(intent, if (hasCall) "calling $to" else "opened dialer for $to (tap call)")
    }

    private fun whatsapp(to: String, text: String): String {
        val num = resolveNumber(to) ?: return "FAILED: couldn't find a number for '$to'"
        val uri = Uri.parse("https://wa.me/${internationalize(num)}?text=" + Uri.encode(text))
        val intent = Intent(Intent.ACTION_VIEW, uri)
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            try {
                ctx.packageManager.getPackageInfo(pkg, 0)
                intent.setPackage(pkg)
                return launch(intent, "opened WhatsApp chat with $to, message typed; tap Send to send")
            } catch (_: PackageManager.NameNotFoundException) {}
        }
        return "FAILED: WhatsApp is not installed"
    }

    private fun sms(to: String, text: String): String {
        val num = resolveNumber(to) ?: return "FAILED: couldn't find a number for '$to'"
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(num))).putExtra("sms_body", text)
        return launch(intent, "opened SMS to $to with text typed; tap Send to send")
    }

    private fun torch(on: Boolean): String {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "FAILED: no flashlight"
        cm.setTorchMode(id, on)
        torchOn = on
        return if (on) "torch on" else "torch off"
    }

    private fun volume(a: JSONObject): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(stream)
        when {
            a.has("level") -> am.setStreamVolume(stream, (a.optInt("level").coerceIn(0, 100) * max / 100), AudioManager.FLAG_SHOW_UI)
            a.optString("change") == "up" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            a.optString("change") == "down" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            a.optString("change") == "mute" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
        }
        return "volume now ${am.getStreamVolume(stream) * 100 / max}%"
    }

    private fun media(cmd: String): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val key = when (cmd) {
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        return "media $cmd"
    }

    private fun settings(page: String): String {
        val action = when (page) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return launch(Intent(action), "opened $page settings")
    }
}
