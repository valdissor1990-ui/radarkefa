package ru.kefa.app

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONTokener
import ru.kefa.core.ApiError
import ru.kefa.core.Config
import ru.kefa.core.Yandex
import kotlin.coroutines.resume

/**
 * Вход в личный аккаунт Яндекса через WebView под фича-флагом.
 * Cookie извлекается, шифруется в Store и сразу стирается из CookieManager.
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
            LoginWeb(restore, onDone)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginWeb(restore: Boolean, onDone: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Загружаю Яндекс…") }
    var busy by remember { mutableStateOf(false) }
    val web = remember {
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            if (restore) restoreCookies(Store.cookie)
        }
    }
    DisposableEffect(Unit) { onDispose { web.destroy() } }
    Column(Modifier.fillMaxSize()) {
        Text(status, fontSize = 12.sp, color = Color(0xFFFFB74D), modifier = Modifier.padding(12.dp))
        AndroidView(factory = { web }, modifier = Modifier.weight(1f))
    }
    LaunchedEffect(Unit) {
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (busy || !url.contains("taxi.yandex.")) return
                busy = true
                scope.launch {
                    try {
                        val cookie = readCookies()
                        val names = Cookies.names(cookie)
                        // Чекпоинт httpOnly: без Session_id вход не сохраняем.
                        Log.info("auth", "cookie: count=${names.size}, session=${Cookies.hasSession(cookie)}")
                        if (!Cookies.hasSession(cookie)) {
                            status = "CookieManager не отдал Session_id (httpOnly). Вход не сохранён — сообщите этот текст разработчику."
                            Log.warn("auth", "session cookie missing")
                            return@launch
                        }
                        status = "Извлекаю сессию…"
                        val uid = captureUserId(view)
                        if (uid == null) {
                            status = "Не нашёл userId в сессии Яндекса. Откройте taxi.yandex.ru ещё раз или войдите заново."
                            Log.warn("auth", "userId not found in redux")
                            return@launch
                        }
                        Store.cookie = cookie
                        if (Store.cookie != cookie) {
                            status = "Не удалось сохранить cookie в хранилище устройства."
                            Log.warn("auth", "cookie seal failed")
                            return@launch
                        }
                        Store.userId = uid
                        if (!Store.localReady) {
                            status = "Не удалось сохранить cookie в хранилище устройства."
                            Log.warn("auth", "store not ready after save")
                            return@launch
                        }
                        status = "Проверяю сессию…"
                        val check = withContext(Dispatchers.IO) {
                            runCatching {
                                Yandex.routestats(Store.cookie, Store.userId, Config.zones[0].lat, Config.zones[0].lon).size
                            }
                        }
                        Log.info("auth", "saved: check=${check.isSuccess}, code=${(check.exceptionOrNull() as? ApiError)?.code ?: 0}")
                        clearWeb()
                        onDone(
                            check.fold(
                                { "Сессия сохранена, тарифов: $it" },
                                { e ->
                                    when {
                                        (e as? ApiError)?.code == 401 || (e as? ApiError)?.code == 403 ->
                                            "Сессия сохранена, но Яндекс её не принял (${e.message}). Попробуйте войти заново."
                                        e.message?.contains("captcha") == true ->
                                            "Сессия сохранена, Яндекс просит капчу. Откройте «Восстановить сессию» и пройдите её."
                                        else -> "Сессия сохранена, проверка не прошла: ${e.message}"
                                    }
                                },
                            )
                        )
                    } finally {
                        busy = false
                    }
                }
            }
        }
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

/** Возвращает сохранённую cookie в WebView: капчу можно пройти без логина и пароля. */
private fun restoreCookies(cookie: String) {
    if (cookie.isBlank()) return
    val cm = CookieManager.getInstance()
    for (part in cookie.split(';')) {
        val kv = part.trim()
        if (kv.isEmpty() || !kv.contains('=')) continue
        cm.setCookie("https://yandex.ru", "$kv; domain=.yandex.ru; path=/; HttpOnly; Secure")
    }
    cm.flush()
    Log.info("auth", "restore: cookie=${Cookies.names(cookie).size}, session=${Cookies.hasSession(cookie)}")
}

private fun clearWeb() {
    val cm = CookieManager.getInstance()
    cm.removeAllCookies {
        cm.flush()
        Log.info("auth", "webview cookies cleared")
    }
}

/** Опросами забирает userId, который страница кладёт в IndexedDB/Redux асинхронно. */
private suspend fun captureUserId(web: WebView): String? {
    repeat(30) {
        val raw = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<String?> { cont ->
                web.evaluateJavascript(UID_JS) { value -> cont.resume(value) }
            }
        }
        val parsed = runCatching { (JSONTokener(raw.orEmpty()).nextValue() as? String) }.getOrNull()
        if (Cookies.isUserId(parsed)) return parsed!!.lowercase()
        delay(700)
    }
    return null
}

private val UID_JS = """
(function () {
  function find(s) {
    var m = String(s).match(/"userId"\s*:\s*"([0-9a-fA-F]{32})"/);
    return m ? m[1].toLowerCase() : null;
  }
  if (window.__kefaUid) return window.__kefaUid;
  try {
    for (var i = 0; i < localStorage.length; i++) {
      var u = find(localStorage.getItem(localStorage.key(i)) || "");
      if (u) { window.__kefaUid = u; return u; }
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
                var u = find(JSON.stringify(rows[j]));
                if (u && !window.__kefaUid) { window.__kefaUid = u; break; }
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
  return window.__kefaUid || "";
})();
""".trimIndent()
