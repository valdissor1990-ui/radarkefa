package ru.kefa.dispatch

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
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
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DispatchActivity : ComponentActivity() {
    private val notifyPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        importSettings()
        // Переустановка/смерть процесса не должны оставлять UI с «работает» без сервера.
        if (Store.running && Store.configured) {
            ContextCompat.startForegroundService(this, Intent(this, DispatchService::class.java))
        }
        if (Build.VERSION.SDK_INT >= 33) notifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Bg, surface = Card2)) {
                Surface(Modifier.fillMaxSize(), color = Bg) { Screen() }
            }
        }
    }

    /** Заливка настроек файлами (adb push в files/) — самый быстрый путь для cookie на 2100 символов. */
    private fun importSettings() {
        if (Store.configured) return
        val cookie = runCatching { java.io.File(filesDir, "cookie.txt").readText().trim() }.getOrNull().orEmpty()
        val userId = runCatching { java.io.File(filesDir, "userid.txt").readText().trim() }.getOrNull().orEmpty()
        if (cookie.isBlank() || userId.isBlank()) return
        Store.cookie = cookie
        Store.userId = userId
        Log.info("settings", "импортированы cookie и userId из files/")
    }

    @Composable
    private fun Screen() {
        val ctx = this
        val scope = rememberCoroutineScope()
        var running by remember { mutableStateOf(Store.running) }
        var port by remember { mutableStateOf(Store.port.toString()) }
        var cookie by remember { mutableStateOf(Store.cookie) }
        var userId by remember { mutableStateOf(Store.userId) }
        var cells by remember { mutableStateOf(Engine.cells) }
        var logs by remember { mutableStateOf(Log.tail(60)) }
        var health by remember { mutableStateOf(Engine.health()) }
        var message by remember { mutableStateOf<String?>(null) }
        var showCookie by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            while (true) {
                cells = Engine.cells
                logs = Log.tail(60)
                health = Engine.health()
                running = Store.running
                delay(2000)
            }
        }

        fun start() {
            if (!Store.configured) {
                message = "Сначала вставь cookie и userId служебного аккаунта"
                return
            }
            ContextCompat.startForegroundService(ctx, Intent(ctx, DispatchService::class.java))
            running = true
            message = "Сервер запускается на ${DispatchService.localIp()}:${Store.port}"
        }

        fun stop() {
            ctx.stopService(Intent(ctx, DispatchService::class.java))
            running = false
            Store.running = false
            message = "Сервер остановлен"
        }

        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Column(Modifier.padding(top = 18.dp, bottom = 4.dp)) {
                    Text("Кэф Диспетчер", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Accent)
                    Text(
                        if (running) "Сервер работает · ${DispatchService.localIp()}:${Store.port}"
                        else "Сервер остановлен",
                        fontSize = 13.sp,
                        color = if (running) Color(0xFF7FD48A) else Color(0xFF8A93A0)
                    )
                    Text(
                        "Обновлено ${if (health.optLong("lastSuccessAt") > 0) "${(System.currentTimeMillis() - health.optLong("lastSuccessAt")) / 1000} с назад" else "ещё нет"} · зон ${health.optInt("cells")} · точек ${health.optInt("points")}",
                        fontSize = 12.sp,
                        color = Color(0xFFB8C0CC)
                    )
                    message?.let { Text(it, fontSize = 12.sp, color = Color(0xFFFFB74D)) }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = Card2)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { start() }, enabled = !running) { Text("Запустить") }
                            OutlinedButton(onClick = { stop() }, enabled = running) { Text("Остановить") }
                            OutlinedButton(onClick = {
                                scope.launch { withContext(Dispatchers.IO) { Engine.pass() } }
                            }) { Text("Обновить") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = port,
                                onValueChange = { port = it.filter { c -> c.isDigit() }.take(5) },
                                label = { Text("Порт") },
                                modifier = Modifier.height(60.dp).fillMaxWidth(0.32f),
                                singleLine = true
                            )
                            OutlinedButton(
                                onClick = {
                                    Store.port = port.toIntOrNull() ?: 18081
                                    port = Store.port.toString()
                                    if (running) {
                                        stop()
                                        start()
                                    }
                                },
                                modifier = Modifier.padding(top = 8.dp)
                            ) { Text("Применить") }
                        }
                        Text(
                            "Водителю: в настройках приложения «Кэф» укажи http://${DispatchService.localIp()}:${Store.port}",
                            fontSize = 12.sp,
                            color = Color(0xFFB8C0CC)
                        )
                        TextButton(onClick = {
                            startActivity(
                                Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:$packageName")
                                )
                            )
                        }) { Text("Разрешить работу в фоне") }
                    }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = Card2)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Доступ к Яндексу", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        OutlinedTextField(
                            value = cookie,
                            onValueChange = { cookie = it },
                            label = { Text("Cookie служебного аккаунта") },
                            modifier = Modifier.fillMaxWidth().height(110.dp),
                            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = userId,
                                onValueChange = { userId = it },
                                label = { Text("x-yataxi-userid") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                Store.cookie = cookie.trim()
                                Store.userId = userId.trim()
                                cookie = Store.cookie
                                message = if (Store.configured) "Сохранено" else "Нужны оба поля"
                                if (running) {
                                    stop()
                                    start()
                                }
                            }) { Text("Сохранить") }
                            TextButton(onClick = { showCookie = !showCookie }) {
                                Text(if (showCookie) "Скрыть cookie" else "Показать cookie")
                            }
                        }
                        if (showCookie) Text(cookie, fontSize = 10.sp, color = Color(0xFF8A93A0))
                    }
                }
            }

            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Якоря Иваново", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Spacer(Modifier.weight(1f))
                    Text("${cells.size / 2} зон", fontSize = 12.sp, color = Color(0xFF8A93A0))
                }
            }

            items(cells.values.sortedWith(compareBy({ it.name }, { it.tariff })).toList()) { c ->
                Card(colors = CardDefaults.cardColors(containerColor = Card2)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(c.name, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text(
                                "${c.tariffName} · ${c.perKm ?: "-"} ₽/км · ${c.perMin ?: "-"} ₽/мин",
                                fontSize = 11.sp,
                                color = Color(0xFFB8C0CC)
                            )
                            Text(
                                when {
                                    c.status != "ok" -> c.status
                                    c.baseDrift -> "база уехала — кэф скрыт"
                                    else -> "k ${c.kef} · кэф ${c.kefMin}"
                                },
                                fontSize = 11.sp,
                                color = Color(0xFF8A93A0)
                            )
                        }
                        Text(
                            c.extraRub?.let { "+$it ₽" } ?: "—",
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (c.extraRub == null) Color(0xFF6B7480) else Accent
                        )
                    }
                }
            }

            item {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Журнал", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                Engine.devices.keys.forEach { Engine.enqueueCommand(it, "collect_logs") }
                            }
                            message = "Запросил логи у ${Engine.devices.size} устройств"
                        }
                    }) { Text("Собрать логи") }
                }
            }

            items(logs.reversed()) { line ->
                Text(line, fontSize = 10.sp, color = Color(0xFF9AA3AF))
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    private companion object {
        val Bg = Color(0xFF0E1116)
        val Card2 = Color(0xFF171C24)
        val Accent = Color(0xFFFFD54A)
    }
}
