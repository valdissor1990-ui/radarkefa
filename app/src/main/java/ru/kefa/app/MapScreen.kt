package ru.kefa.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngQuad
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.ImageSource
import ru.kefa.core.Config
import ru.kefa.core.Sectors

private const val BASEMAP = "kefa-basemap"
private const val SRC = "kefa-sectors"
private const val FILL = "kefa-fill"
private const val OUTLINE = "kefa-outline"
private const val OWN = "kefa-own"
private const val LABELS = "kefa-labels"
private const val ME = "kefa-me"
private const val DRIVERS = "kefa-drivers"
private const val EMPTY_STYLE =
    """{"version":8,"glyphs":"asset://map/fonts/{fontstack}/{range}.pbf","sources":{},"layers":[{"id":"bg","type":"background","paint":{"background-color":"#101214"}}]}"""

@Composable
fun MapScreen(
    snapshot: Snapshot?,
    tariff: String,
    ownSector: String?,
    myLoc: Pair<Double, Double>?,
    onTariff: (String) -> Unit,
    localReadings: Map<String, Reading> = emptyMap(),
    drivers: List<DriverPin> = emptyList(),
) {
    val ctx = LocalContext.current
    val now = System.currentTimeMillis()
    val values: Map<String, SectorValue> = remember(snapshot, tariff, now / 30_000, ownSector, localReadings) {
        val at = System.currentTimeMillis()
        val m = HashMap<String, SectorValue>()
        snapshot?.sectors.orEmpty()
            .filter { it.tariff == tariff }
            .forEach { s -> SectorMerge.value(s, at)?.let { m[s.id] = it } }
        // Свой свежий замер важнее серверного: social появится только после refresh.
        val lr = localReadings[tariff]
        if (ownSector != null && lr != null && at - lr.atMs <= Config.REPORT_TTL_MS) {
            val cur = m[ownSector]
            val localAge = (at - lr.atMs).coerceAtLeast(0L)
            if (cur == null || cur.ageSec * 1000L > localAge) {
                m[ownSector] = SectorValue(
                    kef = lr.kef,
                    rub = lr.extraRub,
                    lowRub = null,
                    highRub = lr.extraRub,
                    note = "своя учётка",
                    ageSec = localAge / 1000L,
                )
            }
        }
        m
    }
    var selected by remember { mutableStateOf<String?>(null) }
    var styleReady by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var centered by remember { mutableStateOf(false) }
    // На старых GPU MapLibre может не подняться: показываем список секторов без карты.
    val mapView = remember { runCatching { MapView(ctx).apply { onCreate(null) } }.getOrNull() }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        val mv = mapView ?: return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mv.onStart()
                Lifecycle.Event.ON_RESUME -> mv.onResume()
                Lifecycle.Event.ON_PAUSE -> mv.onPause()
                Lifecycle.Event.ON_STOP -> mv.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        mv.onStart()
        mv.onResume()
        onDispose {
            lifecycle.removeObserver(observer)
            mv.onPause()
            mv.onStop()
            mv.onDestroy()
        }
    }

    LaunchedEffect(mapView) {
        val mv = mapView ?: return@LaunchedEffect
        runCatching {
            mv.getMapAsync { map ->
                mapRef = map
                map.cameraPosition = CameraPosition.Builder()
                    .target(LatLng(57.05, 41.35))
                    .zoom(8.3)
                    .build()
                map.uiSettings.isRotateGesturesEnabled = false
                map.uiSettings.isAttributionEnabled = true
                map.addOnCameraIdleListener {
                    val p = map.cameraPosition
                    Log.info("map", "camera z=${"%.2f".format(p.zoom)} ${p.target?.latitude},${p.target?.longitude}")
                }
                map.addOnMapClickListener { ll ->
                    selected = Sectors.of(ll.latitude, ll.longitude)?.id
                    true
                }
            }
        }.onFailure {
            Log.warn("map", "getMapAsync: ${it.message}")
            failed = true
        }
    }

    // Карта встроена в APK: область и город — локальные растры, сеть для подложки не нужна.
    LaunchedEffect(mapRef, attempt) {
        val map = mapRef ?: return@LaunchedEffect
        failed = false
        val oblast = withContext(Dispatchers.IO) {
            OBLAST.mapNotNull { q ->
                runCatching {
                    ctx.assets.open("map/${q.asset}.webp").use { BitmapFactory.decodeStream(it) }
                }.onFailure { Log.warn("map", "basemap ${q.asset}: ${it.message}") }
                    .getOrNull()?.let { q to it }
            }
        }
        val city = withContext(Dispatchers.IO) {
            runCatching { ctx.assets.open("map/ivanovo.webp").use { BitmapFactory.decodeStream(it) } }
                .onFailure { Log.warn("map", "basemap city: ${it.message}") }
                .getOrNull()
        }
        if (oblast.isEmpty() && city == null) {
            failed = true
            return@LaunchedEffect
        }
        try {
            map.setStyle(Style.Builder().fromJson(EMPTY_STYLE)) { style ->
                oblast.forEach { (q, bmp) ->
                    style.addSource(ImageSource(q.asset, q.quad, bmp))
                    style.addLayer(RasterLayer(q.asset, q.asset))
                }
                if (city != null) {
                    style.addSource(ImageSource(BASEMAP, BASEMAP_QUAD, city))
                    style.addLayer(RasterLayer(BASEMAP, BASEMAP))
                }
                installLayers(style, geoJson(values, ownSector, myLoc), driversJson(drivers))
                styleReady = true
                Log.info("map", "offline map ready oblast=${oblast.size} city=${city != null}")
            }
        } catch (e: Exception) {
            Log.warn("map", "setStyle: ${e.message}")
            failed = true
        }
    }

    LaunchedEffect(mapRef, attempt) {
        if (mapRef == null) return@LaunchedEffect
        delay(15_000)
        if (!styleReady) {
            Log.warn("map", "style not ready after 15s")
            failed = true
        }
    }

    // Свой сектор должен быть в кадре: центрируем карту на первом фиксе.
    LaunchedEffect(styleReady, myLoc) {
        val map = mapRef ?: return@LaunchedEffect
        val loc = myLoc ?: return@LaunchedEffect
        if (!styleReady || centered) return@LaunchedEffect
        centered = true
        Log.info("map", "center ${loc.first},${loc.second}")
        map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(loc.first, loc.second), 11.0), 800)
    }

    LaunchedEffect(styleReady, values, ownSector, myLoc, drivers) {
        if (!styleReady) return@LaunchedEffect
        val style = mapRef?.style ?: return@LaunchedEffect
        style.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(geoJson(values, ownSector, myLoc))
        style.getSourceAs<GeoJsonSource>(DRIVERS)?.setGeoJson(driversJson(drivers))
        Log.info("map", "render drivers=${drivers.size} sectors=${values.size} me=${myLoc != null}")
    }

    Box(Modifier.fillMaxSize()) {
        if (mapView != null) {
            AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "Карта недоступна на этом устройстве.\nСекторы — во вкладке «Сервер».",
                    fontSize = 13.sp,
                    color = Color(0xFFB8C0CC),
                )
            }
        }

        Box(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp)
                .background(Color(0xE6101214), RoundedCornerShape(24.dp)),
        ) {
            Row(
                Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Config.tariffs.forEach { t ->
                    FilterChip(
                        selected = tariff == t.id,
                        onClick = { onTariff(t.id) },
                        label = { Text(t.name) },
                    )
                }
            }
        }

        val outside = localReadings[tariff]
        if (ownSector == null && outside != null && now - outside.atMs <= Config.REPORT_TTL_MS) {
            Text(
                "Вы вне секторов" + (outside.extraRub?.let { " · $it ₽" } ?: ""),
                fontSize = 12.sp,
                color = Color(0xFFFFD54A),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 58.dp)
                    .background(Color(0xE6101214), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }

        if (!styleReady && mapView != null) {
            SectorGrid(values, ownSector, selected, onSelect = { selected = it })
            if (failed) {
                Column(
                    Modifier
                        .align(Alignment.Center)
                        .background(Color(0xE6101214), RoundedCornerShape(16.dp))
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Карта недоступна, показываем схему секторов", color = Color(0xFFB8C0CC))
                    TextButton(onClick = { failed = false; attempt++ }) { Text("Повторить") }
                }
            } else {
                Box(Modifier.fillMaxSize().background(Dark.background.copy(alpha = 0.75f)), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(color = Color(0xFFFFD54A))
                        Text("Загружаем карту…", color = Color(0xFFB8C0CC))
                    }
                }
            }
        }

        Text(
            "© Esri · OpenStreetMap",
            fontSize = 9.sp,
            color = Color(0x99FFFFFF),
            modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
        )

        val s = selected?.let { Sectors.byId(it) }
        val v = s?.let { values[it.id] }
        if (s != null) {
            SectorCard(
                name = s.name,
                v = v,
                isOwn = s.id == ownSector,
                history = remember(v?.rub, tariff, ownSector, now / 30_000) {
                    if (s.id == ownSector) History.tail(ctx, tariff) else emptyList()
                },
                onClose = { selected = null },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

// Углы встроенной подложки города: северо-запад, северо-восток, юго-восток, юго-запад.
// Края растра растворены в альфе, чтобы не было видно границы города и области.
private val BASEMAP_QUAD = LatLngQuad(
    LatLng(57.231503, 40.693359),
    LatLng(57.231503, 41.308594),
    LatLng(56.800878, 41.308594),
    LatLng(56.800878, 40.693359),
)

private data class RasterQuad(val asset: String, val quad: LatLngQuad)

private fun quad(north: Double, west: Double, south: Double, east: Double) = LatLngQuad(
    LatLng(north, west),
    LatLng(north, east),
    LatLng(south, east),
    LatLng(south, west),
)

// Ивановская область: 2 ряда × 3 колонки тайлов z11, встроены в APK (~85 КБ).
private val OBLAST = listOf(
    RasterQuad("oblast_0_0", quad(57.797944, 39.375000, 57.040730, 40.781250)),
    RasterQuad("oblast_0_1", quad(57.797944, 40.781250, 57.040730, 42.187500)),
    RasterQuad("oblast_0_2", quad(57.797944, 42.187500, 57.040730, 43.417969)),
    RasterQuad("oblast_1_0", quad(57.040730, 39.375000, 56.267761, 40.781250)),
    RasterQuad("oblast_1_1", quad(57.040730, 40.781250, 56.267761, 42.187500)),
    RasterQuad("oblast_1_2", quad(57.040730, 42.187500, 56.267761, 43.417969)),
)

private fun installLayers(style: Style, json: String, drivers: String) {
    style.addSource(GeoJsonSource(SRC, json))
    style.addSource(GeoJsonSource(DRIVERS, drivers))
    style.addLayer(
        FillLayer(FILL, SRC).withProperties(
            PropertyFactory.fillColor(Expression.get("color")),
            PropertyFactory.fillOpacity(0.45f),
        )
    )
    style.addLayer(
        LineLayer(OUTLINE, SRC).withProperties(
            PropertyFactory.lineColor(Expression.get("color")),
            PropertyFactory.lineWidth(1f),
        )
    )
    style.addLayer(
        LineLayer(OWN, SRC).withProperties(
            PropertyFactory.lineColor("#FFFFFF"),
            PropertyFactory.lineWidth(3.5f),
        ).withFilter(Expression.eq(Expression.get("own"), Expression.literal(true)))
    )
    style.addLayer(
        SymbolLayer(LABELS, SRC).withProperties(
            PropertyFactory.textField(Expression.get("label")),
            PropertyFactory.textSize(11f),
            PropertyFactory.textColor("#FFFFFF"),
            PropertyFactory.textHaloColor("#101214"),
            PropertyFactory.textHaloWidth(2f),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(true),
            PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
        )
    )
    style.addLayer(
        CircleLayer(DRIVERS, DRIVERS).withProperties(
            PropertyFactory.circleRadius(7f),
            PropertyFactory.circleColor("#FF5252"),
            PropertyFactory.circleStrokeColor("#101214"),
            PropertyFactory.circleStrokeWidth(2f),
        )
    )
    style.addLayer(
        CircleLayer(ME, SRC).withProperties(
            PropertyFactory.circleRadius(7f),
            PropertyFactory.circleColor("#FFD54A"),
            PropertyFactory.circleStrokeColor("#101214"),
            PropertyFactory.circleStrokeWidth(2f),
        ).withFilter(Expression.eq(Expression.get("id"), Expression.literal("me")))
    )
}

private fun geoJson(values: Map<String, SectorValue>, own: String?, loc: Pair<Double, Double>?): String {
    val features = JSONArray()
    for (s in Sectors.all) {
        val v = values[s.id]
        val ring = JSONArray()
            .put(JSONArray().put(s.lonMin).put(s.latMin))
            .put(JSONArray().put(s.lonMax).put(s.latMin))
            .put(JSONArray().put(s.lonMax).put(s.latMax))
            .put(JSONArray().put(s.lonMin).put(s.latMax))
            .put(JSONArray().put(s.lonMin).put(s.latMin))
        val props = JSONObject()
            .put("id", s.id)
            .put("kef", v?.kef ?: JSONObject.NULL)
            .put("color", kefColor(v?.kef))
            .put("label", label(v))
            .put("own", s.id == own)
        features.put(
            JSONObject()
                .put("type", "Feature")
                .put("properties", props)
                .put("geometry", JSONObject().put("type", "Polygon").put("coordinates", JSONArray().put(ring)))
        )
    }
    if (loc != null) {
        features.put(
            JSONObject()
                .put("type", "Feature")
                .put("properties", JSONObject().put("id", "me"))
                .put(
                    "geometry",
                    JSONObject().put("type", "Point")
                        .put("coordinates", JSONArray().put(loc.second).put(loc.first))
                )
        )
    }
    return JSONObject().put("type", "FeatureCollection").put("features", features).toString()
}

private fun driversJson(drivers: List<DriverPin>): String {
    val features = JSONArray()
    for (d in drivers) {
        features.put(
            JSONObject()
                .put("type", "Feature")
                .put("properties", JSONObject().put("id", d.id))
                .put(
                    "geometry",
                    JSONObject().put("type", "Point")
                        .put("coordinates", JSONArray().put(d.lon).put(d.lat))
                )
        )
    }
    return JSONObject().put("type", "FeatureCollection").put("features", features).toString()
}

private fun kefColor(k: Double?): String = when {
    k == null -> "#39414C"
    k < 1.2 -> "#7ED99A"
    k < 1.6 -> "#FFD54A"
    k < 2.2 -> "#FFA726"
    else -> "#FF5252"
}

private fun label(v: SectorValue?): String {
    if (v == null) return ""
    return when {
        v.lowRub != null && v.highRub != null && v.lowRub != v.highRub -> "${v.lowRub}–${v.highRub} ₽"
        v.rub != null -> "${v.rub} ₽"
        else -> ""
    }
}

private fun sectorColor(v: SectorValue?): Color = Color(android.graphics.Color.parseColor(kefColor(v?.kef)))

@Composable
private fun SectorGrid(
    values: Map<String, SectorValue>,
    own: String?,
    selected: String?,
    onSelect: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(top = 56.dp, bottom = 120.dp, start = 10.dp, end = 10.dp)) {
        for (row in 0 until Sectors.ROWS) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                for (col in 0 until Sectors.COLS) {
                    val s = Sectors.all[row * Sectors.COLS + col]
                    val v = values[s.id]
                    val color = sectorColor(v)
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(2.dp)
                            .background(color.copy(alpha = if (s.id == own) 0.9f else 0.45f), RoundedCornerShape(4.dp))
                            .clickable { onSelect(s.id) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            v?.rub?.let { "$it ₽" } ?: "—",
                            fontSize = 13.sp,
                            fontWeight = if (s.id == own || s.id == selected) FontWeight.Bold else FontWeight.Normal,
                            color = Color(0xFF101214),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Spark(values: List<Int>) {
    val max = values.max().coerceAtLeast(1)
    Canvas(Modifier.fillMaxWidth().height(40.dp).padding(top = 4.dp)) {
        val step = size.width / (values.size - 1).coerceAtLeast(1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = i * step
            val y = size.height - (v.toFloat() / max) * (size.height - 2f) - 1f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, Color(0xFF7ED99A), style = Stroke(width = 3f))
    }
}

@Composable
private fun SectorCard(
    name: String,
    v: SectorValue?,
    isOwn: Boolean,
    history: List<Int>,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier.fillMaxWidth().padding(12.dp),
        colors = CardDefaults.cardColors(containerColor = Dark.surface),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                if (isOwn) Text(" · ваш сектор", fontSize = 11.sp, color = Color(0xFF7ED99A))
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onClose) { Text("Закрыть") }
            }
            if (v == null) {
                Text("Нет данных: сектор ещё не измерен", fontSize = 12.sp, color = Color(0xFF8A93A0))
                return@Column
            }
            val rub = when {
                v.lowRub != null && v.highRub != null && v.lowRub != v.highRub -> "${v.lowRub}–${v.highRub} ₽"
                v.rub != null -> "${v.rub} ₽"
                else -> "—"
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(rub, fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFD54A))
                Spacer(Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    Text("${v.note} · ${v.ageSec} с назад", fontSize = 11.sp, color = Color(0xFFB8C0CC))
                }
            }
            if (history.size >= 2) {
                Text("Ваши замеры за час", fontSize = 11.sp, color = Color(0xFF8A93A0), modifier = Modifier.padding(top = 8.dp))
                Spark(history)
            }
        }
    }
}
