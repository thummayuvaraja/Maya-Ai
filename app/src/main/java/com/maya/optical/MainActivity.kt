package com.maya.optical

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import org.json.JSONArray

private val COLOR_MAP = mapOf(
    "cyan" to Color(0xFF38E1FF),
    "blue" to Color(0xFF3B82F6),
    "red" to Color(0xFFFF1E3C),
    "crimson" to Color(0xFFFF1E3C),
    "yellow" to Color(0xFFFACC15),
    "gold" to Color(0xFFFBBF24),
    "purple" to Color(0xFFA855F7),
    "violet" to Color(0xFFA855F7),
    "green" to Color(0xFF22C55E),
    "orange" to Color(0xFFFB923C),
    "pink" to Color(0xFFF472B6),
    "white" to Color(0xFFF1F5F9)
)

private val FEMALE_VOICES = listOf("Aoede", "Kore", "Leda", "Zephyr")

class MainActivity : ComponentActivity() {

    private val engine = GeminiLiveEngine()
    private var pendingStart: (() -> Unit)? = null

    private val micLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) pendingStart?.invoke()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Request highest display refresh rate (144Hz on OPPO K14 Plus)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.supportedModes?.maxByOrNull { it.refreshRate }?.let { mode ->
                window.attributes = window.attributes.apply { preferredDisplayModeId = mode.modeId }
            }
        }

        val prefs = getSharedPreferences("maya_optical_prefs", Context.MODE_PRIVATE)

        setContent {
            MayaOpticalScreen(
                prefs = prefs,
                engine = engine,
                ensureMic = { onReady ->
                    val ok = ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    if (ok) onReady() else {
                        pendingStart = onReady
                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }
            )
        }
    }

    override fun onDestroy() {
        engine.disconnect()
        super.onDestroy()
    }
}

@Composable
private fun MayaOpticalScreen(
    prefs: android.content.SharedPreferences,
    engine: GeminiLiveEngine,
    ensureMic: (() -> Unit) -> Unit
) {
    var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
    var voice by remember { mutableStateOf(prefs.getString("voice", "Aoede") ?: "Aoede") }
    var accentKey by remember { mutableStateOf("cyan") }
    var isMangekyo by remember { mutableStateOf(false) }
    var shockTrigger by remember { mutableIntStateOf(1) }

    var isLive by remember { mutableStateOf(false) }
    var isSpeaking by remember { mutableStateOf(false) }
    var voiceLevel by remember { mutableFloatStateOf(0f) }
    var whisper by remember { mutableStateOf("") }

    var showDrawer by remember { mutableStateOf(false) }
    var showKeyModal by remember { mutableStateOf(apiKey.isBlank()) }
    var showMemModal by remember { mutableStateOf(false) }

    var keyDraft by remember { mutableStateOf("") }
    var cmdDraft by remember { mutableStateOf("") }

    var memories by remember {
        mutableStateOf(loadMemories(prefs))
    }

    val accent = COLOR_MAP[accentKey] ?: Color(0xFF38E1FF)

    fun saveAutoMemory(input: String) {
        val clean = input.trim()
        val rx = Regex("\\b(my name is|i am|i'm|i like|i love|my hobby is|my goal is|i want to|i live in|i study)\\b.+", RegexOption.IGNORE_CASE)
        if (rx.containsMatchIn(clean)) {
            val sentence = clean.replaceFirstChar { it.uppercase() }.trimEnd('.', '!', '?') + "."
            if (!memories.contains(sentence)) {
                val updated = listOf(sentence) + memories
                memories = updated
                saveMemories(prefs, updated)
            }
        }
    }

    fun startLive(autoGreet: Boolean) {
        if (apiKey.isBlank()) {
            showKeyModal = true
            return
        }
        ensureMic {
            engine.connect(
                apiKey = apiKey,
                voiceName = voice,
                memories = memories,
                autoGreet = autoGreet,
                onState = { connected, speaking, caption ->
                    isLive = connected
                    isSpeaking = speaking
                    if (caption.isNotBlank()) whisper = caption
                },
                onAmplitude = { lv -> voiceLevel = lv }
            )
        }
    }

    fun toggleMorph() {
        val next = !isMangekyo
        isMangekyo = next
        accentKey = if (next) "red" else "cyan"
        shockTrigger++
        MayaSfx.play(mangekyo = next)
    }

    fun handleCommand(raw: String) {
        val clean = raw.trim()
        if (clean.isEmpty()) return
        val low = clean.lowercase()
        saveAutoMemory(clean)

        if (low.contains("voice") && (low.contains("open") || low.contains("show") || low.contains("change"))) {
            showDrawer = true
            return
        }
        if (low.contains("memory")) {
            showMemModal = true
            return
        }
        if (low.contains("setting") || low.contains("menu")) {
            showDrawer = true
            return
        }

        val hitColor = COLOR_MAP.keys.firstOrNull { low.contains(it) }
        if (hitColor != null) {
            accentKey = hitColor
            shockTrigger++
            MayaSfx.play(mangekyo = isMangekyo)
        }

        if (low.contains("mangekyo")) {
            isMangekyo = true
            if (hitColor == null) accentKey = "red"
            shockTrigger++
            MayaSfx.play(mangekyo = true)
            if (!engine.sendText("Say briefly: Mangekyo engaged.")) whisper = "Mangekyo engaged."
            return
        }
        if (low.contains("sharingan") || low.contains("tomoe")) {
            isMangekyo = false
            if (hitColor == null) accentKey = "cyan"
            shockTrigger++
            MayaSfx.play(mangekyo = false)
            if (!engine.sendText("Say briefly: Optical core active.")) whisper = "Optical core active."
            return
        }
        if (hitColor != null) {
            if (!engine.sendText("Say briefly: Switched to $hitColor.")) whisper = "Switched to $hitColor."
            return
        }

        if (!engine.sendText(clean)) {
            startLive(autoGreet = false)
        }
    }

    LaunchedEffect(Unit) {
        MayaSfx.play(mangekyo = false)
        if (apiKey.isNotBlank()) startLive(autoGreet = true)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.14f), Color(0xFF020307)),
                    radius = 1200f
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // Minimal topbar: MAYA + 2-line menu icon
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 16.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { shockTrigger++; MayaSfx.play(isMangekyo) }
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (isLive) accent else Color(0xFF6B7280))
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "M A Y A",
                    color = Color(0xFFF4F7FF),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 3.sp
                )
            }

            // 2-line minimal menu button
            Column(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0x14FFFFFF))
                    .border(1.dp, Color(0x22FFFFFF), CircleShape)
                    .clickable { showDrawer = true },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(Modifier.width(16.dp).height(1.6.dp).background(Color.White))
                Spacer(Modifier.height(5.dp))
                Box(Modifier.width(16.dp).height(1.6.dp).background(Color.White))
            }
        }

        // Center Optical Core + subtle word-synced subtitle whisper
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            OpticalCore(
                accentColor = accent,
                isMangekyo = isMangekyo,
                voiceLevel = if (isSpeaking || isLive) voiceLevel else 0f,
                shockTrigger = shockTrigger,
                onTap = { toggleMorph() },
                sizeDp = 320.dp
            )

            Spacer(Modifier.height(16.dp))

            AnimatedVisibility(visible = whisper.isNotBlank(), enter = fadeIn(), exit = fadeOut()) {
                Text(
                    text = whisper,
                    color = Color(0xE6F4F7FF),
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp)
                )
            }
        }

        // Slim bottom command capsule with live mic toggle
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .clip(RoundedCornerShape(50))
                .background(Color(0xCC0A0E18))
                .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(50))
                .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (cmdDraft.isEmpty()) {
                    Text("Ask Maya...", color = Color(0x88C8D4F0), fontSize = 14.sp)
                }
                BasicTextField(
                    value = cmdDraft,
                    onValueChange = { cmdDraft = it },
                    textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                    cursorBrush = SolidColor(accent),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(if (isLive) accent else Color(0x18FFFFFF))
                    .clickable {
                        if (isLive) {
                            engine.disconnect()
                            isLive = false
                            isSpeaking = false
                            voiceLevel = 0f
                            whisper = ""
                        } else {
                            startLive(autoGreet = false)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Mic,
                    contentDescription = "Voice",
                    tint = if (isLive) Color(0xFF02040A) else Color.White,
                    modifier = Modifier.size(19.dp)
                )
            }

            Spacer(Modifier.width(6.dp))

            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(accent)
                    .clickable {
                        val v = cmdDraft.trim()
                        if (v.isNotEmpty()) {
                            cmdDraft = ""
                            handleCommand(v)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.ArrowUpward,
                    contentDescription = "Send",
                    tint = Color(0xFF02040A),
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Clean Slide-Over 2-Line Menu Drawer (ONLY Voices + Memory)
        AnimatedVisibility(visible = showDrawer, enter = fadeIn(), exit = fadeOut()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xAA000000))
                    .clickable { showDrawer = false }
            ) {
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxWidth(0.76f)
                        .fillMaxHeight()
                        .background(Color(0xF5080B14))
                        .border(1.dp, Color(0x20FFFFFF))
                        .clickable(enabled = false) {}
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("MAYA", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp).clickable { showDrawer = false }
                        )
                    }

                    Text("VOICES", color = Color(0x88C8D4F0), fontSize = 11.sp, letterSpacing = 2.sp)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FEMALE_VOICES.chunked(2).forEach { pair ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                pair.forEach { v ->
                                    val active = v == voice
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (active) accent.copy(alpha = 0.22f) else Color(0x10FFFFFF))
                                            .border(1.dp, if (active) accent else Color(0x1EFFFFFF), RoundedCornerShape(12.dp))
                                            .clickable {
                                                voice = v
                                                prefs.edit().putString("voice", v).apply()
                                                showDrawer = false
                                                startLive(autoGreet = true)
                                            }
                                            .padding(vertical = 11.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(v, color = Color.White, fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0x10FFFFFF))
                            .border(1.dp, Color(0x1EFFFFFF), RoundedCornerShape(14.dp))
                            .clickable {
                                showDrawer = false
                                showMemModal = true
                            }
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Memory", color = Color.White, fontSize = 14.sp)
                        Text("→", color = Color(0x88C8D4F0), fontSize = 14.sp)
                    }
                }
            }
        }

        // One-Time API Key Popup (disappears forever after saving!)
        if (showKeyModal) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xCC020308)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(0.86f)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF0B0F1D))
                        .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(22.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("ACTIVATE MAYA", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.5.sp)
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        placeholder = { Text("Paste Gemini API key (AIza...)") },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = accent,
                            unfocusedBorderColor = Color(0x28FFFFFF),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(accent)
                            .clickable {
                                val cleaned = keyDraft.trim()
                                if (cleaned.isNotEmpty()) {
                                    apiKey = cleaned
                                    prefs.edit().putString("api_key", cleaned).apply()
                                    keyDraft = ""
                                    showKeyModal = false
                                    MayaSfx.play(mangekyo = true)
                                    startLive(autoGreet = true)
                                }
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Activate", color = Color(0xFF02040A), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Auto-Written Memory Sentences Modal
        if (showMemModal) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xCC020308))
                    .clickable { showMemModal = false },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(0.86f)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF0B0F1D))
                        .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(22.dp))
                        .clickable(enabled = false) {}
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("MEMORY", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.5.sp)
                        Icon(Icons.Rounded.Close, "Close", tint = Color.White, modifier = Modifier.clickable { showMemModal = false })
                    }
                    if (memories.isEmpty()) {
                        Text("Maya saves details automatically as you talk.", color = Color(0x88C8D4F0), fontSize = 13.sp)
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().height(220.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(memories) { sentence ->
                                Text(
                                    text = sentence,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0x10FFFFFF))
                                        .padding(11.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun loadMemories(prefs: android.content.SharedPreferences): List<String> {
    val raw = prefs.getString("memories", null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())
}

private fun saveMemories(prefs: android.content.SharedPreferences, items: List<String>) {
    val arr = JSONArray()
    items.forEach { arr.put(it) }
    prefs.edit().putString("memories", arr.toString()).apply()
}
