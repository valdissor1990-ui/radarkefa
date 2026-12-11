package ru.kefa.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import ru.kefa.core.Config
import ru.kefa.core.Sectors
import ru.kefa.core.Yandex

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Пользователь запустил приложение вручную — снимаем флаг полного закрытия.
        val wasQuit = Store.quit
        Store.quit = false
        if (Store.bgEnabled) {
            BgLoop.start(this)
            KefaService.start(this)
            Wake.schedule(this)
        }
        if (wasQuit) App.schedule(this)
        // Если право WRITE_SECURE_SETTINGS выдано через ADB, включаем спецвозможность сами.
        if (Store.overlayEnabled && !Access.enabled(this)) Access.enable(this)
        // Фоновый цикл и постоянное уведомление: приложение продолжает жить, когда свёрнуто.
        if (Store.bgEnabled) KefaService.start(this)
        setContent { KefaTheme { Root() } }
    }
}

internal val Dark = darkColorScheme(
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
    var tariff by remember { mutableStateOf(Store.tariff.ifBlank { "econom" }) }
    var manifest by remember { mutableStateOf<OtaManifest?>(null) }
    var updateMsg by remember { mutableStateOf<String?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var dlProgress by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var sessionMsg by remember { mutableStateOf<String?>(null) }
    var serverUrl by remember { mutableStateOf(Store.baseUrl) }
    var myLoc by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var accuracyM by remember { mutableStateOf<Float?>(null) }
    var ownSector by remember { mutableStateOf<String?>(null) }
    var localReadings by remember { mutableStateOf<Map<String, Reading>>(emptyMap()) }
    var autoMsg by remember { mutableStateOf<String?>(null) }
    var accessReady by remember { mutableStateOf(Access.enabled(ctx)) }
    var batteryOk by remember { mutableStateOf(batteryExempt(ctx)) }
    var notifOk by remember { mutableStateOf(notificationsGranted(ctx)) }
    var hasLoc by remember { mutableStateOf(Loc.hasPermission(ctx)) }
    var localReady by remember { mutableStateOf(Store.localReady) }
    var downloaded by remember { mutableStateOf(Store.downloadedVersion) }
    var updateDismissed by remember { mutableStateOf(false) }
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
                val fix = Live.location.value
                // Неточную точку диспетчеру не отправляем: лучше без маркера, чем в чужом районе.
                val precise = fix == null || fix.accuracyM <= Loc.MAX_M
                val s = Sync.once(
                    if (precise) fix?.lat else null,
                    if (precise) fix?.lon else null,
                )
                snapshot = s
                Log.info("ui", "snapshot cells=${s.cells.size} drivers=${s.drivers.size} stale=${s.stale}")
            }
        } catch (e: Exception) {
            error = e.message
            Log.error("ui", "refresh failed", e)
        } finally {
            loading = false
        }
    }

    suspend fun locateAndReport() {
        if (!Loc.hasPermission(ctx)) return
        val fix = withContext(Dispatchers.IO) { runCatching { Loc.best(ctx) }.getOrNull() } ?: run {
            autoMsg = "Нет координат: включите геолокацию"
            return
        }
        myLoc = fix.lat to fix.lon
        accuracyM = fix.accuracyM
        Live.location.value = fix
        ownSector = if (fix.accuracyM <= Loc.MAX_M) Sectors.of(fix.lat, fix.lon)?.id else null
        // Координаты в лог не пишем: точности и сектора достаточно для диагностики.
        Log.info("loc", "fix ±${fix.accuracyM.toInt()} м ${fix.provider} sector=$ownSector")
        if (fix.accuracyM > Loc.MAX_M) {
            autoMsg = null
            return
        }
        autoMsg = null
        val m = withContext(Dispatchers.IO) {
            runCatching { LocalHub.measureHere(fix.lat, fix.lon) }
                .onFailure { Log.warn("auto", "локальный замер: ${it.message}") }
                .getOrNull()
        }
        // Свой сектор показываем из личного замера, даже если сервер недоступен.
        val fresh = m?.here.orEmpty()
            .filter { it.status == ru.kefa.core.model.ObservationStatus.OK && it.k != null }
            .associate { it.cellId.substringAfterLast(':') to Reading(it.k!!, it.extraRub, it.observedAtMs) }
        if (fresh.isNotEmpty()) {
            localReadings = fresh
            Live.local.value = fresh
            History.add(ctx, fresh)
            Signal.check(ctx, fresh)
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifOk = it
        if (it) KefaService.start(ctx)
    }
    fun askNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val loginLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        sessionMsg = res.data?.getStringExtra(LoginActivity.EXTRA_MESSAGE)
        localReady = Store.localReady
        if (localReady) scope.launch { locateAndReport(); refresh() }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasLoc = granted
        askNotifications()
        if (granted) {
            KefaService.start(ctx)
            scope.launch { locateAndReport(); refresh() }
        } else autoMsg = "Без геолокации карта покажет только данные сервера"
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    Live.appVisible.value = true
                    // enabled() не мигает, пока служба подключается; isBroken — уже реальный сбой окна.
                    accessReady = Access.enabled(ctx) && !KefaOverlayService.isBroken
                    batteryOk = batteryExempt(ctx)
                    notifOk = notificationsGranted(ctx)
                    hasLoc = Loc.hasPermission(ctx)
                    localReady = Store.localReady
                    downloaded = Store.downloadedVersion
                    if (Store.bgEnabled && !KefaService.isRunning) KefaService.start(ctx)
                    scope.launch { refresh(); locateAndReport() }
                }
                Lifecycle.Event.ON_STOP -> Live.appVisible.value = false
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        Live.appVisible.value = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        onDispose {
            lifecycle.removeObserver(observer)
            Live.appVisible.value = false
        }
    }

    suspend fun checkOta() {
        runCatching { withContext(Dispatchers.IO) { Api.latest() } }
            .onSuccess { m ->
                manifest = m
                // Скачивание не дублируем: его ведёт UpdateWorker, UI только устанавливает готовое.
            }
            .onFailure { Log.warn("ota", it.message ?: "check failed") }
    }

    // После холодного старта система подключает спецвозможность не мгновенно — перечитываем статусы.
    LaunchedEffect(Unit) {
        delay(2_500)
        // Служба могла умереть при обновлении APK: в настройках она «включена», но окно не создаётся.
        if (Store.overlayEnabled && !Access.connected()) {
            Access.ensure(ctx)
            delay(1_500)
        }
        accessReady = !Store.overlayEnabled || Access.connected()
        batteryOk = batteryExempt(ctx)
        notifOk = notificationsGranted(ctx)
        hasLoc = Loc.hasPermission(ctx)
        localReady = Store.localReady
    }

    LaunchedEffect(Unit) {
        if (badSignature) return@LaunchedEffect
        checkOta()
        refresh()
        if (Loc.hasPermission(ctx)) {
            askNotifications()
            locateAndReport()
            refresh()
        } else {
            permLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        while (true) {
            delay(45_000)
            downloaded = Store.downloadedVersion
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) refresh()
        }
    }

    LaunchedEffect(Unit) {
        if (badSignature) return@LaunchedEffect
        while (true) {
            delay(30 * 60_000)
            checkOta()
        }
    }

    LaunchedEffect(Unit) {
        if (badSignature) return@LaunchedEffect
        while (true) {
            delay(Config.LOCAL_TTL_MS)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                locateAndReport()
                refresh()
            }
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
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(16.dp, 12.dp, 16.dp, 0.dp)) {
                val hasLocal = localReadings.isNotEmpty()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Кэф", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFD54A))
                        val s = snapshot
                        Text(
                            when {
                                s == null && hasLocal -> "своя учётка · личный замер"
                                s == null -> "нет данных"
                                s.stoppedReason != null -> "остановлен: ${s.stoppedReason}"
                                s.degraded -> "деградация"
                                s.stale -> "данные устарели"
                                else -> "свежие · ${s.freshCount}/${s.totalCells}"
                            },
                            color = when {
                                s == null && hasLocal -> Color(0xFF7ED99A)
                                s == null -> Color(0xFFB8C0CC)
                                s.stoppedReason != null || s.degraded -> Color(0xFFFF6B6B)
                                s.stale -> Color(0xFFFFB74D)
                                else -> Color(0xFF7ED99A)
                            },
                            fontSize = 13.sp,
                        )
                    }
                }
                accuracyM?.let { a ->
                    val color = when {
                        a <= Loc.TARGET_M -> Color(0xFF7ED99A)
                        a <= Loc.MAX_M -> Color(0xFFFFB74D)
                        else -> Color(0xFFFF6B6B)
                    }
                    val text = when {
                        a <= Loc.TARGET_M -> "GPS: ±${a.toInt()} м"
                        a <= Loc.MAX_M -> "GPS: ±${a.toInt()} м — ниже цели 50 м"
                        else -> "Слабый GPS: ±${a.toInt()} м — замер пропущен"
                    }
                    Text(text, color = color, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                // Верхняя панель не скроллится: любые длинные строки обрезаем, иначе она перекроет вкладки.
                error?.let { if (!hasLocal) Text(it, color = Color(0xFFFF6B6B), fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                if (hasLocal && error != null) {
                    Text("сервер недоступен — показан личный замер", color = Color(0xFFFFB74D), fontSize = 12.sp)
                }
                autoMsg?.let { Text(it, color = Color(0xFFFFB74D), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                val setup = when {
                    !hasLoc -> "Включите геолокацию" to {
                        permLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                    }
                    !Loc.hasFinePermission(ctx) -> "Разрешите точную геолокацию — иначе 50 м недостижимы" to {
                        openAppDetails(ctx)
                    }
                    !notifOk -> "Разрешите уведомления" to { askNotifications() }
                    !localReady -> "Войдите в Яндекс — без входа замеры не идут" to {
                        if (BuildConfig.WEBVIEW_LOGIN) {
                            loginLauncher.launch(Intent(ctx, LoginActivity::class.java))
                        } else tab = 2
                    }
                    Store.overlayEnabled && !accessReady -> {
                        val on = Access.enabled(ctx)
                        val msg = when {
                            !on && Access.canWrite(ctx) -> "Спецвозможность выключена — нажмите, чтобы включить"
                            !on -> "Включите спецвозможность"
                            Access.canWrite(ctx) -> "Спецвозможность зависла — нажмите, чтобы перезапустить"
                            else -> "Выключите и включите спецвозможность заново"
                        }
                        msg to {
                            if (Access.canWrite(ctx) && Access.enable(ctx)) {
                                scope.launch { delay(2000); accessReady = Access.connected() }
                            } else Access.open(ctx)
                        }
                    }
                    !batteryOk -> "Снимите ограничения батареи" to { requestBatteryExempt(ctx) }
                    else -> null
                }
                if (setup != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clickable { setup.second() },
                        color = Color(0xFF3A1414),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            "⚠ ${setup.first}",
                            color = Color(0xFFFF6B6B),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
                manifest?.takeIf { Updater.updateAvailable(it) && !updateDismissed }?.let { m ->
                    val ready = downloaded >= m.versionCode
                    Card(Modifier.fillMaxWidth().padding(top = 8.dp), colors = CardDefaults.cardColors(containerColor = Dark.surfaceVariant)) {
                        Column(Modifier.padding(12.dp)) {
                            val pct = dlProgress?.let { (done, total) ->
                                if (total > 0) " ${(done * 100 / total).coerceIn(0, 100)}%" else ""
                            }.orEmpty()
                            Text(
                                when {
                                    ready -> "Обновление ${m.versionName} готово"
                                    downloading -> "Скачиваем обновление ${m.versionName}$pct"
                                    else -> "Доступно обновление ${m.versionName}"
                                },
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFFD54A),
                            )
                            // Карточка живёт в topBar: длинные заметки не должны растягивать его на весь экран.
                            Text(
                                m.notes.ifBlank { "версия ${m.versionName}" },
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .heightIn(max = 200.dp)
                                    .verticalScroll(rememberScrollState()),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = !downloading,
                                    onClick = {
                                        if (!Updater.canInstall(ctx)) {
                                            Updater.openInstallSettings(ctx)
                                            updateMsg = "Разрешите установку из этого приложения"
                                            return@Button
                                        }
                                        // Уже скачанный APK не качаем повторно: сразу установщик.
                                        val file = Updater.cached(ctx, m)
                                        if (file != null) {
                                            Store.downloadedVersion = m.versionCode
                                            downloaded = m.versionCode
                                            runCatching { Updater.install(ctx, file) }
                                                .onFailure { updateMsg = "Установщик не открылся: ${it.message}" }
                                            return@Button
                                        }
                                        if (Updater.busy) {
                                            updateMsg = "Обновление уже скачивается в фоне — подождите."
                                            return@Button
                                        }
                                        scope.launch {
                                            updateMsg = null
                                            downloading = true
                                            try {
                                                withContext(Dispatchers.IO) {
                                                    Updater.download(ctx, m) { done, total ->
                                                        dlProgress = done to total
                                                    }
                                                }
                                                Store.downloadedVersion = m.versionCode
                                                downloaded = m.versionCode
                                                updateMsg = "Скачано. Нажмите «Установить»."
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                updateMsg = if (e.message?.contains("уже идёт") == true) {
                                                    "Обновление уже скачивается в фоне — подождите."
                                                } else {
                                                    "Ошибка: ${e.message}"
                                                }
                                                Log.error("ota", "download failed", e)
                                            } finally {
                                                downloading = false
                                                dlProgress = null
                                            }
                                        }
                                    },
                                ) { Text(if (ready) "Установить" else if (downloading) "Скачиваем…" else "Скачать") }
                                TextButton(onClick = { updateDismissed = true; updateMsg = null }) { Text("Позже") }
                            }
                            updateMsg?.let { Text(it, fontSize = 12.sp, color = Color(0xFFFFB74D)) }
                        }
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = Dark.surface) {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Text("◎") }, label = { Text("Карта") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Text("⇄") }, label = { Text("Сервер") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Text("⚙") }, label = { Text("Настройки") })
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                0 -> MapScreen(
                    snapshot = snapshot,
                    tariff = tariff,
                    ownSector = ownSector,
                    myLoc = myLoc,
                    onTariff = { t ->
                        tariff = t
                        Store.tariff = t
                        Live.tariff.value = t
                    },
                    localReadings = localReadings,
                    drivers = snapshot?.drivers.orEmpty().filter { it.id != Store.deviceId },
                )
                1 -> ServerTab(snapshot, error, loading, ownSector, myLoc != null, onCheck = { scope.launch { refresh() } })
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
                                    Store.sessionState = "ok"
                                    Store.sessionAt = System.currentTimeMillis()
                                    "Сессия жива, тарифов: $n"
                                }.getOrElse {
                                    val msg = it.message ?: "ошибка"
                                    Store.sessionState = when {
                                        msg.contains("429") -> "limit"
                                        msg.contains("401") || msg.contains("403") -> "auth"
                                        else -> "error"
                                    }
                                    Store.sessionAt = System.currentTimeMillis()
                                    Log.warn("local", "session check: $msg")
                                    "Ошибка: $msg"
                                }
                            }
                        }
                    },
                    localReady = localReady,
                    message = updateMsg,
                    sessionMsg = sessionMsg,
                )
            }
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
    localReady: Boolean,
    message: String?,
    sessionMsg: String?,
) {
    var cookie by remember { mutableStateOf(Store.cookie) }
    var uid by remember { mutableStateOf(Store.userId) }
    var accts by remember { mutableStateOf(Store.accounts()) }
    var showCookie by remember { mutableStateOf(false) }
    var authMsg by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Ключ — список аккаунтов: при переключении userId меняется, localReady остаётся true.
    val masked = remember(localReady, accts) { if (localReady) maskUser(Store.userId) else "" }
    val authLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        authMsg = res.data?.getStringExtra(LoginActivity.EXTRA_MESSAGE)
            ?: if (res.resultCode == android.app.Activity.RESULT_OK) "Готово" else "Вход отменён"
        cookie = Store.cookie
        uid = Store.userId
        accts = Store.accounts()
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
        Text("Яндекс", fontWeight = FontWeight.Bold)
        Text(
            if (localReady) "Аккаунт: $masked" else "Не вошёл — замеры не идут",
            fontSize = 13.sp,
            color = if (localReady) Color(0xFF7ED99A) else Color(0xFFB8C0CC),
            modifier = Modifier.padding(top = 4.dp),
        )
        if (accts.size > 1) {
            Text("Аккаунты переключаются автоматически при лимите", fontSize = 11.sp, color = Color(0xFF8A93A0), modifier = Modifier.padding(top = 8.dp))
            accts.forEach { a ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = a.active,
                        onClick = {
                            Store.switchAccount(a.id)
                            cookie = Store.cookie
                            uid = Store.userId
                            accts = Store.accounts()
                        },
                        label = { Text(maskUser(a.userId), fontSize = 12.sp) },
                    )
                    if (!a.active) {
                        TextButton(onClick = {
                            Store.removeAccount(a.id)
                            cookie = Store.cookie
                            uid = Store.userId
                            accts = Store.accounts()
                            authMsg = "Аккаунт удалён"
                        }) { Text("Удалить", fontSize = 12.sp) }
                    }
                }
            }
        }
        Text(sessionText(), fontSize = 11.sp, color = sessionColor(), modifier = Modifier.padding(top = 2.dp))
        val reportAt = Store.lastReportAt
        Text(
            "Передача кэфа: " + if (reportAt > 0) {
                "да, ${ago(System.currentTimeMillis() - reportAt)} назад (${Store.lastReportSector ?: "—"})"
            } else "нет",
            fontSize = 11.sp,
            color = Color(0xFFB8C0CC),
            modifier = Modifier.padding(top = 2.dp),
        )
        HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Dark.surfaceVariant)
        Text("Фон и окно", fontWeight = FontWeight.Bold)
        var bgOn by remember { mutableStateOf(Store.bgEnabled) }
        var bgRunning by remember { mutableStateOf(KefaService.isRunning) }
        var bgLast by remember { mutableStateOf(Store.bgLastAt) }
        var bgBattery by remember { mutableStateOf(batteryExempt(ctx)) }
        var bgNotif by remember { mutableStateOf(notificationsGranted(ctx)) }
        LaunchedEffect(Unit) {
            while (true) {
                bgRunning = KefaService.isRunning
                bgLast = Store.bgLastAt
                delay(3_000)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Фоновая работа", fontSize = 14.sp)
                Text(
                    bgStatus(bgOn, bgRunning, bgLast),
                    fontSize = 11.sp,
                    color = if (bgOn && bgRunning) Color(0xFF7ED99A) else Color(0xFFB8C0CC),
                )
            }
            Switch(
                checked = bgOn,
                onCheckedChange = { on ->
                    bgOn = on
                    Store.bgEnabled = on
                    if (on) {
                        BgLoop.start(ctx)
                        KefaService.start(ctx)
                        Wake.schedule(ctx)
                        App.schedule(ctx)
                    } else {
                        BgLoop.stop()
                        KefaService.stop(ctx)
                        Wake.cancel(ctx)
                        runCatching { WorkManager.getInstance(ctx).cancelUniqueWork("kefa-sync") }
                    }
                },
            )
        }
        Text(
            "Свайп из недавних фон не закрывает. Если система остановит — приложение попробует поднять его само.",
            fontSize = 11.sp,
            color = Color(0xFF8A93A0),
            modifier = Modifier.padding(top = 2.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Батарея", fontSize = 13.sp)
                Text(
                    if (bgBattery) "без ограничений" else "ограничена — система может остановить фон",
                    fontSize = 11.sp,
                    color = if (bgBattery) Color(0xFF7ED99A) else Color(0xFFFFB74D),
                )
            }
            TextButton(onClick = { requestBatteryExempt(ctx) }) {
                Text(if (bgBattery) "Настройки" else "Разрешить")
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Уведомления", fontSize = 13.sp)
                Text(
                    if (bgNotif) "разрешены" else "запрещены — статус фона не виден",
                    fontSize = 11.sp,
                    color = if (bgNotif) Color(0xFF7ED99A) else Color(0xFFFFB74D),
                )
            }
            TextButton(onClick = { openNotificationSettings(ctx) }) {
                Text(if (bgNotif) "Настройки" else "Разрешить")
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Автозапуск", fontSize = 13.sp)
                Text(vendorHint(), fontSize = 11.sp, color = Color(0xFF8A93A0))
            }
            TextButton(onClick = { if (!openAutostart(ctx)) openAppDetails(ctx) }) { Text("Открыть") }
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Dark.surfaceVariant)
        var overlayOn by remember { mutableStateOf(Store.overlayEnabled) }
        var overlayReady by remember { mutableStateOf(Access.enabled(ctx)) }
        var batteryOk by remember { mutableStateOf(batteryExempt(ctx)) }
        var showEconom by remember { mutableStateOf(Store.overlayWants("econom")) }
        var showComfort by remember { mutableStateOf(Store.overlayWants("comfort")) }
        fun saveTariffs(econom: Boolean, comfort: Boolean) {
            if (!econom && !comfort) return
            showEconom = econom
            showComfort = comfort
            Store.overlayTariffs = listOfNotNull(
                "econom".takeIf { econom },
                "comfort".takeIf { comfort },
            ).joinToString(",")
            Live.overlayTariffs.value = Store.overlayTariffs
        }
        val settingsLifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(settingsLifecycle) {
            val obs = LifecycleEventObserver { _, e ->
                if (e == Lifecycle.Event.ON_RESUME) {
                    overlayReady = Access.enabled(ctx)
                    batteryOk = batteryExempt(ctx)
                    bgBattery = batteryExempt(ctx)
                    bgNotif = notificationsGranted(ctx)
                }
            }
            settingsLifecycle.addObserver(obs)
            onDispose { settingsLifecycle.removeObserver(obs) }
        }
        fun activateOverlay() {
            if (Access.canWrite(ctx) && Access.enable(ctx)) {
                scope.launch { delay(1200); overlayReady = Access.enabled(ctx) }
            } else Access.open(ctx)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Плавающий кэф", fontSize = 14.sp)
                Text(
                    when {
                        !overlayOn -> "выключен"
                        overlayReady -> "работает поверх приложений"
                        else -> "включите в спецвозможностях"
                    },
                    fontSize = 11.sp,
                    color = if (overlayOn && overlayReady) Color(0xFF7ED99A) else Color(0xFFB8C0CC),
                )
            }
            Switch(
                checked = overlayOn,
                onCheckedChange = { on ->
                    overlayOn = on
                    Store.overlayEnabled = on
                    Live.overlay.value = on
                    if (on && !overlayReady) activateOverlay()
                },
            )
        }
        if (overlayOn && !overlayReady) {
            Button(onClick = { activateOverlay() }, modifier = Modifier.padding(top = 6.dp)) {
                Text("Открыть спецвозможности")
            }
        }
        Text("Тарифы в окне", fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Эконом", fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(checked = showEconom, onCheckedChange = { saveTariffs(it, showComfort) })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Комфорт", fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(checked = showComfort, onCheckedChange = { saveTariffs(showEconom, it) })
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Dark.surfaceVariant)
        Text("Сигнал о высоком кэфе", fontWeight = FontWeight.Bold)
        var sigOn by remember { mutableStateOf(Store.signalEnabled) }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Включён", fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(checked = sigOn, onCheckedChange = { sigOn = it; Store.signalEnabled = it })
        }
        if (sigOn) {
            var sigRub by remember { mutableStateOf(Store.signalRub) }
            var sigK by remember { mutableStateOf(Store.signalK) }
            var sigTariff by remember { mutableStateOf(Store.signalTariff) }
            var sigSound by remember { mutableStateOf(Store.signalSound) }
            var sigVibro by remember { mutableStateOf(Store.signalVibrate) }
            var sigVol by remember { mutableStateOf(Store.signalVolume) }
            Text("Надбавка от: $sigRub ₽ (0 — выкл.)", fontSize = 12.sp)
            Slider(
                value = sigRub.toFloat(),
                onValueChange = { sigRub = it.toInt() },
                onValueChangeFinished = { Store.signalRub = sigRub },
                valueRange = 0f..200f,
            )
            Text("Множитель от: ${"%.2f".format(sigK)} (0 — выкл.)", fontSize = 12.sp)
            Slider(
                value = sigK,
                onValueChange = { sigK = it },
                onValueChangeFinished = { Store.signalK = sigK },
                valueRange = 0f..5f,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("econom" to "Эконом", "comfort" to "Комфорт").forEach { (id, label) ->
                    FilterChip(
                        selected = sigTariff == id,
                        onClick = { sigTariff = id; Store.signalTariff = id },
                        label = { Text(label) },
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Звук", fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(checked = sigSound, onCheckedChange = { sigSound = it; Store.signalSound = it })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Вибрация", fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(checked = sigVibro, onCheckedChange = { sigVibro = it; Store.signalVibrate = it })
            }
            if (sigSound) {
                Text("Громкость: $sigVol%", fontSize = 12.sp)
                Slider(
                    value = sigVol.toFloat(),
                    onValueChange = { sigVol = it.toInt() },
                    onValueChangeFinished = { Store.signalVolume = sigVol },
                    valueRange = 10f..100f,
                )
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Dark.surfaceVariant)
        Text("Вид окна", fontWeight = FontWeight.Bold)
        var ovSize by remember { mutableStateOf(Store.overlayTextSize) }
        var ovAlpha by remember { mutableStateOf(Store.overlayAlpha) }
        var ovColor by remember { mutableStateOf(Store.overlayColor) }
        Text("Размер текста: ${ovSize.toInt()} sp", fontSize = 12.sp)
        Slider(
            value = ovSize,
            onValueChange = { ovSize = it },
            onValueChangeFinished = { Store.overlayTextSize = ovSize },
            valueRange = 11f..28f,
        )
        Text("Прозрачность: $ovAlpha%", fontSize = 12.sp)
        Slider(
            value = ovAlpha.toFloat(),
            onValueChange = { ovAlpha = it.toInt() },
            onValueChangeFinished = { Store.overlayAlpha = ovAlpha },
            valueRange = 30f..100f,
        )
        val palette = listOf(
            0xFF7ED99A.toInt() to "Зелёный",
            0xFFFFD54A.toInt() to "Жёлтый",
            0xFFFFFFFF.toInt() to "Белый",
            0xFF6EC6FF.toInt() to "Голубой",
        )
        palette.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (c, label) ->
                    FilterChip(
                        selected = ovColor == c,
                        onClick = { ovColor = c; Store.overlayColor = c },
                        label = { Text(label) },
                    )
                }
            }
        }
        Text(
            if (batteryOk) "Батарея: ограничений нет" else "Батарея: система может усыпить приложение",
            fontSize = 12.sp,
            color = if (batteryOk) Color(0xFF7ED99A) else Color(0xFFFFB74D),
            modifier = Modifier.padding(top = 12.dp),
        )
        if (!batteryOk) {
            Button(onClick = { requestBatteryExempt(ctx) }, modifier = Modifier.padding(top = 6.dp)) {
                Text("Разрешить работу в фоне")
            }
        }
        Text(
            "На Xiaomi включите автозапуск: Настройки → Приложения → Кэф.",
            fontSize = 11.sp,
            color = Color(0xFFB8C0CC),
            modifier = Modifier.padding(top = 4.dp),
        )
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
                }) { Text("Добавить аккаунт") }
                if (localReady) {
                    TextButton(onClick = {
                        authLauncher.launch(
                            Intent(ctx, LoginActivity::class.java).putExtra(LoginActivity.EXTRA_RESTORE, true)
                        )
                    }) { Text("Восстановить сессию") }
                    TextButton(onClick = {
                        Store.removeAccount(Store.activeAcct)
                        runCatching {
                            val cm = CookieManager.getInstance()
                            cm.removeAllCookies { cm.flush() }
                        }
                        cookie = Store.cookie
                        uid = Store.userId
                        accts = Store.accounts()
                        authMsg = "Аккаунт удалён"
                    }) { Text("Удалить аккаунт") }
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
                    if (Store.addAccount(cookie.trim(), uid) == null) {
                        authMsg = "Не удалось сохранить аккаунт"
                    } else {
                        cookie = Store.cookie
                        uid = Store.userId
                        accts = Store.accounts()
                        onCheckSession(Store.cookie, Store.userId)
                    }
                }) { Text("Сохранить и проверить") }
                TextButton(onClick = {
                    Store.removeAccount(Store.activeAcct)
                    cookie = Store.cookie
                    uid = Store.userId
                    accts = Store.accounts()
                }) {
                    Text("Стереть")
                }
            }
            Text(
                if (localReady) "Личный источник настроен" else "Личный источник не настроен",
                fontSize = 11.sp,
                color = if (localReady) Color(0xFF7ED99A) else Color(0xFF6B7480),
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
        HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Dark.surfaceVariant)
        Text("Выход", fontWeight = FontWeight.Bold)
        Text(
            "Полностью останавливает плавающий кэф, уведомление и фоновые замеры.",
            fontSize = 11.sp,
            color = Color(0xFFB8C0CC),
            modifier = Modifier.padding(top = 4.dp),
        )
        var quitConfirm by remember { mutableStateOf(false) }
        TextButton(onClick = { quitConfirm = true }, modifier = Modifier.padding(top = 4.dp)) {
            Text("Закрыть приложение полностью", color = Color(0xFFFF6B6B))
        }
        if (quitConfirm) {
            AlertDialog(
                onDismissRequest = { quitConfirm = false },
                title = { Text("Закрыть «Кэф»?") },
                text = { Text("Плавающий кэф и фоновые замеры выключатся. Спецвозможность придётся включить заново.") },
                confirmButton = {
                    TextButton(onClick = {
                        quitConfirm = false
                        Quit.now(ctx)
                    }) { Text("Закрыть", color = Color(0xFFFF6B6B)) }
                },
                dismissButton = {
                    TextButton(onClick = { quitConfirm = false }) { Text("Отмена") }
                },
            )
        }
    }
}

@Composable
private fun ServerTab(
    snapshot: Snapshot?,
    error: String?,
    loading: Boolean,
    ownSector: String?,
    hasFix: Boolean,
    onCheck: () -> Unit,
) {
    val now = System.currentTimeMillis()
    val updated = snapshot?.updatedAt?.toLongOrNull()
    val sectorsWithData = snapshot?.sectors?.map { it.id }?.distinct()?.size ?: 0
    val state = when {
        error != null -> "нет связи" to Color(0xFFFF6B6B)
        snapshot == null -> "нет данных" to Color(0xFFB8C0CC)
        snapshot.stoppedReason != null -> "остановлен: ${snapshot.stoppedReason}" to Color(0xFFFF6B6B)
        snapshot.degraded -> "деградация" to Color(0xFFFFB74D)
        snapshot.stale -> "данные устарели" to Color(0xFFFFB74D)
        else -> "работает" to Color(0xFF7ED99A)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Сервер", fontWeight = FontWeight.Bold)
        Text(Store.baseUrl, fontSize = 12.sp, color = Color(0xFFB8C0CC), modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.padding(top = 10.dp)) {
            Text("Состояние: ", fontSize = 13.sp)
            Text(state.first, fontSize = 13.sp, color = state.second, fontWeight = FontWeight.SemiBold)
        }
        Text("Секторов с данными: $sectorsWithData из 20", fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        if (updated != null) Text("Снимок: ${ago(now - updated)} назад", fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
        val reportAt = Store.lastReportAt
        Text(
            "Передача кэфа: " + if (reportAt > 0) "да (${ago(now - reportAt)} назад)" else "ещё не было",
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 10.dp),
        )
        Store.lastReportSector?.let { Text("Последний report: $it", fontSize = 12.sp, color = Color(0xFFB8C0CC)) }
        if (Loc.hasPermission(LocalContext.current)) {
            Text(
                "Свой сектор: " + when {
                    !hasFix -> "не определён"
                    ownSector == null -> "вне секторов"
                    else -> ownSector
                },
                fontSize = 12.sp,
                color = if (hasFix && ownSector == null) Color(0xFFFFB74D) else Color(0xFFB8C0CC),
                modifier = Modifier.padding(top = 2.dp),
            )
            if (hasFix && ownSector == null) {
                Text(
                    "Вне сетки замер в точке работает, но в социальную карту не передаётся.",
                    fontSize = 11.sp,
                    color = Color(0xFF6B7480),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Button(onClick = onCheck, enabled = !loading, modifier = Modifier.padding(top = 14.dp)) {
            Text(if (loading) "Проверяем…" else "Проверить связь")
        }
        error?.let { Text(it, fontSize = 12.sp, color = Color(0xFFFF6B6B), modifier = Modifier.padding(top = 8.dp)) }
        HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Dark.surfaceVariant)
        Text(
            "Сервер обновляет кэфы автоматически и принимает report водителей. Ручного обновления кэфа нет.",
            fontSize = 11.sp,
            color = Color(0xFF6B7480),
        )
    }
}

private fun ago(ms: Long): String {
    val s = (ms.coerceAtLeast(0L)) / 1000
    return when {
        s < 60 -> "$s с"
        s < 3600 -> "${s / 60} мин"
        else -> "${s / 3600} ч"
    }
}

private fun maskUser(id: String): String = if (id.length <= 4) "***" else "***${id.takeLast(4)}"

private fun sessionText(): String = when (Store.sessionState) {
    "ok" -> "Признаков блокировки нет (последний ответ 200)"
    "auth" -> "Аккаунт отклонён (401/403)"
    "limit" -> "Лимит запросов (429)"
    "error" -> "Ошибка сети или ответа"
    else -> "Сессия не проверена"
}

private fun sessionColor(): Color = when (Store.sessionState) {
    "ok" -> Color(0xFF7ED99A)
    "auth" -> Color(0xFFFF6B6B)
    "limit", "error" -> Color(0xFFFFB74D)
    else -> Color(0xFF8A93A0)
}

/** Системный диалог «не оптимизировать»; если его нет — общий список исключений. */
private fun requestBatteryExempt(ctx: Context) {
    val direct = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${ctx.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(direct) }.onFailure {
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
