package app.keyflow

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.keyflow.core.ClaudeClient
import app.keyflow.core.Mode
import app.keyflow.core.PromptBuilder
import app.keyflow.core.PromptConfig
import app.keyflow.core.TransformRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Accent = Color(0xFF6D5CF6)
private val AccentDark = Color(0xFF8B7BFF)
private val Gradient = Brush.linearGradient(listOf(Color(0xFF8B5CF6), Color(0xFF4F8CFF)))

/** Companion app: setup steps, API key and settings. The keyboard itself is KeyflowIme. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = Prefs(this)
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if (dark) darkColorScheme(primary = AccentDark, background = Color(0xFF111113), surface = Color(0xFF1C1C1F), surfaceVariant = Color(0xFF26262A))
            else lightColorScheme(primary = Accent, background = Color(0xFFF5F5F7), surface = Color.White, surfaceVariant = Color(0xFFEDEDF0))
            MaterialTheme(colorScheme = scheme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Screen(prefs) }
            }
        }
    }
}

private fun Context.keyboardEnabled(): Boolean {
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    return imm.enabledInputMethodList.any { it.packageName == packageName }
}

private fun Context.keyboardSelected(): Boolean =
    Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.startsWith(packageName) == true

@Composable
private fun Screen(prefs: Prefs) {
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(ctx.keyboardEnabled()) }
    var selected by remember { mutableStateOf(ctx.keyboardSelected()) }
    var hasKey by remember { mutableStateOf(!prefs.apiKey.isNullOrBlank()) }

    // Re-check setup when coming back from system settings.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) { enabled = ctx.keyboardEnabled(); selected = ctx.keyboardSelected() }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    // The picker is a dialog over us, so ON_RESUME doesn't fire; poll briefly instead.
    LaunchedEffect(enabled) { while (true) { kotlinx.coroutines.delay(800); selected = ctx.keyboardSelected() } }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).systemBarsPadding().imePadding().padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xFF141418)), contentAlignment = Alignment.Center) {
                Text("✦", color = Color(0xFF8B7BFF), fontSize = 18.sp)
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Keyflow", fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                Text("Your keyboard, now intelligent.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            }
        }

        val ready = enabled && selected && hasKey
        Section(if (ready) "Ready" else "Set up") {
            Step(1, "Turn on the Keyflow keyboard", enabled) {
                ctx.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
            Step(2, "Switch to Keyflow", selected, enabledAction = enabled) {
                (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            }
            Step(3, "Add your Claude API key", hasKey, action = null)
            ApiKeyField(prefs, hasKey) { hasKey = it }
        }

        if (ready) Section("Try it") {
            var text by remember { mutableStateOf("") }
            Text("Type something with a few mistakes, then tap ✦ Fix above the keys.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("i has a apple and teh weather is nice") }, minLines = 3)
        }

        AiSection(prefs)
        WritingSection(prefs)
        PrivacySection(prefs)
        StatsSection(prefs)
        Text("Keyflow ${BuildConfigShim.version(ctx)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp, bottom = 24.dp))
    }
}

private object BuildConfigShim {
    fun version(ctx: Context): String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(title.uppercase(), fontSize = 12.sp, letterSpacing = 0.8.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@Composable
private fun Step(n: Int, label: String, done: Boolean, enabledAction: Boolean = true, action: (() -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(26.dp).clip(CircleShape).background(if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) { Text(if (done) "✓" else "$n", color = if (done) Color.White else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp) }
        Spacer(Modifier.width(12.dp))
        Text(label, Modifier.weight(1f), fontSize = 15.sp)
        if (action != null && !done) FilledTonalButton(onClick = action, enabled = enabledAction) { Text("Open") }
    }
}

@Composable
private fun ApiKeyField(prefs: Prefs, hasKey: Boolean, onChange: (Boolean) -> Unit) {
    var input by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val hint = prefs.apiKey?.takeLast(4)
    Text(
        if (hasKey) "Key saved, ending in $hint. It's encrypted with a key that never leaves this phone's secure hardware."
        else "Create one at console.anthropic.com › API keys and paste it here.",
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp,
    )
    OutlinedTextField(
        input, { input = it }, Modifier.fillMaxWidth(), singleLine = true,
        placeholder = { Text(if (hasKey) "Paste a new key to replace it" else "sk-ant-…") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.clip(RoundedCornerShape(12.dp)).background(Gradient).clickable(enabled = input.isNotBlank()) {
            prefs.apiKey = input; input = ""; onChange(true); status = "Saved"
        }.padding(horizontal = 18.dp, vertical = 10.dp)) { Text("Save key", color = Color.White, fontWeight = FontWeight.SemiBold) }
        OutlinedButton(enabled = hasKey && !testing, onClick = {
            testing = true; status = "Testing…"
            scope.launch {
                status = withContext(Dispatchers.IO) {
                    runCatching {
                        val c = ClaudeClient(prefs.apiKey.orEmpty(), prefs.model, PromptBuilder(PromptConfig.fromResources()))
                        val t0 = System.currentTimeMillis()
                        val out = c.transform(TransformRequest(Mode.FIX, "this are a quick test of keyflow", language = "English"))
                        "Works: “${out.trim()}” (${System.currentTimeMillis() - t0} ms)"
                    }.getOrElse { it.message ?: "Failed" }
                }
                testing = false
            }
        }) { Text("Test") }
        if (hasKey) TextButton(onClick = { prefs.apiKey = null; onChange(false); status = "Removed" }) { Text("Remove") }
    }
    status?.let { Text(it, fontSize = 13.sp, color = if (it.startsWith("Works") || it == "Saved") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun Choice(label: String, desc: String?, options: List<Pair<String, String>>, value: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = true }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp)
            desc?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Box {
            Text((options.firstOrNull { it.first == value }?.second ?: value) + "  ▾", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
            DropdownMenu(open, { open = false }) {
                options.forEach { (id, l) -> DropdownMenuItem(text = { Text(l) }, onClick = { onPick(id); open = false }) }
            }
        }
    }
}

@Composable
private fun Toggle(label: String, desc: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp)
            Text(desc, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onChange)
    }
}

@Composable
private fun AiSection(prefs: Prefs) = Section("AI") {
    var model by remember { mutableStateOf(prefs.model) }
    Choice("Model", "Opus gives the best rewrites; Haiku is quickest and cheapest.", ClaudeClient.MODELS, model) { prefs.model = it; model = it }
    var spark by remember { mutableStateOf(prefs.sparkMode) }
    Choice("✦ button", null, listOf("fix" to "Fix grammar", "improve" to "Improve"), spark) { prefs.sparkMode = it; spark = it }
}

@Composable
private fun WritingSection(prefs: Prefs) = Section("Writing") {
    var style by remember { mutableStateOf(prefs.defaultStyle) }
    Choice("Default style", "“Adapt” is casual in chats and professional in email.",
        listOf("auto" to "Adapt to the app", "professional" to "Professional", "casual" to "Casual", "academic" to "Academic"), style) { prefs.defaultStyle = it; style = it }
    var target by remember { mutableStateOf(prefs.translateTarget) }
    Choice("Translate to", null, Prefs.LANGUAGES.map { it to it }, target) { prefs.translateTarget = it; target = it }
    var pref by remember { mutableStateOf(prefs.preferredLanguage) }
    Choice("Preferred language", "Detection is automatic; this is only a fallback.", Prefs.LANGUAGES.map { it to it }, pref) { prefs.preferredLanguage = it; pref = it }
    WordList("Personal dictionary", "Words Keyflow never changes, like names and brands.", prefs.dictionary, "Add a word") { prefs.dictionary = it }
}

@Composable
private fun PrivacySection(prefs: Prefs) = Section("Privacy") {
    var ctxShare by remember { mutableStateOf(prefs.shareAppContext) }
    Toggle("Adapt to the app", "Tells Claude the kind of app (email, chat…) so the tone fits. Only the category is sent.", ctxShare) { prefs.shareAppContext = it; ctxShare = it }
    var stats by remember { mutableStateOf(prefs.collectStats) }
    Toggle("Usage statistics", "Counts only, never text. Stays on this phone.", stats) { prefs.collectStats = it; stats = it }
    var haptics by remember { mutableStateOf(prefs.haptics) }
    Toggle("Vibrate on keypress", "", haptics) { prefs.haptics = it; haptics = it }
    WordList("Apps where AI is off", "Android package names, e.g. com.mybank.app. Password managers are off by default.", prefs.excludedApps, "Add a package name") { prefs.excludedApps = it }
    Text(
        "• Keyflow never stores what you type. Text is read only when you tap an AI action, and only from the field you're in.\n" +
            "• AI is always off in password fields and incognito fields.\n" +
            "• The text, the action and the detected language go to Anthropic's API over encrypted HTTPS. Keyflow keeps none of it.",
        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun StatsSection(prefs: Prefs) = Section("Statistics") {
    var tick by remember { mutableIntStateOf(0) }
    key(tick) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Stat("Replacements", prefs.replacements, Modifier.weight(1f))
            Stat("Words improved", prefs.wordsImproved, Modifier.weight(1f))
            Stat("AI actions", Mode.entries.sumOf { prefs.runs(it.id) }, Modifier.weight(1f))
        }
    }
    TextButton(onClick = { prefs.resetStats(); tick++ }) { Text("Reset statistics") }
}

@Composable
private fun Stat(label: String, value: Long, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp)) {
        Text("%,d".format(value), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordList(label: String, desc: String, initial: List<String>, placeholder: String, onChange: (List<String>) -> Unit) {
    var items by remember { mutableStateOf(initial) }
    var input by remember { mutableStateOf("") }
    Text(label, fontSize = 15.sp)
    Text(desc, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { w ->
            InputChip(selected = false, onClick = { items = items - w; onChange(items) }, label = { Text(w) }, trailingIcon = { Text("✕", fontSize = 12.sp) })
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(input, { input = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text(placeholder) })
        Spacer(Modifier.width(8.dp))
        FilledTonalButton(enabled = input.isNotBlank(), onClick = {
            val v = input.trim()
            if (items.none { it.equals(v, true) }) { items = items + v; onChange(items) }
            input = ""
        }) { Text("Add") }
    }
}
