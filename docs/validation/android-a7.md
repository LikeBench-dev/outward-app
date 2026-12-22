# A7 — локальная Android beta: упаковка и обновление

Дата: 2026-11-08. Ограничение приёмки: сборка и выделенный эмулятор, без телефона и без магазинов приложений. По согласованию создан отдельный **локальный тестовый ключ**, который не является окончательной подписью публичных выпусков.

Результат: локальная часть подготовки beta проверена. Это не публичный RC и не закрытие аппаратных критериев A6/A7. Ничего не опубликовано в GitHub Releases или магазинах, удалённый CI не запускался.

## Кандидат и происхождение

| Поле | Значение |
|---|---|
| Версия / package | `0.1.0-beta01` / code `2` / `app.outward.android` |
| APK | `installer-output/android/Outward-Android-0.1.0-beta01-LOCAL-TEST-beta.apk` |
| Размер | 95 624 030 байт |
| SHA256 | `3316c4a5bedab030bff40c5a60c76ec3664bca4e2a00bf9c611dbf1b24846261` |
| Android | min 29, target/compile 36; исполнение проверено на API 35 x86_64 |
| ABI | `arm64-v8a`, `x86_64` |
| Native | sing-box `1.13.14`, commit `25a600db24f7680ad9806ce5427bd0ab8afe1114` |
| AAR SHA256 | `ffd45aa0fe6e2a9c02520d9bab88dbed68f9cddb4f26628029089e1d0e68b7dd` |
| Toolchain | JDK 21.0.13+9, Gradle 8.13, AGP 8.13.2, Kotlin 2.2.21, Go 1.25.11, gomobile 0.1.12, NDK 28.0.13004108 |

libbox заново собран из проверенного чистого checkout закреплённого commit. Скрипт записывает `libbox.aar.build.json`; упаковщик beta сверяет SHA AAR, сохраняет APK/SHA и `.apk.build.json`. Последний фиксирует исходный git HEAD **и наличие незакоммиченных изменений**: данный кандидат нельзя воспроизвести только из старого HEAD без текущего дерева Android. Побитовая воспроизводимость независимой сборкой не проверялась.

## Выполненные проверки

| Проверка | Результат |
|---|---|
| `build-android.ps1 -Beta` | PASS: core test, app/test APK, lint; 58 JVM-тестов, 11 синтетических конфигураций приняты host sing-box |
| Android lint beta | 0 ошибок, 20 предупреждений: среди них обновления зависимостей и рекомендации KTX; это не заявление об отсутствии всех замечаний |
| `check-beta-apk.py` | PASS: apksigner v2, два ABI, четыре `.so`, ZIP-проверка и ELF LOAD alignment ≥16 КБ; ключей/конфигурации подписи в APK нет |
| `BetaPackageTest` на установленной beta | PASS: версия, native version, `debuggable=false`, `allowBackup=false`, HTTP запрещён, scanner/widget private, только MainActivity экспортирована из Activity; VPN-service защищён BIND_VPN_SERVICE; нет разрешения установки пакетов/опроса всех приложений/exact alarm |
| Регрессия storage на beta | PASS: 4 `ProfileStoreTest` плюс повторный package test, `OK (5 tests)`; миграция, tamper/future preservation, CRUD/ревизии и конкурентные записи |
| Сборка без beta signer | `:app:preBetaBuild` отклонён явным guard; fallback debug-подписи отсутствует |
| Workflow | actionlint 1.7.12: PASS; PowerShell/Python синтаксис проверен локально; удалённый запуск GitHub Actions остаётся непроверенным |

`useLegacyPackaging=true` упаковывает native `.so` сжатыми; ZIP-проверка сама по себе не доказывает совместимость ELF. Отдельно разобраны LOAD-сегменты всех четырёх ELF64. Запуск на системе со страницами 16 КБ **не выполнялся**. [Требования Android к страницам памяти](https://developer.android.com/guide/practices/page-sizes).

## Настоящее обновление A6 → beta

Сохранён оригинальный APK A6, code 1 / `0.1.0-alpha01`, SHA256 `35b29f51e5ae28087c7bbb2030207147ade3a0d4af8ce0c3aab09ffc001eb001`. Для стенда он переподписан тестовым beta-ключом, без изменения DEX/ресурсов приложения. Между установкой A6 и кандидата используется **`adb install -r` без удаления приложения**. Сброс пакета выполняется только между независимыми сценариями, на проверенном по имени `Outward_API35`.

`UpgradeFixtureTest` подготавливает данные внутри настоящей A6 и проверяет их уже внутри beta. В ожидаемом манифесте теста нет исходных профилей: только идентификаторы, метаданные и хеши. Проверены:

| Вход A6 | После установки beta |
|---|---|
| Два профиля SS/WG, выбранный SS после редактирования | Сохранены UID и доступ к Keystore, ID, порядок, имена, ревизии, страна, исходники по SHA256 и выбранный ID |
| Настройки dark/en/свой DNS, два месячных итога трафика | Значения сохранены |
| Настоящий AES-GCM файл schema 1 | Атомарно прочитан/мигрирован в schema 2 с тем же ключом и выбранным профилем |
| Изменён последний байт ciphertext | `STORAGE_INVALID`, файл не изменён |
| Неизвестный номер формата | `STORAGE_VERSION`, файл не изменён |
| Удалён Keystore-ключ при существующем файле | `STORAGE_KEY_UNAVAILABLE`, файл не заменён новым хранилищем |
| Установка beta с другим сертификатом | Android `INSTALL_FAILED_UPDATE_INCOMPATIBLE`; версия 1 и данные сохранены |
| Откат beta → code 1 без downgrade-флага | Android `INSTALL_FAILED_VERSION_DOWNGRADE`; версия 2 и данные сохранены |

При проверках обновление не создавало Android VPN. Оригинальная A6 с debug-подписью **не обновляется** этим новым тестовым ключом; переподпись baseline нужна только для контролируемой проверки данных. Совместимая подпись требуется для обычного обновления Android. [Официальная документация подписи](https://developer.android.com/studio/publish/app-signing).

Матрица обновления проводилась с выключенным VPN. Обновление при активном соединении, OEM-перенос данных и отказ записи миграции во время реального package update отдельно не приняты. Успешная атомарная миграция и сохранение байтов при отказе чтения дополнительно проверены storage-тестами; fault injection сбоя записи здесь не выполнялся.

## Трафик на установленной beta

`smoke-emulator.py --beta --protocol ...` устанавливает non-debuggable APK и подписанный тем же тестовым ключом instrumentation APK. HTTP-маркер читается тестовым raw socket, поэтому production cleartext policy не ослабляется. Контролируемый sing-box перенаправляет TEST-NET адрес только на собственные loopback TCP/UDP/DNS серверы; маршруты и DNS Windows не меняются.

| Протокол | TCP-маркер | UDP-маркер | Профильный DNS |
|---|---:|---:|---|
| Shadowsocks AES-128-GCM | 1 | 1 | не отдельный сценарий |
| VLESS Reality Vision | 1 | 1 | не отдельный сценарий |
| WireGuard | 2 | 1 | 1 успешный private-hostname запрос, 7 DNS запросов, 0 ошибок marker resolver |

На каждом протоколе также прошли проверка зашифрованных профилей, активный снимок при изменении выбора, start/stop/restart через настоящий `RemoteViews`/immutable `PendingIntent` из фона, подключение выбранного альтернативного профиля, неверные реквизиты, retry, cancel на проверке, native counters/HTTPS latency, ноль TUN FD и отсутствие Android VPN после остановки. Маркер после отключения напрямую недоступен.

Это компонентные нажатия RemoteViews; полноценные нажатия двух виджетов Pixel Launcher, process death, reboot и Force Stop подтверждены ранее в [A5](android-a5.md)/[A6](android-a6.md) на debug. Они не переименованы в новую beta-проверку. Расширенные `--launcher`/`--network` сценарии пока требуют debug APK и не принимают `--beta`.

## CI, данные и будущий выпуск

Workflow сохраняет JVM job на Ubuntu и добавляет Windows job: закреплённый native build → временный test signer → beta/core/lint → подпись/выравнивание. Новая beta job **не выгружает артефакты**. APK, AAR, signing.json и private key не публикуются. Автоматическая проверка безопасности отклонила первоначальное добавление загрузки отчётов/сведений о сертификате в GitHub Actions как отдельно не согласованную передачу; в итоговой beta job эта загрузка отсутствует. Существующая core job не менялась в части своих отчётов.

[BETA.md](../../mobile/android/BETA.md) описывает сборку, ручную установку/обновление, хранение, камеру/QR, DNS, внешние HTTPS-проверки и удаление данных. Добавлены explicit backup и device-transfer exclusions. Это описание фактического поведения, не обещание отсутствия логов у VPN/DNS/проверочных серверов. Локально сохранены Go module inventory и Gradle runtime tree; это ещё не полный лицензионный комплект или SBOM.

До публичного распространения остаются: решение по root PolyForm Noncommercial / native GPL-3.0-or-later и условиям зависимостей, соответствующие исходники/notices, постоянная подпись и канал. Лицензии проекта не менялись. Публикация в магазинах не планировалась и не выполнялась.

## Доказательства и оставшиеся границы

Локальные сырые результаты в игнорируемой `.tools/android/`: `a7-build.log`, `a7-libbox.log`, `a7-actionlint.log`, `a7-no-signer.log`, `beta-update/{result.json,instrumentation.log}`, `beta-package/{result.json,signature.txt,zipalign.txt,go-modules.json,gradle-runtime-dependencies.txt}`, `beta-smoke/{ss,reality,wireguard}/{result.json,instrumentation.log}`. Пароли/источники синтетического сервера остаются в игнорируемом runtime и не копируются в отчёт или сборку.

Ключи, APK, кэши, native AAR и provenance игнорируются Git; `.gitignore` дополнен правилом для provenance AAR. `release-notes.md`, README, план и обзор обновлены. После прогонов синтетические профили удалены fixture-проверкой без запуска VPN.

Сохраняются ограничения [A6](android-a6.md): аппаратные ARM64/камера/TalkBack/OEM/launcher, реальные сети и IPv6-only/NAT64, батарея, длительный сон и 8-часовой/30-минутный прогон не приняты. 100 start/stop и измерения ресурсов относятся к A6 debug, не к новой beta. При смене IP WireGuard peer требуется явное переподключение. На эмуляторе не найдено блокирующих дефектов проверенных сценариев; это не закрывает перечисленные проверки.
