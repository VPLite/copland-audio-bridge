# Copland Audio Bridge (Android)

Мінімальний Android-додаток (Kotlin, Android 10–15 / API 29–35), який захоплює внутрішній звук телефону через `AudioPlaybackCapture`, рахує FFT + осцилограму й транслює JSON на локальний WebSocket `ws://127.0.0.1:8765` для віджета `05-copland-clock.owl`.

## Формат повідомлень

```json
{"level":0.420,"bass":0.680,"mid":0.310,"high":0.180,"wave":[-0.120,0.040,...]}
```

- `level`, `bass` (~40–250 Гц), `mid` (~250–2500 Гц), `high` (~2500–12000 Гц): згладжені значення (швидка атака, плавний спад).
- `wave`: 64 пікові семпли в діапазоні `-1..1`.
- Повідомлення шлються лише коли підключений хоча б один клієнт.

## Як зібрати APK

### Спосіб 1: GitHub Actions (без Android Studio)
1. Створи порожній репозиторій на GitHub.
2. Завантаж вміст папки `copland-audio-bridge` (разом із `.github/workflows/build-apk.yml`).
3. Перейди у вкладку **Actions** → дочекайся завершення `Build Android APK` (або запусти вручну через `workflow_dispatch`).
4. Скачай артефакт `copland-audio-bridge-debug` → всередині буде `app-debug.apk`.
5. Встанови APK на телефон.

### Спосіб 2: Android Studio
1. Відкрий папку `copland-audio-bridge` у Android Studio (JDK 17, Android SDK 35).
2. Запусти **Build → Build Bundle(s) / APK(s) → Build APK(s)**.

## Як користуватись
1. Відкрий **Copland Audio Bridge**.
2. Натисни **START BRIDGE**, надай дозвіл `RECORD_AUDIO` (та сповіщення на Android 13+) і підтверди системний діалог захоплення аудіо.
3. Запусти музику — на головному екрані у віджеті `copland-clock` має з’явитись `SIG:AUDIO · LIVE` замість `SIG:AUDIO · LRC`, і лінія реагуватиме на справжній звук.
4. Для зупинки натисни **STOP BRIDGE** у додатку або **STOP** у сповіщенні.

## Батарея
Запис звуку не дає телефону заснути, тому він працює лише тоді, коли ввімкнено екран, щось грає і видно шпалери або під'єднано віджет. Решту часу він на паузі, повторного дозволу не треба.

## Шпалери в Omalauncher
Omalauncher закриває живі шпалери Android своїм фоном, тому Copland є і як його власні шпалери: `omalauncher/wallpaper-copland.owl` (потрібен Android 13). Вони не записують звук: знають лише, чи грає музика, і б'ються у вигаданому ритмі.
1. Поклади файл у `~/.config/omalauncher/widgets/` у терміналі лаунчера.
2. Вибери його в settings › style › wallpaper.

## Обмеження Android
- Потрібен Android 10 (API 29) або новіше.
- Додатки з `ALLOW_CAPTURE_BY_NONE` (деякі DRM-стріми) можуть віддавати тишу — це обмеження самої ОС.
- На Android 14+ не можна викликати `getMediaProjection` до запуску foreground service з типом `mediaProjection` — у `AudioBridgeService` цей порядок уже враховано.
