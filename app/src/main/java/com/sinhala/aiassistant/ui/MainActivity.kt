package com.sinhala.aiassistant.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.sinhala.aiassistant.ai.GeminiAgent
import com.sinhala.aiassistant.control.AssistantAccessibilityService
import com.sinhala.aiassistant.control.PhoneController
import com.sinhala.aiassistant.voice.VoiceManager
import com.sinhala.aiassistant.voice.VoiceWakeService
import kotlinx.coroutines.launch

data class ChatMessage(
    val sender: String, // "user", "ai", "action"
    val text: String
)

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_AUTO_LISTEN = "extra_auto_listen"
        const val EXTRA_WAKE_PHRASE = "extra_wake_phrase"
        private const val PREFS_NAME = "sinhala_ai_prefs"
        private const val KEY_API = "gemini_api_key"
    }

    private lateinit var voiceManager: VoiceManager
    private lateinit var phoneController: PhoneController
    private lateinit var geminiAgent: GeminiAgent
    private var autoListenTrigger = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        voiceManager = VoiceManager(this)
        phoneController = PhoneController(this)
        geminiAgent = GeminiAgent(phoneController)

        if (intent?.getBooleanExtra(EXTRA_AUTO_LISTEN, false) == true ||
            intent?.action == Intent.ACTION_ASSIST ||
            intent?.action == Intent.ACTION_VOICE_COMMAND
        ) {
            autoListenTrigger.value = true
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF4FC3F7),
                    secondary = Color(0xFF81C784),
                    background = Color(0xFF0F172A),
                    surface = Color(0xFF1E293B)
                )
            ) {
                AssistantScreen(
                    autoListenState = autoListenTrigger,
                    voiceManager = voiceManager,
                    geminiAgent = geminiAgent,
                    loadApiKey = {
                        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .getString(KEY_API, "") ?: ""
                    },
                    saveApiKey = { key ->
                        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit().putString(KEY_API, key.trim()).apply()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_AUTO_LISTEN, false) ||
            intent.action == Intent.ACTION_ASSIST ||
            intent.action == Intent.ACTION_VOICE_COMMAND
        ) {
            autoListenTrigger.value = true
        }
    }

    override fun onDestroy() {
        voiceManager.release()
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScreen(
    autoListenState: MutableState<Boolean>,
    voiceManager: VoiceManager,
    geminiAgent: GeminiAgent,
    loadApiKey: () -> String,
    saveApiKey: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var apiKey by remember { mutableStateOf(loadApiKey()) }
    var showApiDialog by remember { mutableStateOf(apiKey.isBlank()) }
    var showSetupSheet by remember { mutableStateOf(false) }

    var isListening by remember { mutableStateOf(false) }
    var isProcessing by remember { mutableStateOf(false) }
    var wakeEnabled by remember { mutableStateOf(VoiceWakeService.isRunning) }
    var partialText by remember { mutableStateOf("") }
    var typedInput by remember { mutableStateOf("") }

    val messages = remember {
        mutableStateListOf(
            ChatMessage(
                "ai",
                "ආයුබෝවන්! මම ඔබේ සිංහල AI සහායක. පහළ Mic බොත්තම ඔබා ඕනෑම දෙයක් කියන්න."
            )
        )
    }

    val requiredPermissions = remember {
        buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.CALL_PHONE)
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.SEND_SMS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    fun sendCommand(text: String) {
        if (text.isBlank() || isProcessing) return
        messages.add(ChatMessage("user", text))
        isProcessing = true
        scope.launch {
            val result = geminiAgent.processCommand(
                apiKey = apiKey,
                userText = text,
                onActionLog = { log -> messages.add(ChatMessage("action", log)) }
            )
            messages.add(ChatMessage("ai", result.replySinhala))
            voiceManager.speak(result.replySinhala)
            isProcessing = false
            if (wakeEnabled) {
                val resumeIntent = Intent(context, VoiceWakeService::class.java).apply {
                    action = VoiceWakeService.ACTION_RESUME_WAKE
                }
                context.startService(resumeIntent)
            }
        }
    }

    fun startVoiceInput() {
        val hasMic = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            permLauncher.launch(requiredPermissions)
            return
        }
        if (wakeEnabled) {
            val pauseIntent = Intent(context, VoiceWakeService::class.java).apply {
                action = VoiceWakeService.ACTION_PAUSE_WAKE
            }
            context.startService(pauseIntent)
        }
        voiceManager.stopSpeaking()
        isListening = true
        partialText = "සවන් දෙමින් සිටී..."
        voiceManager.startListening(
            onPartial = { partialText = it },
            onResult = { recognized ->
                isListening = false
                partialText = ""
                sendCommand(recognized)
            },
            onError = { err ->
                isListening = false
                partialText = ""
                messages.add(ChatMessage("ai", err))
                if (wakeEnabled) {
                    val resumeIntent = Intent(context, VoiceWakeService::class.java).apply {
                        action = VoiceWakeService.ACTION_RESUME_WAKE
                    }
                    context.startService(resumeIntent)
                }
            }
        )
    }

    LaunchedEffect(autoListenState.value) {
        if (autoListenState.value) {
            autoListenState.value = false
            startVoiceInput()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("සිංහල AI සහායක", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        val accOn = AssistantAccessibilityService.instance != null
                        Text(
                            text = if (accOn) "පූර්ණ පාලනය සක්‍රීයයි ✓" else "Accessibility අවසරය අවශ්‍යයි",
                            fontSize = 12.sp,
                            color = if (accOn) Color(0xFF81C784) else Color(0xFFFFB74D)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showSetupSheet = true }) {
                        Icon(Icons.Default.Security, contentDescription = "Permissions")
                    }
                    IconButton(onClick = { showApiDialog = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "API Key")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Quick Wake-Word Toggle Bar
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "\"හෙලෝ\" කිව්වම Auto Open වීම",
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp
                        )
                        Text(
                            "Background හඬ සවන්දීම",
                            fontSize = 11.sp,
                            color = Color.Gray
                        )
                    }
                    Switch(
                        checked = wakeEnabled,
                        onCheckedChange = { enable ->
                            val hasMic = ContextCompat.checkSelfPermission(
                                context, Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (!hasMic) {
                                permLauncher.launch(requiredPermissions)
                                return@Switch
                            }
                            wakeEnabled = enable
                            val svcIntent = Intent(context, VoiceWakeService::class.java)
                            if (enable) {
                                ContextCompat.startForegroundService(context, svcIntent)
                            } else {
                                context.stopService(svcIntent)
                            }
                        }
                    )
                }
            }

            // Chat list
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 12.dp)
            ) {
                items(messages) { msg ->
                    ChatBubble(msg)
                }
                if (partialText.isNotBlank()) {
                    item {
                        Text(
                            text = "🎤 $partialText",
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }
                if (isProcessing) {
                    item {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("සිතමින් සහ ක්‍රියාත්මක කරමින්...", fontSize = 13.sp, color = Color.LightGray)
                        }
                    }
                }
            }

            // Bottom input + Big Mic Button
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = typedInput,
                        onValueChange = { typedInput = it },
                        placeholder = { Text("මෙහි type කරන්න හෝ කතා කරන්න...") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = {
                            val txt = typedInput
                            typedInput = ""
                            sendCommand(txt)
                        },
                        enabled = typedInput.isNotBlank() && !isProcessing
                    ) {
                        Icon(Icons.Default.Send, contentDescription = "Send", tint = MaterialTheme.colorScheme.primary)
                    }
                }
                Spacer(Modifier.height(10.dp))
                FloatingActionButton(
                    onClick = {
                        if (isListening) {
                            voiceManager.stopListening()
                            isListening = false
                            partialText = ""
                        } else {
                            startVoiceInput()
                        }
                    },
                    shape = CircleShape,
                    containerColor = if (isListening) Color(0xFFEF5350) else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(64.dp)
                ) {
                    Icon(
                        imageVector = if (isListening) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = "Speak",
                        tint = Color.Black,
                        modifier = Modifier.size(32.dp)
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isListening) "නැවැත්වීමට ඔබන්න" else "කතා කිරීමට ඔබන්න",
                    fontSize = 12.sp,
                    color = Color.LightGray
                )
            }
        }
    }

    if (showApiDialog) {
        var tempKey by remember { mutableStateOf(apiKey) }
        AlertDialog(
            onDismissRequest = { if (apiKey.isNotBlank()) showApiDialog = false },
            title = { Text("Gemini API Key") },
            text = {
                Column {
                    Text(
                        "aistudio.google.com වෙතින් නොමිලේ ලබාගත් Gemini API Key එක මෙහි ඇතුළත් කරන්න:",
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = tempKey,
                        onValueChange = { tempKey = it },
                        label = { Text("API Key") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    apiKey = tempKey.trim()
                    saveApiKey(apiKey)
                    showApiDialog = false
                }) {
                    Text("සුරකින්න")
                }
            }
        )
    }

    if (showSetupSheet) {
        AlertDialog(
            onDismissRequest = { showSetupSheet = false },
            title = { Text("අවසර (Permissions) සැකසීම") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { permLauncher.launch(requiredPermissions) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("1. Mic, Call, Contacts, SMS අවසර දෙන්න")
                    }
                    Button(
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("2. Accessibility (පූර්ණ පාලනය) සක්‍රීය කරන්න")
                    }
                    Button(
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("3. Default Digital Assistant ලෙස තෝරන්න")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSetupSheet = false }) {
                    Text("වසන්න")
                }
            }
        )
    }
}

@Composable
fun ChatBubble(msg: ChatMessage) {
    val isUser = msg.sender == "user"
    val isAction = msg.sender == "action"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = when {
                isUser -> Color(0xFF1565C0)
                isAction -> Color(0xFF263238)
                else -> Color(0xFF1E293B)
            },
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Text(
                text = if (isAction) "⚡ ${msg.text}" else msg.text,
                color = if (isAction) Color(0xFF80CBC4) else Color.White,
                fontSize = if (isAction) 12.sp else 14.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }
}
