package com.virtus.sozklip.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.virtus.sozklip.AppViewModel
import com.virtus.sozklip.data.Kind
import com.virtus.sozklip.data.Provider
import com.virtus.sozklip.data.Providers

/** Tam sayfa Ayarlar: önce ücretsiz dört servis, ötekiler kapalı bir bölümde, en altta sürüm. */
@Composable
fun SettingsScreen(vm: AppViewModel, onClose: () -> Unit) {
    val prefs = vm.prefs
    val (free, others) = remember { Providers.all.partition { it.id in FREE_ROLES } }
    var more by remember { mutableStateOf(others.any { prefs.on(it) }) }
    LaunchedEffect(Unit) { vm.checkQuotas() }
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Geri") }
            Text("Ayarlar", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 20.sp)
            IconButton({ vm.checkQuotas() }) { Icon(Icons.Filled.Refresh, "Kalan hakları yenile") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Ücretsiz servisler", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text("Gemini ve Cloudflare başlamak için yeter. Biri çalışmazsa uygulama sıradakine kendisi geçer.", fontSize = 13.sp, color = Muted)
            free.forEach { ProviderCard(vm, it) }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { more = !more }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Diğer servisler", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text("${others.size} servis, çoğu ücretli. Kullanmak zorunda değilsin.", fontSize = 13.sp, color = Muted)
                }
                Icon(if (more) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (more) "Kapat" else "Aç")
            }
            if (more) Kind.entries.forEach { kind ->
                Text(kind.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Accent)
                others.filter { it.kind == kind }.forEach { ProviderCard(vm, it) }
            }
            HorizontalDivider()
            UpdateRow(vm)
            Spacer(Modifier.height(20.dp))
        }
    }
}

/** Ücretsiz servislerin ne işe yaradığı, kullanıcının diliyle. */
private val FREE_ROLES = mapOf(
    "gemini" to "Şarkıyı dinler, sahneleri yazar, görselleri denetler",
    "groq" to "Karaoke zamanını kelime kelime bulur, sahne yazmada yedek",
    "cloudflare" to "Görselleri çizer, günde yaklaşık 90 görsel",
    "pollinations" to "Yedek çizer",
)

@Composable
private fun ProviderCard(vm: AppViewModel, pr: Provider) {
    val prefs = vm.prefs
    var on by remember { mutableStateOf(prefs.on(pr)) }
    var key by remember { mutableStateOf(prefs.key(pr)) }
    var extra by remember { mutableStateOf(prefs.extra(pr)) }
    var model by remember { mutableStateOf(prefs.model(pr)) }
    var open by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    val ready = on && (!pr.needsKey || key.isNotBlank()) && (pr.extraLabel == null || extra.isNotBlank())
    val usage = remember(vm.quotaTick, on, ready) { if (ready) usageText(vm, pr) else null }
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Card)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { open = !open }) {
                    Text(pr.name, fontWeight = FontWeight.SemiBold)
                    Text(FREE_ROLES[pr.id] ?: pr.price, fontSize = 12.sp, color = Muted)
                    Text(when { !on -> "Kapalı"; ready -> usage.orEmpty(); else -> "Anahtar gerekli, eklemek için dokun" },
                        fontSize = 12.sp, color = when { !on -> Muted; ready && !blocked(vm, pr) -> Good; else -> Accent2 })
                }
                Switch(on, { on = it; vm.toggle(pr, it); if (it && !ready) open = true })
            }
            if (open) {
                KeyHelp(pr.url, "Anahtar sayfasını aç", pr.steps)
                if (pr.keyFrom == null) {
                    SecretField(if (pr.needsKey) "API anahtarı" else "API anahtarı (isteğe bağlı)", prefs.key(pr), secret = true) { key = it; prefs.setKey(pr, it) }
                } else Text("Anahtarı ${Providers.byId(pr.keyFrom).name} alanından kullanır.", fontSize = 12.sp, color = Muted)
                pr.extraLabel?.let { l -> SecretField(l, prefs.extra(pr), secret = false) { extra = it; prefs.setExtra(pr, it) } }
                TextButton({ advanced = !advanced }, contentPadding = PaddingValues(0.dp)) { Text(if (advanced) "Gelişmişi gizle" else "Gelişmiş") }
                if (advanced) OutlinedTextField(model, { model = it; prefs.setModel(pr, it.ifBlank { pr.defModel }) }, label = { Text("Model") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** Servis şu an hiç iş yapamıyor mu? Geçici aksama engel sayılmaz; aynı anahtarın öteki modeli çalışıyorsa da iş sürer. */
private fun blocked(vm: AppViewModel, pr: Provider): Boolean {
    val p = vm.prefs
    fun bad(x: Provider) = p.exhausted(x) || p.trouble(x)?.lasting == true
    return bad(pr) && Providers.helpers.none { it.host == pr.id && it.kind == pr.kind && it.id != Providers.whisper.id && !bad(it) } || pr.id == "cloudflare" && p.exhausted(Providers.flux2) && p.trouble(Providers.flux2) == com.virtus.sozklip.ai.Trouble.DAY
}

/** Servisin durumu kullanıcının diliyle: hazır mı, ne kadar hakkı var, varsa sorunu ne. */
private fun usageText(vm: AppViewModel, pr: Provider): String {
    val prefs = vm.prefs
    val used = (Providers.helpers.filter { it.host == pr.id } + pr).sumOf { prefs.usedToday(it) }
    val problem = prefs.problem(pr) ?: if (pr.id == "cloudflare") prefs.problem(Providers.flux2) else null
    if (blocked(vm, pr)) return "Şu an kullanılamıyor · $problem"
    return listOfNotNull(
        "Hazır",
        if (prefs.exhausted(pr)) "ana modelin $problem, yedek modelle sürüyor" else problem?.let { "son deneme: $it" },
        if (pr.id == "groq" && prefs.exhausted(Providers.whisper)) "karaoke dinleme hakkı doldu, yedeği kullanılıyor" else null,
        prefs.remote(pr).takeIf { it.isNotBlank() && it != "anahtar geçerli" },
        if (pr.id == "cloudflare") "bugün ~${prefs.imagesLeft()} görsel kaldı" else "bugün $used istek",
    ).joinToString(" · ")
}

/** Anahtar alanı: Yapıştır, Göster/Gizle ve Kaydet düğmeleri; kaydedilince "Kaydedildi" görünür. */
@Composable
private fun SecretField(label: String, saved: String, secret: Boolean, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(saved) }
    var stored by remember { mutableStateOf(saved) }
    var show by remember { mutableStateOf(!secret) }
    val clip = LocalClipboardManager.current
    val dirty = text.trim() != stored
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(text, { text = it }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            supportingText = {
                Text(when { dirty -> "Kaydedilmedi"; stored.isNotBlank() -> "Kaydedildi ✓"; else -> "Boş" },
                    color = if (dirty) Accent2 else MaterialTheme.colorScheme.onSurfaceVariant)
            })
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ clip.getText()?.text?.trim()?.let { text = it } }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Yapıştır")
            }
            if (secret) OutlinedButton({ show = !show }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                Icon(if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp)); Text(if (show) "Gizle" else "Göster")
            }
            Button({ val v = text.trim(); onSave(v); stored = v; text = v }, enabled = dirty, contentPadding = PaddingValues(horizontal = 14.dp)) {
                Icon(Icons.Filled.Save, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Kaydet")
            }
        }
    }
}

@Composable
fun KeyHelp(url: String, label: String, steps: String) {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Column {
        OutlinedButton({ runCatching { uri.openUri(url) } }) { Text(label) }
        Text(steps, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
