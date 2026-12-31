package com.sinhala.aiassistant.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import com.sinhala.aiassistant.ui.MainActivity

/**
 * Foreground service that listens in the background for a wake phrase
 * (e.g. "හෙලෝ", "සහායක", "ජාවිස්", "assistant") and launches MainActivity
 * ready to take a command.
 */
class VoiceWakeService : Service() {

    companion object {
        const val CHANNEL_ID = "sinhala_ai_wake_channel"
        const val NOTIF_ID = 1001
        const val ACTION_PAUSE_WAKE = "com.sinhala.aiassistant.PAUSE_WAKE"
        const val ACTION_RESUME_WAKE = "com.sinhala.aiassistant.RESUME_WAKE"

        @Volatile
        var isRunning = false
            private set

        @Volatile
        var isPausedForCommand = false
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    private val wakeWords = listOf(
        "හෙලෝ", "hello", "සහායක", "ජාවිස්", "jarvis", "assistant", "hey ai", "ඒයි"
    )

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())
        scheduleListen(500)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_WAKE -> {
                isPausedForCommand = true
                destroyRecognizer()
            }
            ACTION_RESUME_WAKE -> {
                isPausedForCommand = false
                scheduleListen(800)
            }
        }
        return START_STICKY
    }

    private fun scheduleListen(delayMs: Long) {
        handler.removeCallbacksAndMessages(null)
        if (!isRunning || isPausedForCommand) return
        handler.postDelayed({ startWakeListen() }, delayMs)
    }

    private fun startWakeListen() {
        if (!isRunning || isPausedForCommand) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return

        destroyRecognizer()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    scheduleListen(1200)
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val matched = matches.firstOrNull { text ->
                        val lower = text.lowercase()
                        wakeWords.any { w -> lower.contains(w) }
                    }
                    if (matched != null) {
                        triggerAssistant(matched)
                    } else {
                        scheduleListen(500)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "si-LK")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try {
            recognizer?.startListening(intent)
        } catch (_: Exception) {
            scheduleListen(1500)
        }
    }

    private fun triggerAssistant(heardPhrase: String) {
        isPausedForCommand = true
        destroyRecognizer()
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_AUTO_LISTEN, true)
            putExtra(MainActivity.EXTRA_WAKE_PHRASE, heardPhrase)
        }
        startActivity(launchIntent)
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.stopListening()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "සිංහල AI හඬ සවන්දීම",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("සිංහල AI සහායක සක්‍රීයයි")
            .setContentText("\"හෙලෝ\" හෝ \"සහායක\" කියා කතා කරන්න")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
