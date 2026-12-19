package jp.nico2525.sukashimap.ui.settings

import android.os.Build
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import jp.nico2525.sukashimap.data.UserPrefs
import jp.nico2525.sukashimap.model.ExportFormat
import jp.nico2525.sukashimap.model.ThemeMode
import jp.nico2525.sukashimap.ui.SukashiViewModel
import jp.nico2525.sukashimap.ui.components.AppSheet
import jp.nico2525.sukashimap.ui.components.SectionCard
import jp.nico2525.sukashimap.ui.components.SegmentedRow
import jp.nico2525.sukashimap.ui.components.SwitchRow

private val ATTRIBUTIONS = listOf(
    "海岸線・行政区域・鉄道データ: 国土交通省 国土数値情報 (N03 / N02)",
    "湖沼データ: 国土地理院 地球地図日本",
    "世界地図・空港: Natural Earth / U.S. Census Bureau / OpenFlights",
    "道路経路・地名検索: © OpenStreetMap contributors / OSRM / Photon",
    "フォント: Barlow, JetBrains Mono, DM Sans, Outfit, Kaisei Tokumin (OFL 1.1), ARTEMIS INTER（同梱）",
)

@Composable
fun SettingsSheet(vm: SukashiViewModel, prefs: UserPrefs, onDismiss: () -> Unit) {
    val s = prefs.settings
    var credits by remember { mutableStateOf(false) }
    AppSheet("設定", onDismiss) {
        SectionCard("外観") {
            SegmentedRow(ThemeMode.entries, s.themeMode, { mode -> vm.updateSettings { it.copy(themeMode = mode) } }, { it.label })
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SwitchRow("ダイナミックカラー", s.dynamicColor, { on -> vm.updateSettings { it.copy(dynamicColor = on) } }, "壁紙の色に合わせて配色を自動調整")
            }
        }
        SectionCard("保存・位置情報") {
            Text("画像の保存形式", style = MaterialTheme.typography.bodyMediumEmphasized)
            SegmentedRow(ExportFormat.entries, s.exportFormat, { f -> vm.updateSettings { it.copy(exportFormat = f) } }, { it.label })
            SwitchRow("Ultra HDR / HDR 色域を保持", s.preserveHdr, { on -> vm.updateSettings { it.copy(preserveHdr = on) } }, "対応端末のHDR輝度マップを維持して書き出し")
            SwitchRow("カメラ撮影時の現在地補完", s.autoLocation, { on -> vm.updateSettings { it.copy(autoLocation = on) } }, "アプリ内カメラで撮影した場合に端末位置を付与")
            TextButton(onClick = vm::clearHistory, shapes = ButtonDefaults.shapes()) { Text("最近の入力履歴をクリア") }
        }
        TextButton(onClick = { credits = !credits }, shapes = ButtonDefaults.shapes()) {
            Text(if (credits) "地図データ・フォント出典を閉じる" else "地図データ・フォント出典を表示")
        }
        if (credits) SectionCard("出典") { ATTRIBUTIONS.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) } }
    }
}
