package jp.nico2525.sukashimap.ui.editor

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.EditLocationAlt
import androidx.compose.material.icons.rounded.FlightLand
import androidx.compose.material.icons.rounded.FlightTakeoff
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Train
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import jp.nico2525.sukashimap.data.RailwayRepository
import jp.nico2525.sukashimap.model.Coord
import jp.nico2525.sukashimap.model.DateDisplay
import jp.nico2525.sukashimap.model.End
import jp.nico2525.sukashimap.model.Flight
import jp.nico2525.sukashimap.model.GeoCoordinate
import jp.nico2525.sukashimap.model.Journey
import jp.nico2525.sukashimap.model.Leg
import jp.nico2525.sukashimap.model.LocationDisplay
import jp.nico2525.sukashimap.model.Place
import jp.nico2525.sukashimap.model.Road
import jp.nico2525.sukashimap.model.Spot
import jp.nico2525.sukashimap.model.Train
import jp.nico2525.sukashimap.model.TransportInfo
import jp.nico2525.sukashimap.model.TransportMode
import jp.nico2525.sukashimap.model.mode
import jp.nico2525.sukashimap.model.summary
import jp.nico2525.sukashimap.ui.EditorState
import jp.nico2525.sukashimap.ui.SukashiViewModel
import jp.nico2525.sukashimap.ui.components.AppSheet
import jp.nico2525.sukashimap.ui.components.SectionCard
import jp.nico2525.sukashimap.ui.components.SegmentedRow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

fun modeIcon(mode: TransportMode): ImageVector = when (mode) {
    TransportMode.AIRPLANE -> Icons.Rounded.FlightTakeoff
    TransportMode.TRAIN -> Icons.Rounded.Train
    TransportMode.OTHER -> Icons.Rounded.DirectionsCar
    TransportMode.SPOT -> Icons.Rounded.Place
}

private val Place.airportLabel get() = if (code.isBlank()) "" else "$code · $name"

private enum class InfoDialog { DATE, TIME, COORDINATES }

private val LOCATION_PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

@Composable
fun InfoSheet(vm: SukashiViewModel, state: EditorState, history: List<Leg>, onDismiss: () -> Unit) {
    var draft by remember { mutableStateOf(state.info) }
    var seededPhoto by remember { mutableStateOf(state.info.photo) }
    // A location label geocoded after the sheet opened flows into the draft unless the user changed the photo.
    LaunchedEffect(state.info.photo) {
        if (draft.photo == seededPhoto) draft = draft.copy(photo = state.info.photo)
        seededPhoto = state.info.photo
    }
    var style by remember { mutableStateOf(state.style) }
    var search by remember { mutableStateOf<SearchSpec?>(null) }
    var dialog by remember { mutableStateOf<InfoDialog?>(null) }
    val searches = remember(vm) { Searches(vm) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    fun setCoordinate(coord: Coord) {
        draft = draft.withPhoto(coord, GeoCoordinate.format(coord.lat, coord.lon))
        scope.launch {
            val geo = vm.places.reverseGeocode(coord)
            if (draft.photo.coord == coord) draft = draft.withPhoto(coord, geo.label.ifBlank { draft.photo.name }, geo.countryCode)
        }
    }

    fun useDeviceLocation() {
        scope.launch { vm.lastKnownLocation()?.let(::setCoordinate) ?: vm.message("現在地を取得できませんでした。座標を手入力してください") }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) useDeviceLocation() else vm.message("現在地を使うには位置情報の権限が必要です")
    }
    val requestLocation = {
        val granted = LOCATION_PERMISSIONS.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        if (granted) useDeviceLocation() else permission.launch(LOCATION_PERMISSIONS)
    }

    AppSheet(
        "透かし情報",
        onDismiss,
        action = "適用" to {
            vm.updateStyle { style }
            vm.applyInfo(draft)
            onDismiss()
        },
    ) {
        SegmentedRow(TransportMode.entries, draft.mode, { draft = draft.copy(mode = it) }, { it.label }, ::modeIcon)
        HistoryChips(history.filter { it.mode == draft.mode }) { draft = draft.with(it) }
        LegSection(vm, draft, searches, onSearch = { search = it }, onChange = { draft = it })
        DateAndPlaceSection(draft, onChange = { draft = it }, onDialog = { dialog = it }, onSearch = { search = searches.photo }, onLocate = requestLocation)
        SectionCard("配置と地図") { PlacementControls(style) { style = it } }
    }

    search?.let { spec ->
        SearchSheet(spec, draft, onDismiss = { search = null }) {
            draft = it
            search = null
        }
    }
    dialog?.let { open ->
        InfoDialogs(open, draft, onClose = { dialog = null }, onDraft = { draft = it }, onCoordinate = ::setCoordinate)
    }
}

@Composable
private fun HistoryChips(recent: List<Leg>, onPick: (Leg) -> Unit) {
    if (recent.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        recent.forEach { leg ->
            AssistChip(
                onClick = { onPick(leg) },
                leadingIcon = { Icon(Icons.Rounded.History, null, Modifier.size(16.dp)) },
                label = { Text(leg.summary, maxLines = 1) },
            )
        }
    }
}

@Composable
private fun InfoDialogs(dialog: InfoDialog, draft: TransportInfo, onClose: () -> Unit, onDraft: (TransportInfo) -> Unit, onCoordinate: (Coord) -> Unit) {
    when (dialog) {
        InfoDialog.DATE -> DateDialog(draft.taken, onClose) {
            onDraft(draft.copy(taken = it))
            onClose()
        }
        InfoDialog.TIME -> TimeDialog(draft.taken, onClose) {
            onDraft(draft.copy(taken = it))
            onClose()
        }
        InfoDialog.COORDINATES -> CoordinateDialog(draft.photo.coord, onClose) {
            onClose()
            onCoordinate(it)
        }
    }
}

@Composable
private fun LegSection(vm: SukashiViewModel, draft: TransportInfo, searches: Searches, onSearch: (SearchSpec) -> Unit, onChange: (TransportInfo) -> Unit) {
    val leg = draft.leg
    val swap: (@Composable () -> Unit)? = (leg as? Journey)?.let { journey ->
        {
            IconButton(onClick = { onChange(draft.with(journey.withEnds(journey.to, journey.from))) }, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.Rounded.SwapVert, "出発・到着を入れ替え")
            }
        }
    }
    val title = when (leg) {
        is Flight -> "フライト情報"
        is Train -> "列車・路線情報"
        is Road -> "移動ルート情報"
        is Spot -> "スポットテキスト"
    }
    SectionCard(title, trailing = swap) {
        when (leg) {
            is Flight -> {
                PickerField(
                    "出発空港",
                    leg.from.airportLabel,
                    "空港を検索 (例: HND, KIX)",
                    Icons.Rounded.FlightTakeoff,
                    onClick = { onSearch(searches.airport(End.FROM)) },
                )
                PickerField("到着空港", leg.to.airportLabel, "空港を検索 (例: OKA, CTS)", Icons.Rounded.FlightLand, onClick = { onSearch(searches.airport(End.TO)) })
                PickerField(
                    "航空会社", "${leg.airline} · ${leg.airlineName}".trim(' ', '·'), "航空会社を選択 (任意)", Icons.Rounded.Search,
                    onClear = { onChange(draft.with(leg.copy(airline = "", airlineName = ""))) }.takeIf { leg.airline.isNotBlank() },
                    onClick = { onSearch(searches.airline) },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Field("便名", leg.number, { onChange(draft.with(leg.copy(number = it))) }, Modifier.weight(1f), "1731")
                    Field(
                        "機体記号 (任意)", leg.registration, { onChange(draft.with(leg.copy(registration = it.uppercase()))) }, Modifier.weight(1f), "JA812A",
                    )
                }
            }
            is Train -> TrainFields(vm, draft, leg, searches, onSearch, onChange)
            is Road -> {
                Field("移動手段・タイトル (任意)", leg.title, placeholder = "Road Trip / Ferry", onChange = { onChange(draft.with(leg.copy(title = it))) })
                PickerField("出発地", leg.from.name, "場所を検索", Icons.Rounded.Place, onClick = { onSearch(searches.place(End.FROM)) })
                PickerField("目的地", leg.to.name, "場所を検索", Icons.Rounded.Place, onClick = { onSearch(searches.place(End.TO)) })
            }
            is Spot -> listOf("1行目（メイン見出し）", "2行目（サブ見出し・任意）", "3行目（補足・任意）").forEachIndexed { i, label ->
                Field(label, leg.lines.getOrElse(i) { "" }, onChange = { text ->
                    onChange(draft.with(Spot(List(3) { if (it == i) text else leg.lines.getOrElse(it) { "" } })))
                })
            }
        }
    }
}

@Composable
private fun TrainFields(
    vm: SukashiViewModel,
    draft: TransportInfo,
    leg: Train,
    searches: Searches,
    onSearch: (SearchSpec) -> Unit,
    onChange: (TransportInfo) -> Unit,
) {
    var candidates by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(leg.from, leg.to, leg.line, leg.company) {
        candidates = vm.rail.route(leg.copy(via = emptyList())).candidates
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PickerField(
            "路線名", leg.line, "路線を検索（駅選択で自動判定も可）", Icons.Rounded.Train,
            onClear = { onChange(draft.with(leg.copy(line = "", company = ""))) }.takeIf { leg.line.isNotBlank() },
            onClick = { onSearch(searches.line) },
        )
        PickerField("出発駅", leg.from.name, "駅・都市名を検索", Icons.Rounded.Place, onClick = { onSearch(searches.station(End.FROM)) })
        PickerField("到着駅", leg.to.name, "駅・都市名を検索", Icons.Rounded.Place, onClick = { onSearch(searches.station(End.TO)) })
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Field("列車名 (任意)", leg.name, { onChange(draft.with(leg.copy(name = it))) }, Modifier.weight(1f), "はくたか 570")
            Field("車両型式 (任意)", leg.vehicle, { onChange(draft.with(leg.copy(vehicle = it))) }, Modifier.weight(1f), "E7系")
        }
        if (candidates.isNotEmpty()) {
            Text("経由路線", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = leg.via.isEmpty(), onClick = { onChange(draft.with(leg.copy(via = emptyList()))) }, label = { Text("自動（最短）") })
                candidates.forEach { key ->
                    val selected = key in leg.via
                    FilterChip(
                        selected = selected,
                        onClick = { onChange(draft.with(leg.copy(via = if (selected) leg.via - key else leg.via + key))) },
                        label = { Text(RailwayRepository.formatViaChipLabel(key)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DateAndPlaceSection(
    draft: TransportInfo,
    onChange: (TransportInfo) -> Unit,
    onDialog: (InfoDialog) -> Unit,
    onSearch: () -> Unit,
    onLocate: () -> Unit,
) {
    val photo = draft.photo
    SectionCard("日時・撮影地") {
        SegmentedRow(DateDisplay.entries, draft.dateDisplay, { onChange(draft.copy(dateDisplay = it)) }, { it.label })
        if (draft.dateDisplay != DateDisplay.NONE) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip({ onDialog(InfoDialog.DATE) }, draft.taken.format(DateTimeFormatter.ofPattern("yyyy/MM/dd")), Icons.Rounded.CalendarToday)
                if (draft.dateDisplay == DateDisplay.DATE_AND_TIME) {
                    Chip({ onDialog(InfoDialog.TIME) }, draft.taken.format(DateTimeFormatter.ofPattern("HH:mm")), Icons.Rounded.Schedule)
                }
            }
        }
        OutlinedCard(shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val coord = photo.coord
                LabeledValue(
                    "撮影地", photo.name.ifBlank { if (coord != null) "座標から設定" else "未設定" }, Icons.Rounded.Place,
                    detail = coord?.let { GeoCoordinate.format(it.lat, it.lon) } ?: "座標が未設定 — 検索・座標入力・現在地から設定できます",
                )
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip(onSearch, "場所を検索", Icons.Rounded.Search)
                    Chip({ onDialog(InfoDialog.COORDINATES) }, "座標入力", Icons.Rounded.EditLocationAlt)
                    Chip(onLocate, "現在地", Icons.Rounded.MyLocation)
                    if (coord != null || photo.name.isNotBlank()) Chip({ onChange(draft.withPhoto(null, "")) }, "クリア", Icons.Rounded.Clear)
                }
            }
        }
        Text("撮影地ラベルの表示", style = MaterialTheme.typography.bodyMediumEmphasized)
        SegmentedRow(LocationDisplay.entries, photo.display, { onChange(draft.copy(photo = photo.copy(display = it))) }, { it.label })
        if (photo.display == LocationDisplay.NAME) {
            Field("表示する地名", photo.name, placeholder = "Osaka, Japan", onChange = { onChange(draft.copy(photo = photo.copy(name = it))) })
        }
    }
}

@Composable
private fun Chip(onClick: () -> Unit, label: String, icon: ImageVector) =
    AssistChip(onClick = onClick, leadingIcon = { Icon(icon, null, Modifier.size(16.dp)) }, label = { Text(label) })

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier.fillMaxWidth(), placeholder: String = "") =
    OutlinedTextField(value, onChange, modifier, label = { Text(label) }, placeholder = { Text(placeholder) }, singleLine = true)

@Composable
private fun LabeledValue(label: String, value: String, icon: ImageVector, detail: String? = null, placeholder: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value,
                style = if (placeholder) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLargeEmphasized,
                color = if (placeholder) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 2) }
        }
    }
}

@Composable
private fun PickerField(label: String, value: String, placeholder: String, icon: ImageVector, onClick: () -> Unit, onClear: (() -> Unit)? = null) {
    OutlinedCard(onClick = onClick, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { LabeledValue(label, value.ifBlank { placeholder }, icon, placeholder = value.isBlank()) }
            onClear?.let { IconButton(
                onClick = it,
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.size(36.dp),
            ) { Icon(Icons.Rounded.Clear, "クリア", Modifier.size(18.dp)) } }
        }
    }
}

@Composable
private fun ConfirmDialog(title: String, onDismiss: () -> Unit, onConfirm: () -> Unit, content: @Composable () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = content,
    confirmButton = { TextButton(onClick = onConfirm, shapes = ButtonDefaults.shapes()) { Text("決定") } },
    dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text("キャンセル") } },
)

@Composable
private fun DateDialog(taken: LocalDateTime, onDismiss: () -> Unit, onPick: (LocalDateTime) -> Unit) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = taken.toLocalDate().atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                picker.selectedDateMillis?.let { onPick(LocalDateTime.of(
                    Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate(),
                    taken.toLocalTime(),
                )) } ?: onDismiss()
            }, shapes = ButtonDefaults.shapes()) { Text("決定") }
        },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text("キャンセル") } },
    ) { DatePicker(state = picker) }
}

@Composable
private fun TimeDialog(taken: LocalDateTime, onDismiss: () -> Unit, onPick: (LocalDateTime) -> Unit) {
    val picker = rememberTimePickerState(taken.hour, taken.minute, is24Hour = true)
    ConfirmDialog("時刻を選択", onDismiss, onConfirm = { onPick(taken.withHour(picker.hour).withMinute(picker.minute)) }) { TimePicker(picker) }
}

@Composable
private fun CoordinateDialog(initial: Coord?, onDismiss: () -> Unit, onPick: (Coord) -> Unit) {
    var lat by remember { mutableStateOf(initial?.let { "%.6f".format(java.util.Locale.US, it.lat) }.orEmpty()) }
    var lon by remember { mutableStateOf(initial?.let { "%.6f".format(java.util.Locale.US, it.lon) }.orEmpty()) }
    var error by remember { mutableStateOf(false) }
    ConfirmDialog("緯度・経度を入力", onDismiss, onConfirm = {
        val parsedLat = GeoCoordinate.parseLatitude(lat)
        val parsedLon = GeoCoordinate.parseLongitude(lon)
        if (parsedLat == null || parsedLon == null) error = true else onPick(Coord(parsedLon, parsedLat))
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("小数の度（例: 35.65858 / 139.74543）または度分秒で入力できます。", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(lat, { lat = it; error = false }, Modifier.fillMaxWidth(), label = { Text("緯度（-90〜90）") }, singleLine = true, isError = error)
            OutlinedTextField(lon, { lon = it; error = false }, Modifier.fillMaxWidth(), label = { Text("経度（-180〜180）") }, singleLine = true, isError = error)
            if (error) Text("緯度は -90〜90、経度は -180〜180 の範囲で入力してください", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}
