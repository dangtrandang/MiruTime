package dev.mirutime.feature.reader.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mirutime.feature.reader.api.ReaderAudioPort
import dev.mirutime.uikit.AppBottomSheet
import dev.mirutime.uikit.SettingsSwitchRow
import dev.mirutime.uikit.SheetSection

@Composable
fun ReaderAudioPanel(audio: ReaderAudioPort, onDismiss: () -> Unit) {
    val state by audio.state.collectAsState()
    AppBottomSheet(title = "Âm thanh nền", description = "BGM và SFX khi Narrator đang đọc", onClose = onDismiss) {
        SheetSection(title = "BGM") {
            SettingsSwitchRow(
                title = "Nhạc nền",
                checked = state.bgmEnabled,
                onChange = audio::setBgmEnabled,
                subtitle = "Tự phát theo Narrator khi đã chọn asset",
                horizontalPadding = 0.dp,
            )
            Slider(state.bgmVolume, { audio.setBgmVolume(it) }, modifier = Modifier.fillMaxWidth())
        }
        SheetSection(title = "SFX") {
            SettingsSwitchRow(
                title = "Hiệu ứng",
                checked = state.sfxEnabled,
                onChange = audio::setSfxEnabled,
                subtitle = "Chỉ phát khi có cue explicit; không tự chạy theo Narrator",
                horizontalPadding = 0.dp,
            )
            Slider(state.sfxVolume, { audio.setSfxVolume(it) }, modifier = Modifier.fillMaxWidth())
        }
    }
}
