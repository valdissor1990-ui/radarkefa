package ru.kefa.app

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import ru.kefa.core.ApiError
import ru.kefa.core.Config
import ru.kefa.core.Yandex
import kotlin.coroutines.resume

/**
 * Вход в личный аккаунт Яндекса через WebView под фича-флагом.
 * Cookie извлекается, шифруется в Store и стирается из CookieManager при любом исходе.
 */
class LoginActivity : ComponentActivity() {
    companion object {
        const val EXTRA_RESTORE = "restore"
        const val EXTRA_MESSAGE = "message"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restore = intent.getBooleanExtra(EXTRA_RESTORE, false)
        setContent {
            AuthFlow(
                restore = restore,
                onDone = { msg ->
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_MESSAGE, msg))
                    finish()
                },
                onCancel = { finish() },
            )
        }
    }
}

@Composable
private fun AuthFlow(restore: Boolean, onDone: (String) -> Unit, onCancel: () -> Unit) {
    var agreed by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = Color(0xFF121417)) {
        if (!opened) {
            Column(
                Modifier.fillMaxSize().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    if (restore) "Восстановление сессии" else "Вход в Яндекс",
                    fontSize = 22.sp,
                    color = Color(0xFFFFD54A),
                )
                Text(
                    "Используйте только отдельный или дополнительный аккаунт, не связанный с Яндекс Про. " +
                        "Рабочий аккаунт подключать нельзя: капча и лимиты могут помешать работе.",
                    fontSize = 13.sp,
                    color = Color(0xFFE6E8EB),
                )
                Text(
                    if (restore) {
                        "Куки из хранилища вернутся в WebView. Пройдите капчу или подтвердите вход — " +
                            "логин и пароль не нужны, после проверки WebView снова очищается."
                    } else {
                        "После входа cookie останется только на этом телефоне в зашифрованном виде. " +
                            "WebView очищается сразу после извлечения сессии."
                    },
                    fontSize = 12.sp,
                    color = Color(0xFF8A93A0),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = agreed, onCheckedChange = { agreed = it })
                    Text("Аккаунт отдельный и не связан с Яндекс Про", fontSize = 13.sp, color = Color(0xFFE6E8EB))
                }
                Button(onClick = { opened = true }, enabled = agreed) {
                    Text(if (restore) "Открыть Яндекс" else "Перейти к входу")
                }
                TextButton(onClick = onCancel) { Text("Отмена") }
            }
        } else {
            LoginWeb(restore, onDone, onCancel)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginWeb(restore: Boolean, onDone: (String) -> Unit, onCancel: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Загружаю Яндекс…") }
    var busy by remember { mutableStateOf(false) }
    var pendingUrl by remember { mutableStateOf<String?>(null) }
    var finished by remember { mutableStateOf(false) }
    val web = remember {
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        }
    }

    suspend fun wipe(): Boolean = suspendCancellableCoroutine { cont ->
        val cm = CookieManager.getInstance()
        cm.removeAllCookies { ok ->
            cm.flush()
            val left = cm.getCookie("https://yandex.ru").orEmpty() + cm.getCookie("https://taxi.yandex.ru").orEmpty()
            if (cont.isActive) cont.resume(ok == true && left.isEmpty())
        }
    }

    // Колбэк removeAllCookies может не прийти: без таймаута результат входа теряется.
    suspend fun clearSafe(): Boolean =
        runCatching { withTimeoutOrNull(3000) { wipe() } }.getOrNull() == true

    suspend fun finish(msg: String) {
        if (finished) return
        finished = true
        val clean = clearSafe()
        Log.info("auth", "webview cleared=$clean")
        onDone(if (clean) msg else "$msg (WebView не очистился)")
    }

    suspend fun process(url: String) {
        if (!isTaxiHost(url)) return
        val cookie = readCookies()
        Log.info("auth", "cookie: count=${Cookies.names(cookie).size}, session=${Cookies.hasSession(cookie)}")
        if (!Cookies.hasSession(cookie)) {
            Log.warn("auth", "session cookie missing")
            finish("CookieManager не отдал Session_id (httpOnly). Вход не сохранён — сообщите этот текст разработчику.")
            return
        }
        status = "Извлекаю сессию…"
        val uid = captureUserId(web)
        if (uid == null) {
            Log.warn("auth", "userId not found in redux")
            finish("Не нашёл userId в сессии Яндекса. Войдите заново.")
            return
        }
        if (finished) return
        Store.cookie = cookie
        if (Store.cookie != cookie) {
            Log.warn("auth", "cookie seal failed")
            finish("Не удалось сохранить cookie в хранилище устройства.")
            return
        }
        Store.userId = uid
        if (!Store.localReady) {
            Log.warn("auth", "store not ready after save")
            finish("Не удалось сохранить cookie в хранилище устройства.")
            return
        }
        status = "Проверяю сессию…"
        val check = withContext(Dispatchers.IO) {
            runCatching {
                Yandex.routestats(Store.cookie, Store.userId, Config.zones[0].lat, Config.zones[0].lon).size
            }
        }
        Log.info("auth", "saved: check=${check.isSuccess}, code=${(check.exceptionOrNull() as? ApiError)?.code ?: 0}")
        check.fold(
            { n -> finish("Сессия сохранена, тарифов: $n") },
            { e ->
                when {
                    e.message?.contains("captcha") == true ->
                        // Капчу решают в этом же WebView: не закрываем и не чистим куки раньше времени.
                        status = "Яндекс просит капчу: пройдите её на странице и нажмите «Проверить снова»."
                    (e as? ApiError)?.code == 401 || (e as? ApiError)?.code == 403 -> {
                        // Мёртвую пару не оставляем: иначе замеры молча ходят с мёртвой cookie.
                        Store.cookie = ""
                        Store.userId = ""
                        finish("Сессия не принята Яндексом (${e.message}). Войдите заново.")
                    }
                    else -> finish("Сессия сохранена, проверка не прошла: ${e.message}")
                }
            },
        )
    }

    fun handle(url: String) {
        if (finished) return
        if (busy) {
            pendingUrl = url
            return
        }
        busy = true
        scope.launch {
            try {
                process(url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Ошибка: ${e.message}"
                Log.warn("auth", "capture failed: ${e::class.simpleName}")
            } finally {
                busy = false
                val next = pendingUrl
                pendingUrl = null
                if (next != null && !finished) handle(next)
            }
        }
    }

    BackHandler(enabled = !finished) {
        if (finished) return@BackHandler
        finished = true
        scope.launch {
            val clean = clearSafe()
            Log.info("auth", "webview cleared=$clean")
            onCancel()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            web.destroy()
            Log.info("auth", "webview disposed, cookies cleared")
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(status, fontSize = 12.sp, color = Color(0xFFFFB74D), modifier = Modifier.weight(1f))
            TextButton(
                onClick = {
                    val url = web.url.orEmpty()
                    if (isTaxiHost(url)) handle(url)
                    else status = "Дождитесь перехода на taxi.yandex.ru или войдите заново."
                },
                enabled = !busy,
            ) { Text("Проверить снова") }
        }
        AndroidView(factory = { web }, modifier = Modifier.weight(1f))
    }
    LaunchedEffect(Unit) {
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                handle(url)
            }
        }
        // Сначала стираем остатки прошлой сессии, только потом возвращаем сохранённую.
        runCatching { withTimeoutOrNull(3000) { wipe() } }
        if (restore) restoreCookies(Store.cookie)
        web.loadUrl(
            if (restore) "https://taxi.yandex.ru/"
            else "https://passport.yandex.ru/auth?retpath=https%3A%2F%2Ftaxi.yandex.ru%2F"
        )
    }
}

private fun readCookies(): String {
    val cm = CookieManager.getInstance()
    return Cookies.merge(
        listOf(
            cm.getCookie("https://yandex.ru"),
            cm.getCookie("https://passport.yandex.ru"),
            cm.getCookie("https://taxi.yandex.ru"),
            cm.getCookie("https://ya.ru"),
        )
    )
}

private val cookieName = Regex("[A-Za-z0-9_.-]+")

// Атрибуты из dev-поля не должны превратиться в куки с именем path/domain.
private val cookieAttrs = setOf("path", "domain", "expires", "max-age", "secure", "httponly", "samesite")

/** Возвращает сохранённую cookie в WebView: капчу можно пройти без логина и пароля. */
private fun restoreCookies(cookie: String) {
    if (cookie.isBlank()) return
    val cm = CookieManager.getInstance()
    var set = 0
    for (part in cookie.split(';')) {
        val eq = part.indexOf('=')
        if (eq <= 0) continue
        val name = part.substring(0, eq).trim()
        val value = part.substring(eq + 1).trim()
        if (!cookieName.matches(name) || name.lowercase() in cookieAttrs || value.isEmpty()) continue
        // HttpOnly только для сессионных: остальные куки читает JS страницы, включая капчу.
        val httpOnly = if (name == "Session_id" || name == "sessionid2") "; HttpOnly" else ""
        cm.setCookie("https://yandex.ru", "$name=$value; domain=.yandex.ru; path=/; Secure$httpOnly")
        set++
    }
    cm.flush()
    Log.info("auth", "restore: set=$set, session=${Cookies.hasSession(cookie)}")
}

private fun isTaxiHost(url: String): Boolean {
    val host = runCatching { Uri.parse(url).host }.getOrNull()?.lowercase() ?: return false
    return host == "taxi.yandex.ru" || host.endsWith(".taxi.yandex.ru")
}

/** Опросами забирает сырой JSON сессии, userId разбирает Kotlin — один формат на тестах и в проде. */
private suspend fun captureUserId(web: WebView): String? {
    repeat(30) {
        val raw = withContext(Dispatchers.Main) {
            // У уничтоженного WebView колбэк может не прийти: не держим вход вечно.
            withTimeoutOrNull(2000) {
                suspendCancellableCoroutine<String?> { cont ->
                    web.evaluateJavascript(UID_JS) { value -> if (cont.isActive) cont.resume(value) }
                }
            }
        }
        val json = runCatching { JSONTokener(raw.orEmpty()).nextValue() as? String }.getOrNull()
        json?.let { Cookies.userIdFrom(it) }?.let { return it }
        delay(700)
    }
    return null
}

private val UID_JS = """
(function () {
  function hit(s) {
    s = String(s);
    if (!s) return null;
    var direct = /"userId"\s*:\s*"[0-9a-fA-F]{32}"/;
    var escaped = /\\"userId\\"\s*:\s*\\"[0-9a-fA-F]{32}\\"/;
    return direct.test(s) || escaped.test(s) ? s : null;
  }
  if (window.__kefaRaw) return window.__kefaRaw;
  try {
    for (var i = 0; i < localStorage.length; i++) {
      var h = hit(localStorage.getItem(localStorage.key(i)) || "");
      if (h) { window.__kefaRaw = h; return h; }
    }
  } catch (e) {}
  try {
    var req = indexedDB.open("turboapp-taxi");
    req.onsuccess = function () {
      var db = req.result, names = db.objectStoreNames, left = names.length + 1;
      function done() { if (--left <= 0) { try { db.close(); } catch (e) {} } }
      for (var i = 0; i < names.length; i++) (function (name) {
        try {
          var all = db.transaction(name, "readonly").objectStore(name).getAll();
          all.onsuccess = function () {
            try {
              var rows = all.result || [];
              for (var j = 0; j < rows.length; j++) {
                var h = hit(JSON.stringify(rows[j]));
                if (h && !window.__kefaRaw) { window.__kefaRaw = h; break; }
              }
            } catch (e) {}
            done();
          };
          all.onerror = done;
        } catch (e) { done(); }
      })(names[i]);
      done();
    };
    req.onerror = function () {};
  } catch (e) {}
  return window.__kefaRaw || "";
})();
""".trimIndent()
