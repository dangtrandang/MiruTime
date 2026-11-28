package dev.mirutime.feature.reader.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.mirutime.feature.reader.api.ReaderAudioAssetType
import dev.mirutime.feature.reader.api.ReaderAudioPort
import dev.mirutime.uikit.AppBottomSheet
import dev.mirutime.uikit.SettingsSwitchRow
import dev.mirutime.uikit.SheetSection

@Composable
fun ReaderAudioPanel(audio: ReaderAudioPort, onDismiss: () -> Unit) {
    val state by audio.state.collectAsState()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { audio.importAsset(it.toString(), ReaderAudioAssetType.Bgm) } }
    AppBottomSheet(title = "Âm thanh nền", description = "Import và chọn BGM/SFX local", onClose = onDismiss) {
        SheetSection(title = "Thư viện") {
            Button(onClick = { picker.launch(arrayOf("audio/*")) }) { Text("Import file âm thanh") }
            state.library.filter { it.type == ReaderAudioAssetType.Bgm }.forEach { asset ->
                SettingsSwitchRow(title = asset.title, checked = state.selectedBgmId == asset.id, onChange = { if (it) audio.selectBgm(asset.id) }, subtitle = "BGM local", horizontalPadding = 0.dp)
            }
        }
        SheetSection(title = "BGM") {
            SettingsSwitchRow(title = "Nhạc nền", checked = state.bgmEnabled, onChange = audio::setBgmEnabled, subtitle = "Tự phát theo Narrator khi đã chọn asset", horizontalPadding = 0.dp)
            Slider(state.bgmVolume, { audio.setBgmVolume(it) }, modifier = Modifier.fillMaxWidth())
        }
        SheetSection(title = "SFX") {
            SettingsSwitchRow(title = "Hiệu ứng", checked = state.sfxEnabled, onChange = audio::setSfxEnabled, subtitle = "Chỉ phát qua cue explicit", horizontalPadding = 0.dp)
            Slider(state.sfxVolume, { audio.setSfxVolume(it) }, modifier = Modifier.fillMaxWidth())
        }
    }
}
