package com.virtus.sozklip.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.virtus.sozklip.AppViewModel
import com.virtus.sozklip.data.*
import kotlinx.coroutines.launch

private enum class Tools { MAIN, REPLACE, EDIT }

/** Tam ekran sahne: kaydırınca öteki sahne, iki parmakla ya da çift dokunuşla yakınlaştırma, tek dokunuşla yalnız görsel. */
@Composable
internal fun SceneViewer(vm: AppViewModel, startId: Int, onClose: () -> Unit) {
    if (vm.scenes.isEmpty()) { LaunchedEffect(Unit) { onClose() }; return }
    val pager = rememberPagerState(vm.scenes.indexOfFirst { it.id == startId }.coerceAtLeast(0)) { vm.scenes.size }
    val s = vm.scenes[pager.currentPage.coerceIn(0, vm.scenes.lastIndex)]
    var tools by remember(s.id) { mutableStateOf(Tools.MAIN) }
    var bare by remember { mutableStateOf(false) }
    var zoomed by remember(s.id) { mutableStateOf(false) }
    var text by remember(s.id, s.prompt) { mutableStateOf(s.prompt) }
    var pickFor by rememberSaveable { mutableStateOf(-1) }
    val scope = rememberCoroutineScope()
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { vm.setPhoto(pickFor, it) } }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.setPhoto(pickFor, it) } }
    val free = !vm.busy && !vm.running && s.prompt.isNotBlank()
    BackHandler { if (tools != Tools.MAIN) tools = Tools.MAIN else if (bare) bare = false else onClose() }

    Column(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { } }) {
        AnimatedVisibility(!bare) {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Sahne ${pager.currentPage + 1} / ${vm.scenes.size}", fontWeight = FontWeight.Bold)
                    Text("${Lyrics.fmt(s.startMs)}–${Lyrics.fmt(s.endMs)}" + if (s.source.isNotEmpty()) " · ${s.source}" else "",
                        fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClose) { Icon(Icons.Filled.Close, "Kapat") }
            }
        }
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = !zoomed && tools != Tools.EDIT, key = { vm.scenes.getOrNull(it)?.id ?: -1 }) { page ->
            val scene = vm.scenes.getOrNull(page) ?: return@HorizontalPager
            val path = scene.imagePath
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (path != null) ZoomImage(path, page == pager.currentPage, { zoomed = it }) { bare = !bare }
                if (path == null || scene.status == SceneStatus.WORKING) SceneImage(vm, scene.copy(imagePath = null), Modifier.size(96.dp).background(Color.Transparent))
            }
        }
        AnimatedVisibility(!bare) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 8.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (tools != Tools.EDIT) Text(lyricOf(s), fontSize = 14.sp, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val line = if (vm.busy) vm.stage else s.error
                if (!line.isNullOrBlank()) Text(line, fontSize = 12.sp, color = if (vm.busy) Muted else Accent2, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                when (tools) {
                    Tools.MAIN -> {
                        if (s.approved) Row(Modifier.height(58.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CheckCircle, null, tint = Good); Spacer(Modifier.width(8.dp)); Text("Onaylandı", fontWeight = FontWeight.Bold, color = Good)
                        } else GradientButton(if (vm.busy) "Hazırlanıyor…" else "Onayla", enabled = free && s.imagePath != null, icon = Icons.Filled.Check) {
                            vm.approve(s.id)
                            // sıradaki onaysız sahneye geç; kalmadıysa ızgaraya dön
                            val n = vm.scenes.size; val here = pager.currentPage
                            val next = (1 until n).map { (here + it) % n }.firstOrNull { !vm.scenes[it].approved }
                            if (next == null) onClose() else scope.launch { pager.animateScrollToPage(next) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SheetAction("Değiştir", Icons.Outlined.AddPhotoAlternate, free, Modifier.weight(1f)) { tools = Tools.REPLACE }
                            SheetAction("Yeniden çiz", Icons.Outlined.Refresh, free, Modifier.weight(1f)) { vm.regenerate(s.id) }
                            SheetAction("Tarif", Icons.Outlined.Edit, free, Modifier.weight(1f)) { tools = Tools.EDIT }
                            SheetAction("Sil", Icons.Outlined.Delete, free && vm.scenes.size > 1, Modifier.weight(1f)) { vm.deleteScene(s.id) }
                        }
                    }
                    Tools.REPLACE -> {
                        Text("Yerine hangi görsel gelsin?", fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SheetAction("Galeriden seç", Icons.Outlined.PhotoLibrary, free, Modifier.weight(1f)) {
                                pickFor = s.id; tools = Tools.MAIN; gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                            SheetAction("Dosyalardan seç", Icons.Outlined.Folder, free, Modifier.weight(1f)) { pickFor = s.id; tools = Tools.MAIN; files.launch(arrayOf("image/*")) }
                        }
                        TextButton({ tools = Tools.MAIN }) { Text("Vazgeç") }
                    }
                    Tools.EDIT -> {
                        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 110.dp, max = 200.dp), label = { Text("Sahnenin tarifi") }, shape = RoundedCornerShape(16.dp))
                        GradientButton("Bu tarifle çiz", enabled = free && text.isNotBlank(), icon = Icons.Filled.Brush) { vm.editPrompt(s.id, text.trim()); tools = Tools.MAIN }
                        TextButton({ tools = Tools.MAIN; text = s.prompt }) { Text("Vazgeç") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ZoomImage(path: String, active: Boolean, onZoomed: (Boolean) -> Unit, onTap: () -> Unit) {
    var scale by remember(path) { mutableFloatStateOf(1f) }
    var shift by remember(path) { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    fun move(to: Offset, k: Float) {
        val x = size.width * (k - 1) / 2; val y = size.height * (k - 1) / 2
        scale = k; shift = Offset(to.x.coerceIn(-x, x), to.y.coerceIn(-y, y))
    }
    LaunchedEffect(active, path) { if (!active) move(Offset.Zero, 1f) else onZoomed(false) }
    val state = rememberTransformableState { zoom, pan, _ ->
        val k = (scale * zoom).coerceIn(1f, 6f)
        move(shift * (k / scale) + pan, k); onZoomed(k > 1.01f)
    }
    val tap by rememberUpdatedState(onTap)
    AsyncImage(ImageRequest.Builder(LocalContext.current).data(java.io.File(path)).size(2560).build(), "Sahne görseli",
        Modifier.fillMaxSize().clipToBounds().onSizeChanged { size = it }
            .pointerInput(path) {
                detectTapGestures(onTap = { tap() }, onDoubleTap = { p ->
                    // dokunulan noktaya yaklaş, ikinci çift dokunuşta geri dön
                    if (scale > 1.01f) move(Offset.Zero, 1f) else move(Offset(size.width / 2f - p.x, size.height / 2f - p.y) * 1.5f, 2.5f)
                    onZoomed(scale > 1.01f)
                })
            }
            .transformable(state, canPan = { scale > 1.01f })
            .graphicsLayer { scaleX = scale; scaleY = scale; translationX = shift.x; translationY = shift.y },
        contentScale = ContentScale.Fit)
}
