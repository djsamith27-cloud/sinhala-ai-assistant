package com.sinhala.aiassistant.control

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PhoneController(private val context: Context) {

    fun openApp(appName: String): String {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, 0)
        val query = appName.lowercase().trim()

        val match = apps.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().lowercase()
            val pkg = info.activityInfo.packageName.lowercase()
            label.contains(query) || pkg.contains(query)
        } ?: return "'$appName' නමින් App එකක් දුරකථනයේ හමු නොවීය."

        val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?: return "'$appName' විවෘත කිරීමට නොහැකි විය."
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return "${match.loadLabel(pm)} විවෘත කරන ලදී."
    }

    fun makeCall(contactOrNumber: String): String {
        val number = resolveNumber(contactOrNumber)
            ?: return "'$contactOrNumber' සඳහා දුරකථන අංකයක් හමු නොවීය."

        val hasCallPerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val intent = if (hasCallPerm) {
            Intent(Intent.ACTION_CALL, Uri.parse("tel:$number"))
        } else {
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number"))
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "$contactOrNumber ($number) වෙත ඇමතුම ලබා ගනිමින් පවතී."
    }

    fun sendSms(contactOrNumber: String, message: String): String {
        val number = resolveNumber(contactOrNumber)
            ?: return "'$contactOrNumber' සඳහා දුරකථන අංකයක් හමු නොවීය."

        val hasSmsPerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED

        return if (hasSmsPerm) {
            try {
                val smsManager = context.getSystemService(SmsManager::class.java)
                smsManager.sendTextMessage(number, null, message, null, null)
                "$contactOrNumber ($number) වෙත SMS පණිවිඩය යවන ලදී."
            } catch (e: Exception) {
                openSmsComposer(number, message)
            }
        } else {
            openSmsComposer(number, message)
        }
    }

    private fun openSmsComposer(number: String, message: String): String {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "$number සඳහා SMS පණිවිඩ තිරය විවෘත කරන ලදී."
    }

    private fun resolveNumber(input: String): String? {
        val cleaned = input.trim()
        if (cleaned.all { it.isDigit() || it == '+' || it == '-' || it == ' ' } && cleaned.any { it.isDigit() }) {
            return cleaned.replace(" ", "")
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val cursor = context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$cleaned%"),
            null
        )
        cursor?.use {
            if (it.moveToFirst()) {
                return it.getString(1)
            }
        }
        return null
    }

    fun toggleFlashlight(enable: Boolean): String {
        return try {
            val camManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = camManager.cameraIdList.firstOrNull()
                ?: return "Flashlight හමු නොවීය."
            camManager.setTorchMode(cameraId, enable)
            if (enable) "Flashlight දල්වන ලදී." else "Flashlight නිවා දමන ලදී."
        } catch (e: Exception) {
            "Flashlight පාලනය කිරීමේ දෝෂයකි: ${e.message}"
        }
    }

    fun setAlarm(hour: Int, minute: Int, label: String): String {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "සිංහල AI Alarm" })
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            String.format(Locale.US, "%02d:%02d සඳහා Alarm එක සකසන ලදී.", hour, minute)
        } catch (e: Exception) {
            "Alarm එක සැකසීමට නොහැකි විය: ${e.message}"
        }
    }

    fun openUrlOrSearch(query: String): String {
        val uri = if (query.startsWith("http://") || query.startsWith("https://")) {
            Uri.parse(query)
        } else {
            Uri.parse("https://www.google.com/search?q=${Uri.encode(query)}")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "'$query' සඳහා Browser එක විවෘත කරන ලදී."
    }

    fun adjustVolume(action: String): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (action.uppercase()) {
            "UP" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "ශබ්දය වැඩි කරන ලදී."
            }
            "DOWN" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "ශබ්දය අඩු කරන ලදී."
            }
            "MUTE" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "ශබ්දය නිහඬ (Mute) කරන ලදී."
            }
            else -> "නොදන්නා ශබ්ද විධානයකි."
        }
    }

    fun getDeviceStatus(): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val time = SimpleDateFormat("yyyy-MM-dd hh:mm a", Locale.US).format(Date())
        return "බැටරිය: $battery%, වේලාව: $time"
    }
}
