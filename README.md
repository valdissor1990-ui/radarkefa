# Кэф — приложение водителя

Тонкий Android-клиент: показывает надбавку в рублях в точке водителя, по 4 направлениям в радиусе 1 км и по якорям города. Ходит на наш сервер, умеет обновляться без Google Play.
Cookie служебного аккаунта и база живут на сервере (`../kefa-analysis/proto`); cookie личного аккаунта водителя — только на телефоне, в AES-GCM на AndroidKeyStore.

## Сборка

Нужны JDK 21 (из Android Studio) и Android SDK 36.

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :dispatch:assembleDebug
.\gradlew.bat :core:test
```

Адрес сервера задаётся при сборке: `-PKEFA_BASE_URL=https://kefa.example.com`.
WebView-вход в личный аккаунт Яндекса скрыт фича-флагом: `-PKEFA_WEBVIEW_LOGIN=true` (по умолчанию выключен).
В debug-сборке разрешён cleartext (`app/src/debug/AndroidManifest.xml`) — для эмулятора `http://10.0.2.2:18081`.
Release cleartext не разрешает: нужен HTTPS (Cloudflare Tunnel).

## Release и подпись

Ключ лежит в `keystore/kefa-release.jks`, пароли — в `keystore.properties` (оба в `.gitignore`).
Если файла паролей нет, release соберётся без подписи.

```powershell
.\gradlew.bat :app:assembleRelease -PVERSION_CODE=2 -PVERSION_NAME=1.0.1
```

R8 включён: release APK ~1,6 МБ, mapping в `app/build/outputs/mapping/release/`.
Сертификат SHA-256: `36FB502E56F92456CAF4C3333B62C39174C562F4406D488E2588DDCC8DF892C9`.

## OTA

1. Собрать APK с бо́льшим `VERSION_CODE` и положить в `kefa-analysis/proto/data/ota/`.
2. Опубликовать: `POST /api/admin/publish` с `x-admin-token` и `{versionCode, versionName, file, notes, mandatory}`.
3. Приложение видит манифест `GET /api/app/latest`, качает APK, проверяет SHA-256 и подпись (та же, что у установленного), затем открывает системный установщик.

Проверено на эмуляторе: обновление v7 → v8 устанавливается; APK с чужим ключом отклоняется с `apk signed by another key`.
Debug и release подписаны разными ключами, поэтому обновлять debug-сборку release-сборкой нельзя — ставить нужно ту же линейку.

## Что внутри

- `MainActivity.kt` — экраны «Кэфы», «Логи», «Настройки», OTA-баннер. На «Кэфах» сверху блок «Рядом»: «Здесь» и 4 направления (С/В/Ю/З) на 1 км, ниже — обзор по якорям. Крупно показываются рубли: «+45 ₽ к заказу», множитель в UI не выводится.
- `Loc.kt` — точка водителя без Google Play Services: последняя известная или разовый запрос по кнопке «Я здесь». Координаты не сохраняются.
- `Sync.kt` — один цикл: регистрация, снимок, команды (`collect_logs`, `refresh`), автоотправка после краша.
- `Api.kt` — контракты, HMAC команд, повторная регистрация при 401 (сервер потерял устройство).
- `Workers.kt` — периодическая синхронизация и проверка OTA.
- `Log.kt` — кольцевой лог без координат и cookie; `Security.kt` — проверка подписи при старте.
- `Updater.kt` — скачивание, SHA-256, сверка сертификата, установка через FileProvider.

Разрешения `ACCESS_FINE_LOCATION`/`ACCESS_COARSE_LOCATION` нужны только для кнопки «Я здесь» и запроса `/api/at`; без разрешения приложение показывает якоря.

Серверные эндпоинты, лимиты и приватность — в `../kefa-analysis/proto/README.md` и `docs/ARCHITECTURE.md`.
