# AriGram Android

Независимый клиент на базе Telegram Android 13.2.2, слой API и сетевой стек взяты из закреплённого upstream. Исходный архив совпадает с соответствующим деревом GitHub по всем 14 160 Git-блобам. Применённые изменения видны в [патче](patches/arigram.patch). Лицензия GPLv2 сохранена.

## Сборка

В Linux или GitHub Actions установите JDK 17 или 21, SDK 36, Build Tools 35.0.0 и 36.0.0, NDK 27.2.12479018 и CMake 3.22.1. Gradle Wrapper использует Gradle 8.13. Архив исходников не включает 21 подмодуль. Загрузите закреплённые версии командой:

```bash
bash checkout-upstream.sh upstream --submodules
```

Зарегистрируйте отдельное приложение на [my.telegram.org](https://my.telegram.org/apps). Передайте `ARIGRAM_TELEGRAM_API_ID` и `ARIGRAM_TELEGRAM_API_HASH` через переменные окружения. Сборка прямого APK по умолчанию работает без конфигурации Firebase. Если нужен FCM, зарегистрируйте `app.arigram.messenger.web` в собственном Firebase-проекте, поместите его `google-services.json` в `upstream/TMessagesProj_AppStandalone/` и задайте `ARIGRAM_ENABLE_FIREBASE=1`. При сборке без Firebase фоновые уведомления FCM недоступны.

Для тестовой подписи нужен локальный стандартный debug keystore Android. Его можно указать через `ARIGRAM_ANDROID_TEST_KEYSTORE`. Команда debug-сборки создаёт APK для четырёх ABI, включая ARM64.

```bash
cd upstream
bash gradlew :TMessagesProj_AppStandalone:assembleAfatDebug
```

Для распространяемой сборки используйте `:TMessagesProj_AppStandalone:assembleAfatStandalone`. Передайте `ARIGRAM_ANDROID_KEYSTORE`, `ARIGRAM_ANDROID_RELEASE_STORE_PASSWORD`, `ARIGRAM_ANDROID_RELEASE_KEY_ALIAS` и `ARIGRAM_ANDROID_RELEASE_KEY_PASSWORD`. Храните резервную копию ключа подписи отдельно. Для выпуска APK только для ARM64 укажите `ARIGRAM_ANDROID_ARM64_ONLY=1`. При сборке для установки через системный установщик используйте задачу `assembleAfatStandalone` без параметров внедрения Android Studio. Новый ID создаёт отдельную установку. Сетевой вход и обновления подписок требуют проверки на устройстве.

## Раздел AriGram

- **AriVPN** доступен на экране приветствия и в настройках. Импортируйте файл клиентского профиля WireGuard с разрешённого сервера. Выберите область маршрутизации и подтвердите системное разрешение VPN. Профиль хранится в памяти процесса. Вариант с WireGuard требует Android 7.0 или новее.
- **AriPrivacy** показывает состояние кода блокировки, VPN и основных разрешений. Из панели доступны настройки Android, приватности Telegram, уведомлений и список активных устройств.
- **AriGuard** разбирает введённый веб-адрес и вручную введённый подозрительный текст локально. Он показывает структурные признаки риска: запрос пароля или кода входа, подозрительные розыгрыши, предоплату, давление, предложение запустить файл и QR-авторизацию. В обычном чате удерживайте текстовое сообщение и выберите «Проверить сообщение». Текст анализируется на устройстве, и диалог показывает только найденные признаки. В секретных чатах и для защищённых или исчезающих сообщений этот пункт скрыт. Для анализа текста сеть и аккаунт AriGram не требуются. Эвристика не заменяет антивирус и не доказывает безопасность сообщения.

- **AriModeration** доступна в разделе AriGram и через пункт «Проверить по правилам» в меню обычного текстового сообщения. Введите по одной фразе из правил на строку и при необходимости включите проверку приглашений Telegram. Текст и правила проверяются на устройстве.

Для проверки кода с JDK 17 используйте `bash tests/run.sh upstream <путь_к_tunnel.aar>`. Понадобятся Python 3 и Android SDK 36. Используйте `tunnel.aar` версии из `TMessagesProj/build.gradle`. Тесты проверяют профили и маршруты WireGuard, анализ ссылок и сообщений AriGuard, а также правила и приглашения AriModeration. Общий набор `docs/ARISHIELD_TEST_VECTORS.tsv` проверяет совпадение классификаций Android, Windows и Backend.

`ARIGRAM_ANDROID_SHRINK=0` позволяет собрать подписанный Standalone APK с ограниченной памятью, отключив минификацию и сокращение ресурсов. Параметр увеличивает размер APK.

GitHub Actions проверяет патч на pull request. Для ручной тестовой сборки задайте секреты `ARIGRAM_TELEGRAM_API_ID` и `ARIGRAM_TELEGRAM_API_HASH` в окружении репозитория `native-build`. Если нужны уведомления FCM, добавьте `ARIGRAM_GOOGLE_SERVICES_JSON`. Запускайте сборку только с доверенной ветки.

## Интерфейс

Фиолетовая тема в меню дополнительных действий настроек. Снимок диагностики подключения открывается из настроек и с экрана прокси, который доступен до входа. Диагностика локально читает тип сети, наличие VPN-транспорта и результат системной проверки интернета. Ссылка открывает системные настройки VPN.

## Кабинет AriGram

Перед сборкой укажите `ARIGRAM_SERVICE_ORIGIN` в окружении. Например, `https://test.example.com` после настройки своего стенда. Используйте адрес без пути, завершающего слеша или порта. В приложении откройте «Настройки → AriGram → Аккаунт и инструменты AriGram». Кабинет открывается в системном браузере.

Скрипт подготовки исходников применяет [патч кабинета](patches/account-tools.patch) после основного патча AriGram.

В GitHub Actions адрес кабинета передаётся через переменную среды `ARIGRAM_SERVICE_ORIGIN` в окружении `native-build`. Запуск сборки кандидата доступен вручную или при загрузке коммита с отметкой `[native-build]` в рабочую ветку. Перед запуском компилятора Actions проверяет наличие параметров зарегистрированного приложения Telegram.

Ручной запуск workflow из ветки `feature/android` принимает варианты `debug`, `pilot` и `standalone`. Для `standalone` задайте HTTPS-адрес кабинета и секреты `ARIGRAM_ANDROID_KEYSTORE_B64`, `ARIGRAM_ANDROID_RELEASE_STORE_PASSWORD`, `ARIGRAM_ANDROID_RELEASE_KEY_ALIAS` и `ARIGRAM_ANDROID_RELEASE_KEY_PASSWORD`. Используйте ключ предыдущего выпуска для обновления уже установленных копий. Actions проверяет подпись, пакет и наличие нативных библиотек Telegram и WireGuard для ARM64 и ARM32, затем формирует SHA-256.

Режим `pilot` собирает отдельный ARM64 APK с пакетом `app.arigram.messenger.web.pilot`. Он устанавливается рядом с обычным AriGram. В пилоте адрес HTTPS можно выбрать из пункта «Аккаунт и инструменты AriGram». CI помещает проверенный промежуточный APK в приватные артефакты. Подпись пилотным ключом выполняется после скачивания.


## AriShield dashboard

The Settings > AriShield dashboard lists implemented, partial, and planned controls. It intentionally does not present OCR, QR-image decoding, or APK/EXE scanning as active until those features have passed their own tests.
