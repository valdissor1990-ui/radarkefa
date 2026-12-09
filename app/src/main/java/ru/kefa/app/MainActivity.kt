package ru.kefa.app

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import ru.kefa.core.Config
import ru.kefa.core.Yandex

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { KefaTheme { Root() } }
    }
}

private val Dark = darkColorScheme(
    primary = Color(0xFFFFD54A),
    onPrimary = Color(0xFF141414),
    background = Color(0xFF0E1116),
    surface = Color(0xFF171C24),
    surfaceVariant = Color(0xFF222A35),
)

@Composable
fun KefaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Dark, content = content)
}

fun rubText(v: Int?): String = v?.let { if (it > 0) "+$it ₽" else "0 ₽" } ?: "—"
private fun rateText(v: Double?): String = v?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
private fun rateLine(c: Cell): String =
    "${c.tariffName} · ${rateText(c.perKm)} ₽/км · ${rateText(c.perMin)} ₽/мин"
private fun statusNote(c: Cell): String = (when {
    c.baseDrift -> "ставка ниже базы"
    c.status == "ok" -> c.ageSec?.let { "обновлено $it с назад" } ?: "свежо"
    c.status == "stale" -> "устарело" + (c.ageSec?.let { " · $it с" } ?: "")
    c.status == "pending" -> "замер идёт"
    c.status == "not_offered" -> "тариф не отдаётся в точке"
    c.status == "bad_data" -> "битые данные"
    else -> "нет замера"
}) + srcNote(c)
private fun statusColor(c: Cell): Color =
    if (c.status == "ok" && !c.baseDrift) Color(0xFF7ED99A) else Color(0xFFFFB74D)
private fun pick(cells: List<Cell>): Cell? =
    cells.firstOrNull { it.tariff == "econom" } ?: cells.firstOrNull()

@Composable
private fun Root() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<Snapshot?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var tariff by remember { mutableStateOf(Store.tariff) }
    var manifest by remember { mutableStateOf<OtaManifest?>(null) }
    var updateMsg by remember { mutableStateOf<String?>(null) }
    var sessionMsg by remember { mutableStateOf<String?>(null) }
    var logLines by remember { mutableStateOf(Log.tail(300)) }
    var serverUrl by remember { mutableStateOf(Store.baseUrl) }
    var nearby by remember { mutableStateOf<Nearby?>(null) }
    var nearbyMsg by remember { mutableStateOf<String?>(null) }
    var locating by remember { mutableStateOf(false) }
    var nearbyTries by remember { mutableIntStateOf(0) }
    val badSignature = Security.signatureMatches(ctx) == false

    LaunchedEffect(Unit) {
        if (BuildConfig.DEBUG && !Store.localReady && Store.importDevFiles(ctx.filesDir)) {
            sessionMsg = "Импортированы cookie и userId из files/"
            Log.info("local", "импортированы cookie и userId из files/")
        }
    }

    suspend fun refresh() {
        loading = true
        error = null
        try {
            withContext(Dispatchers.IO) {
                val s = Sync.once()
                snapshot = s
                Log.info("ui", "snapshot cells=${s.cells.size} stale=${s.stale}")
            }
        } catch (e: Exception) {
            error = e.message
            Log.error("ui", "refresh failed", e)
        } finally {
            loading = false
        }
    }

    suspend fun loadNearby(fresh: Boolean = false) {
        locating = true
        nearbyMsg = null
        try {
            val loc = withContext(Dispatchers.IO) { Loc.current(ctx, fresh = fresh) }
            if (loc == null) {
                nearbyMsg = "Нет координат: включите геолокацию"
                return
            }
            Log.info("ui", "loc ok")
            val (n, fallback) = withContext(Dispatchers.IO) {
                try {
                    val raw = Api.nearby(loc.first, loc.second)
                    LocalHub.augment(raw, loc.first, loc.second) to false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Причина без координат и cookie: только код или класс ошибки.
                    Log.warn("ui", "nearby failed: ${(e as? ApiException)?.code ?: e::class.simpleName}")
                    // Диспетчер недоступен: личный замер всё равно показываем.
                    (LocalHub.localOnly(loc.first, loc.second, Config.RADIUS_KM) ?: throw e) to true
                }
            }
            if (fallback) nearbyMsg = "Диспетчер недоступен: только личный замер"
            nearby = n
            Log.info("ui", "nearby here=${n.here.size} ring=${n.ring.size} pending=${n.pending}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            nearbyMsg = e.message
            Log.error("ui", "nearby failed", e)
        } finally {
            locating = false
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scope.launch { nearbyTries = 0; loadNearby() }
        else nearbyMsg = "Без геолокации доступны только якоря"
    }
    fun locate() {
        if (!Loc.hasPermission(ctx)) permLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        else scope.launch { nearbyTries = 0; loadNearby(fresh = true) }
    }

    LaunchedEffect(Unit) {
        if (badSignature) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching { manifest = Api.latest() }.onFailure { Log.warn("ota", it.message ?: "check failed") }
        }
        refresh()
        if (Loc.hasPermission(ctx)) loadNearby()
    }

    LaunchedEffect(nearby?.pending) {
        if ((nearby?.pending ?: 0) > 0 && nearbyTries < 3 && !locating) {
            delay(11000)
            nearbyTries++
            loadNearby()
        }
    }

    if (badSignature) {
        Surface(Modifier.fillMaxSize(), color = Dark.background) {
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                Text("Подпись приложения не совпадает", color = Color(0xFFFF6B6B), fontSize = 20.sp)
                Text("Установите официальную сборку.", color = Color(0xFFB8C0CC))
            }
        }
        return
    }

    Scaffold(
        containerColor = Dark.background,
        topBar = {
            Column(Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 0.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Кэф", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFD54A))
                        val s = snapshot
                        Text(
                            when {
                                s == null -> "нет данных"
                                s.stoppedReason != null -> "остановлен: ${s.stoppedReason}"
                                s.degraded -> "деградация"
                                s.stale -> "данные устарели"
                                else -> "свежие · ${s.freshCount}/${s.totalCells}"
                            },
                            color = when {
                                s == null -> Color(0xFFB8C0CC)
                                s.stoppedReason != null || s.degraded -> Color(0xFFFF6B6B)
                                s.stale -> Color(0xFFFFB74D)
                                else -> Color(0xFF7ED99A)
                            },
                            fontSize = 13.sp,
                        )
                    }
                    TextButton(onClick = {
                        scope.launch {
                            refresh()
                            if (nearby != null) loadNearby(fresh = true)
                        }
                    }, enabled = !loading) {
                        Text(if (loading) "…" else "Обновить")
                    }
                }
                error?.let { Text(it, color = Color(0xFFFF6B6B), fontSize = 12.sp) }
                if (Updater.updateAvailable(manifest)) {
                    Card(Modifier.fillMaxWidth().padding(top = 8.dp), colors = CardDefaults.cardColors(containerColor = Dark.surfaceVariant)) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Доступно обновление", fontWeight = FontWeight.Bold, color = Color(0xFFFFD54A))
                            Text(manifest?.notes.orEmpty().ifBlank { "версия ${manifest?.versionName}" }, fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    val m = manifest ?: return@Button
                                    if (!Updater.canInstall(ctx)) {
                                        Updater.openInstallSettings(ctx)
                                        updateMsg = "Разрешите установку из этого приложения"
                                        return@Button
                                    }
                                    scope.launch {
                                        updateMsg = "Скачиваем…"
                                        runCatching {
                                            withContext(Dispatchers.IO) { Updater.download(ctx, m) }
                                        }.onSuccess {
                                            updateMsg = null
                                            Updater.install(ctx, it)
                                        }.onFailure {
                                            updateMsg = "Ошибка: ${it.message}"
                                            Log.error("ota", "download failed", it)
                                        }
                                    }
                                }) { Text("Установить") }
                                TextButton(onClick = { updateMsg = null }) { Text("Позже") }
                            }
                            updateMsg?.let { Text(it, fontSize = 12.sp, color = Color(0xFFFFB74D)) }
                        }
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = Dark.surface) {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Text("₽") }, label = { Text("Кэфы") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1; logLines = Log.tail(300) }, icon = { Text("≡") }, label = { Text("Логи") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Text("⚙") }, label = { Text("Настройки") })
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                0 -> Rates(snapshot, tariff, nearby, nearbyMsg, locating, onLocate = { locate() }) { t ->
                    tariff = t
                    Store.tariff = t
                }
                1 -> Logs(logLines, onRefresh = { logLines = Log.tail(300) }, onSend = {
                    scope.launch {
                        val n = runCatching { withContext(Dispatchers.IO) { Api.sendLogs(logLines) } }
                        updateMsg = n.fold({ "Отправлено строк: $it" }, { "Ошибка: ${it.message}" })
                        logLines = Log.tail(300)
                    }
                }, message = updateMsg)
                else -> Settings(
                    serverUrl = serverUrl,
                    onServerUrl = { serverUrl = it },
                    onSave = {
                        Store.baseUrl = serverUrl
                        Store.resetDevice()
                        scope.launch { refresh() }
                    },
                    onCheckUpdate = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                runCatching { manifest = Api.latest() }
                            }
                            updateMsg = when {
                                Updater.updateAvailable(manifest) -> "Доступна версия ${manifest?.versionName}"
                                else -> "Обновлений нет"
                            }
                        }
                    },
                    onReset = { Store.resetDevice(); scope.launch { refresh() } },
                    onCheckSession = { cookie, uid ->
                        Log.info("local", "check: cookie=${cookie.length}, uid=${uid.length}")
                        if (cookie.isBlank() || uid.isBlank()) {
                            sessionMsg = "Заполни cookie и userId"
                        } else scope.launch {
                            sessionMsg = "Проверяю сессию…"
                            sessionMsg = withContext(Dispatchers.IO) {
                                runCatching {
                                    val n = Yandex.routestats(cookie, uid, Config.zones[0].lat, Config.zones[0].lon).size
                                    "Сессия жива, тарифов: $n"
                                }.getOrElse {
                                    Log.warn("local", "session check: ${it.message}")
                                    "Ошибка: ${it.message}"
                                }
                            }
                        }
                    },
                    message = updateMsg,
                    sessionMsg = sessionMsg,
                )
            }
        }
    }
}

@Composable
private fun Rates(
    snapshot: Snapshot?,
    tariff: String,
    nearby: Nearby?,
    nearbyMsg: String?,
    locating: Boolean,
    onLocate: () -> Unit,
    onTariff: (String) -> Unit,
) {
    val cells = snapshot?.forTariff(tariff).orEmpty()
    val tariffs = snapshot?.cells?.map { it.tariff to it.tariffName }?.distinct()?.sortedBy { it.first }.orEmpty()
    Column(Modifier.fillMaxSize()) {
        if (tariffs.size > 1) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = tariff.isBlank(), onClick = { onTariff("") }, label = { Text("Все") })
                tariffs.forEach { (id, name) ->
                    FilterChip(selected = tariff == id, onClick = { onTariff(id) }, label = { Text(name) })
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { NearbySection(nearby, tariff, locating, nearbyMsg, onLocate) }
            item {
                Text(
                    "Обзор по якорям",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (cells.isEmpty()) {
                item {
                    Text(
                        "Нет данных. Нажмите «Обновить».",
                        color = Color(0xFFB8C0CC),
                        modifier = Modifier.padding(8.dp),
                    )
                }
            } else {
                items(cells, key = { it.cellId }) { c -> CellCard(c) }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun NearbySection(
    n: Nearby?,
    tariff: String,
    locating: Boolean,
    msg: String?,
    onLocate: () -> Unit,
) {
    val here = pick(n?.cellsFor(tariff).orEmpty())
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Рядом", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onLocate, enabled = !locating) {
                Text(if (locating) "Ищем…" else "Я здесь")
            }
        }
        msg?.let { Text(it, fontSize = 12.sp, color = Color(0xFFFFB74D)) }
        if (here == null || (n != null && here.status == "no_data")) {
            Text(
                n?.let { "В точке пока нет данных — замер идёт." }
                    ?: "Нажмите «Я здесь», чтобы измерить кэф в вашей точке.",
                fontSize = 12.sp,
                color = Color(0xFFB8C0CC),
                modifier = Modifier.padding(vertical = 4.dp),
            )
        } else {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Dark.surfaceVariant)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Здесь", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(rateLine(here), fontSize = 11.sp, color = Color(0xFFB8C0CC))
                        Text(statusNote(here), fontSize = 11.sp, color = statusColor(here))
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            rubCell(here),
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (here.extraRub == null) Color(0xFF6B7480) else Color(0xFFFFD54A),
                        )
                        Text("к заказу", fontSize = 10.sp, color = Color(0xFF8A93A0))
                    }
                }
            }
        }
        if (n != null) {
            Text(
                "В радиусе ${n.radiusKm} км",
                fontSize = 13.sp,
                color = Color(0xFF8A93A0),
                modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
            )
            n.ring.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { s -> SectorCard(s, n.sectorFor(tariff, s), Modifier.weight(1f)) }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
            }
            if (n.pending > 0) {
                Text("Дозамеряется точек: ${n.pending}", fontSize = 11.sp, color = Color(0xFFFFB74D))
            }
        }
    }
}

@Composable
private fun SectorCard(s: Sector, cells: List<Cell>, modifier: Modifier = Modifier) {
    val c = pick(cells)
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Dark.surface)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(s.dir, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                Text("${s.distanceKm} км", fontSize = 10.sp, color = Color(0xFF8A93A0))
            }
            Text(
                c?.let { rubCell(it) } ?: "—",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = if (c?.extraRub == null) Color(0xFF6B7480) else Color(0xFFFFD54A),
            )
            Text(
                c?.let { statusNote(it) } ?: "нет данных",
                fontSize = 10.sp,
                color = c?.let { statusColor(it) } ?: Color(0xFF8A93A0),
            )
        }
    }
}

@Composable
private fun CellCard(c: Cell) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Dark.surface)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${c.name}", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(rateLine(c), fontSize = 12.sp, color = Color(0xFFB8C0CC))
                Text(statusNote(c), fontSize = 11.sp, color = statusColor(c))
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    rubCell(c),
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (c.extraRub == null) Color(0xFF6B7480) else Color(0xFFFFD54A),
                )
                Text("к заказу", fontSize = 10.sp, color = Color(0xFF8A93A0))
            }
        }
    }
}

@Composable
private fun Logs(lines: List<String>, onRefresh: () -> Unit, onSend: () -> Unit, message: String?) {
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onRefresh) { Text("Обновить") }
            Button(onClick = onSend) { Text("Отправить") }
        }
        message?.let { Text(it, fontSize = 12.sp, color = Color(0xFFFFB74D), modifier = Modifier.padding(vertical = 8.dp)) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Dark.surfaceVariant)
        LazyColumn(Modifier.fillMaxSize()) {
            items(lines) { line -> Text(line, fontSize = 10.sp, color = Color(0xFFB8C0CC)) }
        }
    }
}

@Composable
private fun Settings(
    serverUrl: String,
    onServerUrl: (String) -> Unit,
    onSave: () -> Unit,
    onCheckUpdate: () -> Unit,
    onReset: () -> Unit,
    onCheckSession: (String, String) -> Unit,
    message: String?,
    sessionMsg: String?,
) {
    var cookie by remember { mutableStateOf(Store.cookie) }
    var uid by remember { mutableStateOf(Store.userId) }
    var showCookie by remember { mutableStateOf(false) }
    var authMsg by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    val authLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        authMsg = res.data?.getStringExtra(LoginActivity.EXTRA_MESSAGE)
            ?: if (res.resultCode == android.app.Activity.RESULT_OK) "Готово" else "Вход отменён"
        cookie = Store.cookie
        uid = Store.userId
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Сервер", fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = serverUrl,
            onValueChange = onServerUrl,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            singleLine = true,
            label = { Text("https://…") },
        )
        Button(onClick = onSave, modifier = Modifier.padding(top = 8.dp)) { Text("Сохранить и подключиться") }
        HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Dark.surfaceVariant)
        Text("Приложение", fontWeight = FontWeight.Bold)
        Text("Версия ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", fontSize = 12.sp, color = Color(0xFFB8C0CC))
        Text("Устройство: ${Store.deviceId ?: "не зарегистрировано"}", fontSize = 11.sp, color = Color(0xFFB8C0CC))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            Button(onClick = onCheckUpdate) { Text("Проверить обновление") }
            TextButton(onClick = onReset) { Text("Сбросить устройство") }
        }
        message?.let { Text(it, fontSize = 12.sp, color = Color(0xFFFFB74D), modifier = Modifier.padding(top = 8.dp)) }
        if (BuildConfig.WEBVIEW_LOGIN) {
            HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Dark.surfaceVariant)
            Text("Вход в Яндекс", fontWeight = FontWeight.Bold)
            Text(
                "Только отдельный аккаунт, не связанный с Яндекс Про. Cookie шифруется ключом AndroidKeyStore и не покидает телефон.",
                fontSize = 11.sp,
                color = Color(0xFFB8C0CC),
                modifier = Modifier.padding(vertical = 6.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    authLauncher.launch(Intent(ctx, LoginActivity::class.java))
                }) { Text("Войти в Яндекс") }
                if (Store.localReady) {
                    TextButton(onClick = {
                        authLauncher.launch(
                            Intent(ctx, LoginActivity::class.java).putExtra(LoginActivity.EXTRA_RESTORE, true)
                        )
                    }) { Text("Восстановить сессию") }
                    TextButton(onClick = {
                        Store.cookie = ""
                        Store.userId = ""
                        runCatching {
                            val cm = CookieManager.getInstance()
                            cm.removeAllCookies { cm.flush() }
                        }
                        cookie = ""
                        uid = ""
                        authMsg = "Сессия удалена"
                    }) { Text("Выйти") }
                }
            }
            authMsg?.let { Text(it, fontSize = 12.sp, color = Color(0xFFFFB74D), modifier = Modifier.padding(top = 6.dp)) }
        }
        if (BuildConfig.DEBUG) {
            HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Dark.surfaceVariant)
            Text("Личный аккаунт Яндекса (dev)", fontWeight = FontWeight.Bold)
            Text(
                "Вставь cookie и userId из браузера. Cookie шифруется ключом AndroidKeyStore и не покидает телефон.",
                fontSize = 11.sp,
                color = Color(0xFFB8C0CC),
                modifier = Modifier.padding(vertical = 6.dp),
            )
            OutlinedTextField(
                value = cookie,
                onValueChange = { cookie = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4,
                visualTransformation = if (showCookie) VisualTransformation.None else PasswordVisualTransformation(),
                label = { Text("cookie") },
            )
            TextButton(onClick = { showCookie = !showCookie }) {
                Text(if (showCookie) "Скрыть cookie" else "Показать cookie")
            }
            OutlinedTextField(
                value = uid,
                onValueChange = { uid = it },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                singleLine = true,
                label = { Text("userId") },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                Button(onClick = {
                    Store.cookie = cookie.trim()
                    Store.userId = uid
                    onCheckSession(Store.cookie, Store.userId)
                }) { Text("Сохранить и проверить") }
                TextButton(onClick = { cookie = ""; uid = ""; Store.cookie = ""; Store.userId = "" }) {
                    Text("Стереть")
                }
            }
            Text(
                if (Store.localReady) "Личный источник настроен" else "Личный источник не настроен",
                fontSize = 11.sp,
                color = if (Store.localReady) Color(0xFF7ED99A) else Color(0xFF6B7480),
                modifier = Modifier.padding(top = 4.dp),
            )
            sessionMsg?.let { Text(it, fontSize = 12.sp, color = Color(0xFFFFB74D), modifier = Modifier.padding(top = 4.dp)) }
        }
        HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Dark.surfaceVariant)
        Text(
            "Данные диспетчера приходят с сервера. Cookie личного аккаунта хранится только на этом телефоне.",
            fontSize = 11.sp,
            color = Color(0xFF6B7480),
        )
    }
}
