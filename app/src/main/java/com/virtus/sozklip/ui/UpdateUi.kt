package com.virtus.sozklip.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.virtus.sozklip.AppViewModel
import com.virtus.sozklip.update.UpdateState

private tailrec fun Context.lifecycleOwner(): LifecycleOwner? =
    this as? LifecycleOwner ?: (this as? ContextWrapper)?.baseContext?.lifecycleOwner()

/** Ana ekranda, yalnız yeni sürüm inerken ya da kurulmaya hazırken görünür. */
@Composable
fun UpdateCard(vm: AppViewModel) {
    val up = vm.updater
    val ctx = LocalContext.current
    fun install() {
        val s = up.state as? UpdateState.Ready ?: return
        if (!s.file.exists()) { vm.checkUpdate(true); return }
        runCatching { ctx.startActivity(up.installIntent(s.file)) }.onFailure { vm.error = "Kurulum ekranı açılamadı: ${it.message}" }
    }
    // İzin sayfasından dönünce izin verildiyse kurulum kendiliğinden sürer.
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (up.canInstall()) install() }

    val ready = up.state as? UpdateState.Ready
    // Süren iş, yazılmış söz ya da açık bir seçici varken kurulum ekranı kendiliğinden açılmaz; kart bekler.
    LaunchedEffect(ready?.version, vm.busy) {
        if (ready != null && !vm.busy && vm.untouched() && up.canInstall() &&
            ctx.lifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true &&
            up.takeAutoPrompt(ready.version)) install()
    }

    val dl = up.state as? UpdateState.Downloading
    if (ready == null && dl == null) return
    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = Card), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.SystemUpdate, null, tint = Accent); Spacer(Modifier.width(8.dp))
                Text(if (ready != null) "Yeni sürüm hazır: ${ready.version}" else "Yeni sürüm iniyor: ${dl!!.version}",
                    Modifier.weight(1f), fontWeight = FontWeight.Bold)
                if (ready != null) Button({ if (up.canInstall()) install() else askPermission.launch(up.permissionIntent()) }, enabled = !vm.busy) { Text("Kur") }
            }
            if (dl != null) LinearProgressIndicator({ dl.percent / 100f }, Modifier.fillMaxWidth())
            else Text(when {
                vm.busy -> "Süren iş bitince kurabilirsin."
                !up.canInstall() -> "Bir kez izin gerekiyor: açılan sayfada “Bu kaynaktan izin ver”i aç ve geri dön."
                else -> "Projen ve anahtarların yerinde kalır."
            }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Ayarlar'ın altındaki sürüm satırı. */
@Composable
fun UpdateRow(vm: AppViewModel) {
    val s = vm.updater.state
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Sürüm ${vm.updater.current}", fontWeight = FontWeight.Bold)
            Text(when (s) {
                UpdateState.Idle -> "Yeni sürüm çıkınca kendiliğinden iner."
                UpdateState.Checking -> "Bakılıyor…"
                UpdateState.UpToDate -> "Uygulama güncel."
                is UpdateState.Downloading -> "${s.version} iniyor: %${s.percent}"
                is UpdateState.Ready -> "${s.version} hazır, ana ekrandan kurabilirsin."
                is UpdateState.Failed -> "Bakılamadı: ${s.message}"
            }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton({ vm.checkUpdate(true) }, enabled = s !is UpdateState.Checking && s !is UpdateState.Downloading) { Text("Denetle") }
    }
}
