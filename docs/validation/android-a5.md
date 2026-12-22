# Android A5 — виджет 1×1

Дата: 7 ноября 2026 года. Проверка на собственном Android Emulator API 35 x86_64/WHPX с Pixel Launcher. Физический телефон по договорённости пока не используется. iOS исключена.

## Поведение

Виджет занимает одну ячейку launcher. Внутри только power-иконка: серая при отключении, зелёная с лёгкой зелёной подложкой после успешной проверки соединения. Нет названия, профиля, таймера или трафика внутри виджета. Одна ячейка не означает одинаковые ширину и высоту в пикселях: их задаёт сетка launcher.

Подключение и проверка показаны нейтральным статичным вариантом power-глифа, ошибка — warning-вариантом. При остановке нажатие отключено и старый click listener явно удаляется. Статичные состояния не требуют анимации и не зависят от Reduce Motion. Светлая/тёмная/системная тема поддерживаются; зелёный сохраняет согласованное значение. Системная смена day/night учитывается RemoteViews API 31+, без секундного polling.

Доступное имя сообщает Outward, состояние, фактический/выбранный профиль и действие на RU/EN. Контрол — нативный ImageButton с областью не менее 48 dp, системной формой углов и ripple. Для API 29 есть отдельные размеры provider, для API 31+ — targetCellWidth/Height=1 и previewLayout. Секретов в PendingIntent нет.

## Команды и жизненный цикл

Нажатие выражает явное намерение CONNECT или TURN_OFF. PendingIntent имеет отдельную неизменяемую identity с epoch/поколением; старый объект не переписывается через UPDATE_CURRENT в противоположное действие. Старое CONNECT не отключает новую сессию; старое TURN_OFF не включает VPN.

Обработка начинается в приватном AppWidgetProvider через явный immutable broadcast. Короткая очередь с goAsync проверяет фактическое состояние и команду; только допустимый CONNECT запускает VpnService/FGS. Устаревшее нажатие обновляет виджет, не создавая ненужную foreground-службу. Служба повторно проверяет поколение перед принятием команды. Изменение выбранного профиля не меняет активный снимок VPN.

Для обычного холодного запуска CONNECT использует одноразовый локальный токен в noBackup/widget-command.json. Файл содержит только epoch, generation и случайный ticket; не хранит исходник, имя, адрес сервера или сохранённый флаг «VPN работает». Токен проверяется/расходуется атомарно под блокировкой. Новый старт и принятая остановка инвалидируют старое разрешение. Никакого подключения по таймеру или при чтении файла не происходит.

Все копии обновляются вместе, включая добавление второй копии и изменение её параметров. Чтение профилей/шифрование и сборка RemoteViews выполняются вне main thread. Промежуточный render не публикуется, если состояние уже изменилось. Виджет не держит libbox. При отказе фонового запуска следующему осознанному нажатию предлагается прямое открытие приложения.

Без профиля виджет открывает редактор; без VPN-разрешения — объяснение и обычный системный сценарий разрешения. Открытый черновик не заменяется. Во время чтения выбранного профиля служба удерживает собственный request token: запоздалая команда не отменяет новый запрос через смену startId, остановка отменяет его явно.

При нормальном закрытии Activity VPN продолжает работать. При аварийной смерти процесса ОС убирает VPN, а launcher может сохранить последний зелёный кадр. Первое нажатие на такой старый TURN_OFF только сверяет состояние и обновляет серый виджет; следующее подключает выбранный профиль. Мгновенное обновление картинки после произвольного SIGKILL без событий ОС не заявлено. Boot/package-replaced обновляют представление после доступности приложения, не включают VPN автоматически.

Android 15 при системном Force Stop отменяет PendingIntent и отключает виджеты до следующего явного запуска приложения. Это отдельное действие ОС, не обычное закрытие экрана. [Документация Android](https://developer.android.com/about/versions/15/behavior-changes-all#stopped-state). Launcher/FGS-переходы основаны на [исключении для действия пользователя на виджете](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start) и [RemoteViews day/night API](https://developer.android.com/reference/android/widget/RemoteViews).

## Самопроверка

| Проверка | Результат |
|---|---|
| Kotlin/JVM | 45 тестов, 0 ошибок |
| Общий WG-контракт | 9 fixtures |
| sing-box 1.13.14 check | 11 конфигураций приняты |
| Debug APK / test APK | Собраны |
| lintDebug | 0 ошибок, 21 предупреждение |
| Основной Android UI/storage/import набор | 11 тестов прошли |
| Адаптивные UI-прогоны | По 1 тесту: компактный экран с текстом 200%, альбомная ориентация |
| WidgetStateTest | 2 теста прошли: токен, состояния, доступность, очистка click listener и отсутствие стартового токена у активной сессии |
| Shadowsocks TUN | PASS: TCP=1 / UDP=1 |
| VLESS Reality Vision TUN | PASS: TCP=1 / UDP=1 |
| WireGuard TUN | PASS: TCP=2 / UDP=1 / private DNS=1 |
| Настоящий Pixel Launcher | Две копии 1×1; отдельный сценарий TCP=3 / UDP=3 |

Стандартные сетевые прогоны подтверждают неверные credentials, cleanup/отсутствие TUN FD и VPN-сети после остановки, snapshot выбранного профиля, повтор после ошибки и отмену. Дополнительно удерживается очередь чтения профиля, доставляется запоздалая команда и проверяется успешный исходный старт; сохранённый старый CONNECT PendingIntent после подключения не выключает VPN.

Положительная native-метрика ожидается до пяти секунд: первый status frame может уже иметь trafficAvailable=true при нулевых totals. Это ожидание данных реального счётчика, не подстановка значения. Все три протокола прошли проверку после исправления слишком раннего assert.

Предупреждения lint: закреплённые версии зависимостей, data extraction rules, ориентация сканера, applicationContext в процессе, рекомендации KTX и неиспользуемый ресурс. Widget-атрибуты API 31 вынесены в соответствующую версию provider XML. Проект не объявляется полностью свободным от предупреждений.

В ходе приёмки исправлены общий изменяемый PendingIntent, отказ первого cold tap, рассинхронизация копий при добавлении второй, завершение foreground-службы без handshake на устаревшем нажатии и зависимость загрузки профиля от последнего startId. Фактический Android transport имеет вид WIFI|VPN; стенд учитывает набор транспортов, а не требует отдельной строки VPN. Последняя визуальная правка уменьшает padding трёх кнопок импорта: русское «Вставить» теперь помещается без переноса. После неё повторены сборка/lint и UI-матрица; сетевой код после успешных сетевых/launcher-прогонов не менялся.

Стенд различает нативные демонстрации состояний и настоящее подключение из launcher. Локальные результаты: .tools/android/a5-widget-state.log, .tools/android/a4-ui/*.log, .tools/android/emulator-smoke/{ss,reality,wireguard}/result.json и .tools/android/widget-smoke/ss/result.json. Сырые конфиги, одноразовые ключи и логи в git не включаются.

```powershell
.\build-android.ps1 -JavaHome "$PWD\.tools\android\jdk-21.0.13+9"
.\.venv\Scripts\python.exe mobile/android/scripts/smoke-emulator.py --protocol ss --launcher
.\.venv\Scripts\python.exe mobile/android/scripts/check-ui.py
.\.venv\Scripts\python.exe mobile/android/scripts/smoke-emulator.py --protocol ss
.\.venv\Scripts\python.exe mobile/android/scripts/smoke-emulator.py --protocol reality
.\.venv\Scripts\python.exe mobile/android/scripts/smoke-emulator.py --protocol wireguard
```

Launcher-стенд импортирует только синтетический профиль через instrumentation fixture, завершает конфигурирование и убивает собственный процесс приложения. Далее нажимает настоящие элементы Pixel Launcher, проверяет обе копии, Android VPN transport и HTTP/UDP ответы TEST-NET-маркера с локального сервера. Исполняемого debug receiver/provider/API в основном приложении ради стенда нет. TCP-проба держит stdin открытым до ответа, а не завершает соединение вместе с отправкой запроса.

Сценарий разрешён только на выделенном Outward_API35 без личных данных: он очищает его тестовую коллекцию и перезагружает AVD. Физический serial/другой AVD отклоняется до записи fixtures. Штатные start/stop проверяются при launcher на переднем плане и без процесса приложения перед первым нажатием. Смена night mode и текста до 200% не меняет количество копий и смысл состояния; системные настройки восстанавливаются.

## APK

Внутренний Outward-Android-0.1.0-alpha01-debug.apk: 152 146 456 байт. SHA256 сверяется с соседним .apk.sha256:

```text
3eeb203fb0bb68ed4d88d610bb01041e05151a144ff1f3d533f9ab9db83a3145
```

## Нативные снимки

Все 13 PNG — исходные снимки 1080×2340 без ретуши. Состояния fixture показаны в тестовой Activity с поясняющими подписями снаружи контролов; в настоящем виджете текста нет. Launcher-снимки получены во время реального теста локального сервера; названия профилей/страны синтетические. Обои и сторонние иконки принадлежат системному окружению эмулятора.

| Состояние | PNG |
|---|---|
| Две копии, светлый off | [launcher-light-off](assets/android/a5/launcher-light-off.png) |
| Две копии, светлый on | [launcher-light-on](assets/android/a5/launcher-light-on.png) |
| Две копии, тёмный on | [launcher-dark-on](assets/android/a5/launcher-dark-on.png) |
| Две копии, тёмный off | [launcher-dark-off](assets/android/a5/launcher-dark-off.png) |
| Системный текст 200% | [launcher-large-font-off](assets/android/a5/launcher-large-font-off.png) |
| Отсутствует профиль | [profile setup](assets/android/a5/launcher-profile-setup.png) |
| Нет VPN-разрешения | [permission setup](assets/android/a5/launcher-permission-setup.png) |
| Ошибка credentials | [launcher-error](assets/android/a5/launcher-error.png) |
| Подключение/проверка | [launcher-connecting](assets/android/a5/launcher-connecting.png) |
| После перезагрузки | [launcher-after-reboot](assets/android/a5/launcher-after-reboot.png) |
| Force Stop средствами ОС | [system force-stopped](assets/android/a5/launcher-system-force-stopped.png) |
| Все варианты, светлая тестовая демонстрация | [light fixture](assets/android/a5/widget-states-light-fixture.png) |
| Все варианты, тёмная тестовая демонстрация | [dark fixture](assets/android/a5/widget-states-dark-fixture.png) |

Снимки сопоставлены с согласованной спецификацией: одна ячейка, power без внутренних подписей, нейтральные переходы/ошибка, зелёный только on, обе копии в одном состоянии. Root DESIGN.md сохранён; web-detector к RemoteViews не применяется. После испытаний синтетическая коллекция AVD очищена, подтверждено отсутствие VPN-сети, font scale восстановлен в 1.0, night mode — no.

## Ограничения

Физические ARM64, другой производитель/launcher, аппаратный TalkBack, OEM-тонировка и ограничения батареи остаются аппаратной матрицей A6/A7. На Pixel нет универсального режима принудительной монохромной тонировки всех widgets: его прохождение на других launcher не заявлено. Автовосстановление сети, IPv6-only/NAT64 и длительные прогоны — A6. Публичные подпись/лицензии/публикация — A7. Always-on не заявлен.

Сборка остаётся внутренней debug-альфой в installer-output/android. Git commit/push, GitHub Release, установка Windows-службы и изменение маршрутов Windows не выполнялись. Существующие .gitignore покрывают AAR, SDK, build/cache, локальные ключи, логи и APK; документы и выбранные PNG остаются версионируемыми.
