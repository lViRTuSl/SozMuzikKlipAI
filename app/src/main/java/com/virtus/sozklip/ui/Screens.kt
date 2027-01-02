package com.virtus.sozklip.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.virtus.sozklip.AppViewModel
import com.virtus.sozklip.Screen
import com.virtus.sozklip.data.*

/** Bir önceki adım; başlangıç ekranında null (uygulamadan çıkılır). */
private fun before(vm: AppViewModel): Screen? = when (vm.screen) {
    Screen.EXPORT -> Screen.SCENES
    Screen.SCENES -> Screen.STYLE
    Screen.STYLE -> Screen.HOME
    Screen.HOME -> if (vm.canResume) Screen.START else null
    Screen.START -> null
}

@Composable
fun App(vm: AppViewModel) {
    var settings by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf<Screen?>(null) }
    /** Tam ekran açılan sahne; dosya seçerken ekran yeniden kurulsa da açık kalır. */
    var viewing by rememberSaveable { mutableStateOf<Int?>(null) }
    // uzun iş sürerken ekran kapanmasın
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(vm.busy) { view.keepScreenOn = vm.busy; onDispose { view.keepScreenOn = false } }
    vm.goBack = { target -> if (vm.running) leave = target else vm.screen = target }
    val back = before(vm)
    Box(Modifier.fillMaxSize().background(BgGradient).systemBarsPadding().imePadding()) {
        // koyu arka planda yazılar siyah kalmasın
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            if (settings) SettingsScreen(vm) { settings = false; vm.quotaTick++ }
            else Column(Modifier.fillMaxSize()) {
                BackHandler(back != null) { back?.let { vm.goBack(it) } }
                Row(Modifier.padding(start = if (back != null) 6.dp else 18.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (back != null) IconButton({ vm.goBack(back) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Geri") }
                    Text("SözMüZiK KliP AI", Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Black, color = Accent, maxLines = 1)
                    IconButton({ settings = true }) { Icon(Icons.Outlined.Settings, "Ayarlar") }
                }
                if (vm.screen != Screen.START) StepBar(vm)
                AnimatedContent(vm.screen, Modifier.weight(1f), label = "adım", transitionSpec = {
                    val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                    (slideInHorizontally { it / 4 * dir } + fadeIn()) togetherWith (slideOutHorizontally { -it / 4 * dir } + fadeOut())
                }) { step ->
                    when (step) {
                        Screen.START -> StartScreen(vm) { settings = true }
                        Screen.HOME -> SongStep(vm) { settings = true }
                        Screen.STYLE -> StyleStep(vm) { settings = true }
                        Screen.SCENES -> ScenesStep(vm) { viewing = it }
                        Screen.EXPORT -> VideoStep(vm)
                    }
                }
            }
            if (!settings && vm.screen == Screen.SCENES) viewing?.let { SceneViewer(vm, it) { viewing = null } }
        }
    }
    leave?.let { target ->
        AlertDialog(onDismissRequest = { leave = null },
            title = { Text("İş sürüyor") },
            text = { Text("Durdurursan şu an üretilen sahne ya da video yarıda kalır. Hazır olan sahneler korunur.") },
            confirmButton = { TextButton({ vm.cancel(); vm.screen = target; leave = null }) { Text("Durdur") } },
            dismissButton = { TextButton({ leave = null }) { Text("Devam et") } })
    }
    vm.error?.let { msg ->
        AlertDialog(onDismissRequest = { vm.error = null }, confirmButton = { TextButton({ vm.error = null }) { Text("Tamam") } },
            dismissButton = { if ("Ayarlar" in msg && !settings) TextButton({ vm.error = null; settings = true }) { Text("Ayarları aç") } },
            title = { Text("Bir sorun var") }, text = { Text(msg, Modifier.verticalScroll(rememberScrollState())) })
    }
}

/** Üstteki dört adım: nerede olduğunu gösterir, açılabilen adıma dokununca oraya gider. */
@Composable
private fun StepBar(vm: AppViewModel) {
    val now = vm.screen.ordinal
    val hasSong = vm.songDurationMs > 0
    val steps = listOf(
        Triple(Screen.HOME, "Şarkı", true), Triple(Screen.STYLE, "Tarz", hasSong),
        Triple(Screen.SCENES, "Sahneler", vm.hasScenes), Triple(Screen.EXPORT, "Video", vm.hasScenes && vm.outputUri != null))
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        steps.forEach { (s, label, open) ->
            val current = s.ordinal == now
            Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(enabled = open && !current) { vm.goBack(s) }.padding(vertical = 6.dp, horizontal = 2.dp)) {
                Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(if (s.ordinal <= now) BrandGradient else SolidColor(CardHi)))
                Text(label, Modifier.padding(top = 5.dp), fontSize = 12.sp, maxLines = 1,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                    color = if (current) Color.White else if (open) Muted else Muted.copy(alpha = 0.45f))
            }
        }
    }
}

@Composable
private fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = Card), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun GradientButton(text: String, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(58.dp).clip(RoundedCornerShape(29.dp))
            .background(if (enabled) BrandGradient else SolidColor(Color(0xFF3A3144)))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Icon(it, null, tint = Color.White); Spacer(Modifier.width(8.dp)) }
            Text(text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Kaydırılan içerik + altta hep görünen tek ana düğme. */
@Composable
private fun StepPage(content: @Composable ColumnScope.() -> Unit, bottom: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = bottom)
    }
}

/** Servislerin tek satırlık durumu; dokununca Ayarlar açılır. */
@Composable
private fun AiLine(vm: AppViewModel, openSettings: () -> Unit) {
    val (text, warn) = remember(vm.quotaTick, vm.busy) { vm.aiStatus() }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (warn) Accent2.copy(alpha = 0.16f) else Color.Transparent)
        .clickable(onClick = openSettings).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (warn) Icons.Filled.Key else Icons.Filled.CheckCircle, null, Modifier.size(18.dp), tint = if (warn) Accent2 else Good)
        Spacer(Modifier.width(8.dp))
        Text(text, Modifier.weight(1f), fontSize = 13.sp, color = if (warn) Color.White else Muted)
        Icon(Icons.Filled.ChevronRight, null, Modifier.size(18.dp), tint = Muted)
    }
}

// ---------- başlangıç ----------

@Composable
private fun StartScreen(vm: AppViewModel, openSettings: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        UpdateCard(vm)
        Text("Bugün ne yapıyoruz?", fontSize = 26.sp, fontWeight = FontWeight.Black)
        Box(Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(28.dp)).background(CardHi).clickable(enabled = !vm.busy) { vm.resume() }) {
            vm.scenes.firstOrNull { it.imagePath != null }?.let {
                AsyncImage(it.imagePath, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))))
            Column(Modifier.align(Alignment.BottomStart).padding(18.dp)) {
                Text("Son projeye dön", fontWeight = FontWeight.Black, fontSize = 20.sp, color = Color.White)
                Text(if (vm.busy) vm.stage else "${vm.projectTitle.ifBlank { "Klip" }} · " + (if (vm.scenes.isEmpty() || vm.scenes.any { it.imagePath == null }) "yarım kaldı, sürdürebilirsin" else "${vm.scenes.size} sahne"), color = Color(0xFFE6DDF0), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(BrandGradient).clickable(enabled = !vm.busy) { vm.newClip() }.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Add, null, Modifier.size(30.dp), tint = Color.White); Spacer(Modifier.width(14.dp))
            Column {
                Text("Yeni klip", fontWeight = FontWeight.Black, fontSize = 20.sp, color = Color.White)
                Text("Şarkını seç, sözleri yapıştır", color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
            }
        }
        AiLine(vm, openSettings)
    }
}

// ---------- 1. şarkı ----------

@Composable
private fun SongStep(vm: AppViewModel, openSettings: () -> Unit) {
    val pickSong = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let(vm::pickSong) }
    val pickLyrics = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::loadLyricsFile) }
    val clip = LocalClipboardManager.current
    var rename by remember { mutableStateOf(false) }
    val ready = vm.songDurationMs > 0 && !vm.busy
    StepPage({
        UpdateCard(vm)
        if (vm.songName.isEmpty()) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Card)
                .border(2.dp, BrandGradient, RoundedCornerShape(28.dp)).clickable(enabled = !vm.busy) { pickSong.launch("audio/*") }.padding(vertical = 34.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (vm.busy) CircularProgressIndicator(Modifier.size(64.dp))
                else Box(Modifier.size(64.dp).clip(CircleShape).background(BrandGradient), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.MusicNote, null, Modifier.size(34.dp), tint = Color.White)
                }
                Spacer(Modifier.height(12.dp))
                Text(if (vm.busy) vm.stage else "Şarkını seç", fontWeight = FontWeight.Black, fontSize = 20.sp)
                Text("Telefonundaki MP3 dosyası", color = Muted, fontSize = 14.sp)
            }
        } else Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).clip(CircleShape).background(BrandGradient), contentAlignment = Alignment.Center) {
                    if (vm.busy) CircularProgressIndicator(Modifier.size(24.dp), color = Color.White, strokeWidth = 3.dp)
                    else Icon(Icons.Filled.MusicNote, null, tint = Color.White)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).clickable { rename = true }) {
                    Text(vm.songTitle.ifBlank { vm.songName }, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (vm.busy) vm.stage else "${Lyrics.fmt(vm.songDurationMs)} · adını düzelt", color = Muted, fontSize = 13.sp)
                }
                TextButton({ pickSong.launch("audio/*") }, enabled = !vm.busy) { Text("Değiştir") }
            }
        }
        Panel {
            val count = remember(vm.lyricsText) { Lyrics.parse(vm.lyricsText).size }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sözler", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                if (count > 0) Text("$count satır" + if (Lyrics.isLrc(vm.lyricsText)) " · zamanlı" else "", fontSize = 13.sp, color = Good)
            }
            OutlinedTextField(vm.lyricsText, { vm.lyricsText = it }, Modifier.fillMaxWidth().heightIn(min = 130.dp, max = 300.dp), shape = RoundedCornerShape(16.dp),
                placeholder = { Text("Şarkının sözlerini buraya yapıştır") })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ clip.getText()?.text?.takeIf { it.isNotBlank() }?.let { vm.lyricsText = it } }, Modifier.weight(1f)) {
                    Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Yapıştır", maxLines = 1)
                }
                OutlinedButton({ pickLyrics.launch(arrayOf("*/*")) }, Modifier.weight(1f)) {
                    Icon(Icons.Outlined.FileOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Dosyadan", maxLines = 1)
                }
            }
        }
        if (!vm.canResume) AiLine(vm, openSettings)
    }) {
        GradientButton(when { !ready -> "Önce şarkını seç"; vm.lyricsText.isBlank() -> "Sözsüz devam et"; else -> "Devam" }, enabled = ready) { vm.screen = Screen.STYLE }
    }
    if (rename) {
        var t by remember { mutableStateOf(vm.songTitle) }
        AlertDialog(onDismissRequest = { rename = false }, title = { Text("Şarkının adı") },
            text = { OutlinedTextField(t, { t = it }, singleLine = true, supportingText = { Text("Dosya adında ve paylaşım metninde kullanılır, videoda görünmez.") }) },
            confirmButton = { TextButton({ if (t.isNotBlank()) vm.songTitle = t.trim(); rename = false }) { Text("Kaydet") } },
            dismissButton = { TextButton({ rename = false }) { Text("Vazgeç") } })
    }
}

// ---------- 2. tarz ----------

@Composable
private fun StyleStep(vm: AppViewModel, openSettings: () -> Unit) {
    var wish by remember { mutableStateOf(vm.extraPrompt.isNotBlank()) }
    StepPage({
        Text("Klibin nasıl görünsün?", fontWeight = FontWeight.Black, fontSize = 20.sp)
        STYLES.indices.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { i ->
                    val sel = vm.styleIdx == i
                    Column(Modifier.weight(1f).clickable { vm.styleIdx = i }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp))
                            .border(if (sel) 3.dp else 0.dp, if (sel) BrandGradient else SolidColor(Color.Transparent), RoundedCornerShape(18.dp))) {
                            StyleArt(i, Modifier.fillMaxSize().padding(if (sel) 5.dp else 0.dp).clip(RoundedCornerShape(if (sel) 13.dp else 18.dp)))
                            if (sel) Icon(Icons.Filled.CheckCircle, "Seçili", Modifier.align(Alignment.TopEnd).padding(7.dp).size(20.dp).clip(CircleShape).background(Accent2), tint = Color.White)
                        }
                        Text(STYLES[i].label, Modifier.padding(top = 4.dp), fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 2,
                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal, color = if (sel) Color.White else Muted)
                    }
                }
            }
        }
        Text("Nerede paylaşacaksın?", fontWeight = FontWeight.Black, fontSize = 20.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Triple(Aspect.LANDSCAPE, false, "YouTube"), Triple(Aspect.PORTRAIT, false, "Reels, TikTok"), Triple(Aspect.LANDSCAPE, true, "İkisi birden"), Triple(Aspect.SQUARE, false, "Kare")).forEach { (a, two, name) ->
                val sel = vm.aspect == a && vm.both == two
                Column(Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).background(if (sel) Accent.copy(alpha = 0.22f) else Card)
                    .border(2.dp, if (sel) BrandGradient else SolidColor(Color.Transparent), RoundedCornerShape(18.dp))
                    .clickable { vm.aspect = a; vm.both = two }.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.height(42.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        (if (two) listOf(Aspect.LANDSCAPE, Aspect.PORTRAIT) else listOf(a)).forEach { f ->
                            val m = maxOf(f.w, f.h); val side = if (two) 32f else 40f
                            Box(Modifier.size((side * f.w / m).dp, (side * f.h / m).dp).border(2.dp, if (sel) Color.White else Muted, RoundedCornerShape(5.dp)))
                        }
                    }
                    Text(name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(if (two) "2 video" else a.label, fontSize = 12.sp, color = Muted)
                }
            }
        }
        if (vm.both) Text("Aynı görsellerden hem yatay hem dik video çıkar, ek görsel hakkı harcanmaz.", fontSize = 13.sp, color = Muted)
        CharacterPanel(vm)
        val hasLyrics = vm.lyricsText.isNotBlank()
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Karaoke", fontWeight = FontWeight.Bold)
                    Text(if (hasLyrics) "Sözler videoda şarkıyla birlikte dolar" else "Söz eklemedin, videoda yazı olmayacak", fontSize = 13.sp, color = Muted)
                }
                Switch(vm.karaoke && hasLyrics, { vm.karaoke = it }, enabled = hasLyrics)
            }
        }
        if (wish) OutlinedTextField(vm.extraPrompt, { vm.extraPrompt = it }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
            label = { Text("Özel isteğin") }, placeholder = { Text("Örn. yaylada horon oynayan insanlar, kırmızı elbiseli kadın") })
        else TextButton({ wish = true }) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text("Özel istek ekle") }
        AiLine(vm, openSettings)
    }) {
        val est = remember(vm.songDurationMs, vm.quotaTick, vm.busy) { vm.estimate() }
        val warn = when { vm.hasScenes -> "Şu anki sahnelerin yerine geçer"; vm.canResume -> "Son projenin sahnelerinin yerine geçer"; else -> null }
        listOfNotNull(est, warn).joinToString("\n").takeIf { it.isNotEmpty() }?.let {
            Text(it, Modifier.fillMaxWidth(), fontSize = 13.sp, color = Muted, textAlign = TextAlign.Center)
        }
        GradientButton(if (vm.hasScenes) "Klibi yeniden hazırla" else "Klibi hazırla", enabled = vm.songDurationMs > 0 && !vm.busy, icon = Icons.Filled.AutoAwesome) { vm.buildScenes() }
    }
}

/** Klibin karakteri: referans görsel verilir; verilmezse "aynı karakter" kutusu görünür. */
@Composable
private fun CharacterPanel(vm: AppViewModel) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> u?.let { vm.setReference(it) } }
    val ask = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val ref = vm.cast.refPath
    Panel {
        Text("Klibin karakteri", fontWeight = FontWeight.Bold)
        if (ref != null) Row(verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(java.io.File(ref), "Referans görsel", Modifier.size(72.dp).clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.Crop)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Sahnelerdeki karakter bu görsele benzeyecek", fontSize = 13.sp)
                Row {
                    TextButton(ask, enabled = !vm.busy, contentPadding = PaddingValues(end = 14.dp)) { Text("Değiştir") }
                    TextButton({ vm.clearReference() }, enabled = !vm.busy) { Text("Kaldır") }
                }
            }
        } else {
            FilledTonalButton(ask, Modifier.fillMaxWidth(), enabled = !vm.busy) {
                Icon(Icons.Outlined.AddPhotoAlternate, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("Referans görsel ver")
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = !vm.busy) { vm.keepSame(!vm.cast.same) }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(vm.cast.same, { vm.keepSame(it) }, enabled = !vm.busy)
                Column(Modifier.weight(1f)) {
                    Text("Tüm görsellerde aynı karakter olsun", fontSize = 14.sp)
                    Text("Önce karakter çizilir, sen onaylayınca sahneler ona göre hazırlanır", fontSize = 12.sp, color = Muted)
                }
            }
        }
        Text(if (ref != null) "Bu görsel çizim için Cloudflare'e gönderilir. Çizilen sahneleri denetleyen servisler de görür." else "Vereceğin görsel çizim için Cloudflare'e gönderilir.", fontSize = 12.sp, color = Muted)
    }
}

// ---------- 3. sahneler ----------

/** Çizilen karakter onaya sunulur; sahneler ondan sonra çizilir. */
@Composable
private fun CharacterStep(vm: AppViewModel) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> u?.let { vm.setReference(it, go = true) } }
    StepPage({
        Text("Klibin karakteri bu olsun mu?", fontWeight = FontWeight.Black, fontSize = 20.sp)
        Text("Onaylarsan bütün sahnelerde bu kişi görünür.", fontSize = 13.sp, color = Muted)
        vm.cast.drawnPath?.let {
            AsyncImage(java.io.File(it), "Çizilen karakter", Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(RoundedCornerShape(24.dp)), contentScale = ContentScale.Fit)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SheetAction("Yeniden çiz", Icons.Outlined.Refresh, true, Modifier.weight(1f)) { vm.redrawCharacter() }
            SheetAction("Görselimi ver", Icons.Outlined.AddPhotoAlternate, true, Modifier.weight(1f)) {
                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }
    }) {
        GradientButton("Bu karakterle devam et", icon = Icons.Filled.Check) { vm.approveCharacter() }
        TextButton({ vm.skipCharacter() }, Modifier.fillMaxWidth()) { Text("Aynı karakter olmasın, sürdür") }
    }
}

@Composable
private fun ScenesStep(vm: AppViewModel, open: (Int) -> Unit) {
    if (vm.askCharacter) { CharacterStep(vm); return }
    var info by remember { mutableStateOf(false) }
    val missing = vm.scenes.count { it.imagePath == null }
    val failed = vm.scenes.count { it.status == SceneStatus.FAILED && it.imagePath != null }
    val waiting = vm.scenes.count { !it.approved }
    // zamanlama ya da sahne yazımı bitmeden durdu: aynı düğme o adımdan sürdürür
    val unplanned = vm.scenes.isEmpty() || vm.scenes.all { it.prompt.isBlank() }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(when { vm.busy -> "Hazırlanıyor"; missing > 0 || unplanned -> "Yarım kaldı"; else -> "${vm.scenes.size} sahne hazır" },
                    Modifier.weight(1f), fontWeight = FontWeight.Black, fontSize = 20.sp)
                if (vm.engineInfo.isNotBlank()) IconButton({ info = true }, Modifier.size(32.dp)) { Icon(Icons.Outlined.Info, "Nasıl hazırlandı", tint = Muted) }
            }
            if (!vm.busy && missing == 0 && !unplanned) Text(
                if (waiting > 0) "Dokun, büyüt, beğenmediğini değiştir. Onaylamadıkların galeride görünmez."
                else "Hepsi onaylı · ${vm.folderLabel}", fontSize = 13.sp, color = Muted)
            vm.notice?.let { Text("ℹ $it", fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
        val portrait = vm.aspect.h > vm.aspect.w
        LazyVerticalGrid(GridCells.Fixed(if (portrait) 3 else 2), Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(vm.scenes, key = { it.id }) { s -> SceneTile(vm, s) { open(s.id) } }
        }
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (vm.busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(vm.stage, Modifier.weight(1f), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (vm.running) TextButton({ vm.goBack(Screen.SCENES) }) { Text("Durdur") }
                }
                LinearProgressIndicator({ vm.progress }, Modifier.fillMaxWidth().height(8.dp).clip(CircleShape))
            } else {
                if (failed > 0) TextButton({ vm.continueWork() }, Modifier.fillMaxWidth()) { Text("$failed sahne yenilenemedi, yeniden dene") }
                when {
                    unplanned -> GradientButton("Kaldığı yerden sürdür", icon = Icons.Filled.PlayArrow) { vm.continueWork() }
                    missing > 0 -> GradientButton("Eksik sahneleri tamamla ($missing)", icon = Icons.Filled.Refresh) { vm.continueWork() }
                    waiting > 0 -> GradientButton(if (waiting == vm.scenes.size) "Hepsini onayla" else "Kalanları onayla ($waiting)", icon = Icons.Filled.DoneAll) { vm.approveAll() }
                    else -> GradientButton("Videoyu oluştur", icon = Icons.Filled.Movie) { vm.render() }
                }
            }
        }
    }
    if (info) AlertDialog(onDismissRequest = { info = false }, title = { Text("Nasıl hazırlandı") },
        text = { Text(vm.engineInfo.split(" · ").joinToString("\n")) }, confirmButton = { TextButton({ info = false }) { Text("Tamam") } })
}

@Composable
internal fun SceneImage(vm: AppViewModel, s: Scene, modifier: Modifier) {
    Box(modifier.background(CardHi), contentAlignment = Alignment.Center) {
        if (s.imagePath != null) AsyncImage(s.imagePath, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        when {
            s.status == SceneStatus.WORKING && vm.busy -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            s.status == SceneStatus.FAILED -> Icon(Icons.Filled.ErrorOutline, "Olmadı", tint = Accent2)
            s.imagePath == null -> Icon(Icons.Outlined.Image, null, tint = Muted.copy(alpha = 0.4f))
        }
    }
}

internal fun lyricOf(s: Scene) = s.lyrics.ifEmpty { if (s.id == 0) "♪ giriş" else "♪ müzik" }

@Composable
private fun SceneTile(vm: AppViewModel, s: Scene, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().aspectRatio(vm.aspect.w / vm.aspect.h.toFloat()).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick)) {
        SceneImage(vm, s, Modifier.fillMaxSize())
        Text(lyricOf(s), Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9000000)))).padding(start = 8.dp, end = 8.dp, top = 16.dp, bottom = 6.dp),
            fontSize = 11.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (s.approved) Icon(Icons.Filled.CheckCircle, "Onaylı", Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp).clip(CircleShape).background(Color(0xFF0B0712)), tint = Good)
        else if (s.checked && s.error != null) Icon(Icons.Filled.Warning, "Kusurlu olabilir", Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp), tint = Color(0xFFFFC857))
    }
}

@Composable
internal fun SheetAction(text: String, icon: ImageVector, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tint = if (enabled) Color.White else Muted.copy(alpha = 0.4f)
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(CardHi).clickable(enabled = enabled, onClick = onClick).padding(vertical = 12.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = tint); Text(text, Modifier.padding(top = 4.dp), fontSize = 12.sp, color = tint, maxLines = 1)
    }
}

// ---------- 4. video ----------

@Composable
private fun VideoStep(vm: AppViewModel) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val uri = vm.outputUri
    if (uri == null || vm.running) {
        Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
            if (vm.busy) {
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator({ vm.progress }, Modifier.size(180.dp), strokeWidth = 12.dp)
                    Text("%${(vm.progress * 100).toInt()}", fontSize = 34.sp, fontWeight = FontWeight.Black)
                }
                Text(vm.stage, textAlign = TextAlign.Center)
                TextButton({ vm.goBack(Screen.SCENES) }) { Text("Durdur") }
            } else {
                Text("Video tamamlanmadı", fontWeight = FontWeight.Black, fontSize = 20.sp)
                GradientButton("Yeniden dene", icon = Icons.Filled.Refresh) { vm.render() }
            }
        }
        return
    }
    StepPage({
        val player = remember(uri) { ExoPlayer.Builder(ctx).build().apply { setMediaItem(MediaItem.fromUri(uri)); prepare() } }
        DisposableEffect(player) { onDispose { player.release() } }
        val kind = vm.outputs[vm.shown].first
        val ratio = kind.w / kind.h.toFloat()
        if (vm.outputs.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            vm.outputs.forEachIndexed { i, (a, _) ->
                FilterChip(vm.shown == i, { vm.shown = i }, { Text(if (a == Aspect.LANDSCAPE) "YouTube 16:9" else "Reels, TikTok 9:16") })
            }
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            AndroidView({ PlayerView(it) }, (if (ratio < 1) Modifier.height(440.dp).aspectRatio(ratio, true) else Modifier.fillMaxWidth().aspectRatio(ratio)).clip(RoundedCornerShape(20.dp)),
                update = { it.player = player })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.CheckCircle, null, tint = Good); Spacer(Modifier.width(8.dp)); Text(if (vm.outputs.size > 1) "İki videon da galeriye kaydedildi" else "Klibin galeriye kaydedildi")
        }
        vm.social?.let { s ->
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Paylaşım metni", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    TextButton({ clip.setText(AnnotatedString(s)) }) { Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Kopyala") }
                }
                Text(s, fontSize = 14.sp, color = Muted)
            }
        }
    }) {
        GradientButton(if (vm.outputs.size > 1) "Seçili videoyu paylaş" else "Paylaş", icon = Icons.Filled.Share) { vm.shareIntent()?.let(ctx::startActivity) }
        TextButton({ vm.newClip() }, Modifier.fillMaxWidth()) { Text("Yeni klip yap") }
    }
}
