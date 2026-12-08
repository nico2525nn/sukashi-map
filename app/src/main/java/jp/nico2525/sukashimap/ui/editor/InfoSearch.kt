package jp.nico2525.sukashimap.ui.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import jp.nico2525.sukashimap.data.AirlinesCatalog
import jp.nico2525.sukashimap.data.PlaceCandidate
import jp.nico2525.sukashimap.model.End
import jp.nico2525.sukashimap.model.GeoCoordinate
import jp.nico2525.sukashimap.model.Place
import jp.nico2525.sukashimap.model.TransportInfo
import jp.nico2525.sukashimap.ui.SukashiViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A search result that knows how to apply itself to the draft. */
class Option(val key: String, val title: String, val subtitle: String, val apply: (TransportInfo) -> TransportInfo)

/** One picker: how to search, and (unless a coordinate is required) how to accept the typed text as-is. */
class SearchSpec(
    val title: String,
    val run: suspend (query: String, draft: TransportInfo) -> List<Option>,
    val freeText: (suspend (text: String, draft: TransportInfo) -> TransportInfo)? = null,
)

private fun endTitle(end: End, from: String, to: String) = if (end == End.FROM) from else to

private fun placeOption(p: PlaceCandidate, apply: (TransportInfo) -> TransportInfo) = Option(
    "${p.name}:${p.coord.lat}:${p.coord.lon}",
    p.name,
    listOf(p.subtitle, GeoCoordinate.format(p.coord.lat, p.coord.lon)).filter { it.isNotBlank() }.joinToString(" · "),
    apply,
)

private fun named(end: End) = { text: String, info: TransportInfo -> info.withEnd(end, Place(name = text)) }

class Searches(private val vm: SukashiViewModel) {
    fun airport(end: End) = SearchSpec(
        endTitle(end, "出発空港を検索", "到着空港を検索"),
        run = { q, _ ->
            vm.airports.search(q).map { a -> Option("${a.iata}-${a.icao}", "${a.code} — ${a.name}", "${a.city}, ${a.country}") { it.withEnd(end, a.place) } }
        },
        freeText = { text, info -> info.withEnd(end, vm.airports.findByCode(text)?.place ?: Place(code = text.uppercase())) },
    )

    /** Stations of the chosen line, plus geocoded places for trains outside the database. */
    fun station(end: End) = SearchSpec(
        endTitle(end, "出発駅を検索", "到着駅を検索"),
        run = { q, draft ->
            val stations = vm.rail.searchStations(q, draft.train.line, draft.train.company, draft.photo.coord).mapIndexed { n, s ->
                Option("${s.name}-${s.lineKey}-$n", s.name, "${s.company} · ${s.line}") { info ->
                    val moved = info.withEnd(end, s.place)
                    moved.copy(train = moved.train.copy(line = moved.train.line.ifBlank { s.line }, company = s.company))
                }
            }
            val places = if (q.isBlank()) emptyList() else vm.places.search(q, draft.photo.coord)
            stations + places.map { p -> placeOption(p) { it.withEnd(end, Place(p.name, "", p.coord)) } }
        },
        freeText = named(end),
    )

    fun place(end: End) = SearchSpec(
        endTitle(end, "出発地を検索", "目的地を検索"),
        run = { q, draft -> vm.places.search(q, draft.photo.coord).map { p -> placeOption(p) { it.withEnd(end, Place(p.name, "", p.coord)) } } },
        freeText = named(end),
    )

    val airline = SearchSpec(
        "航空会社を検索",
        run = { q, _ ->
            AirlinesCatalog.search(vm.airlines, q).map { a -> Option(a.code, a.label, "") { it.copy(flight = it.flight.copy(
                airline = a.code,
                airlineName = a.fullName,
            )) } }
        },
        freeText = { text, info -> info.copy(flight = info.flight.copy(airline = text.uppercase(), airlineName = "")) },
    )

    /** Picking another line clears stations that belonged to the previous one. */
    val line = SearchSpec(
        "路線を検索",
        run = { q, draft ->
            vm.rail.searchLines(q, draft.photo.coord).map { l ->
                Option("${l.company}::${l.line}", l.line, l.company) { info ->
                    val same = info.train.line == l.line && info.train.company == l.company
                    val train = info.train.copy(line = l.line, company = l.company)
                    info.copy(train = if (same) train else train.copy(from = Place(), to = Place(), via = emptyList()))
                }
            }
        },
        freeText = { text, info -> info.copy(train = info.train.copy(line = text, company = "")) },
    )

    val photo = SearchSpec(
        "撮影地を検索",
        run = { q, draft ->
            vm.places.search(q, draft.photo.coord).map { p ->
                val label = listOf(p.name, p.subtitle).filter { it.isNotBlank() }.distinct().joinToString(", ")
                placeOption(p) { it.withPhoto(p.coord, label, p.countryCode) }
            }
        },
    )
}

@Composable
fun SearchSheet(spec: SearchSpec, draft: TransportInfo, onDismiss: () -> Unit, onPick: (TransportInfo) -> Unit) {
    var query by remember { mutableStateOf("") }
    var options by remember { mutableStateOf(emptyList<Option>()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(query) {
        if (query.isNotEmpty()) delay(100)
        options = spec.run(query, draft)
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 380.dp, max = 560.dp).navigationBarsPadding().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(spec.title, style = MaterialTheme.typography.titleLargeEmphasized)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Clear, "クリア") }
                    }
                },
                placeholder = { Text("名前・コードで絞り込み") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            val freeText = spec.freeText
            if (freeText != null && query.isNotBlank()) {
                TextButton(
                    onClick = { scope.launch { onPick(freeText(query.trim(), draft)) } },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.align(Alignment.End),
                ) { Text("「${query.trim()}」を直接入力") }
            }
            LazyColumn(Modifier.weight(1f)) {
                items(options) { option ->
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        supportingContent = option.subtitle.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                        modifier = Modifier.clickable { onPick(option.apply(draft)) },
                    ) { Text(option.title, fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}
