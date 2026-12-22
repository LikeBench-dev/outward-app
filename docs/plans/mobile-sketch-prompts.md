# Запросы для Android-эскизов Outward App

Дата: 7 ноября 2026 года. Итоговый объём — только Android, включая домашний виджет 1×1. Генерация/редактирование выполнены встроенным инструментом image_gen.imagegen, без CLI/API-скриптов.

Итоговые артефакты:

- assets/mobile-unified-ui.png — отключено, подключено, профили, настройки.
- assets/mobile-flows-widget.png — импорт, подготовка соединения, ошибка, виджет 1×1 в сером и зелёном состояниях.

Визуальные референсы — промежуточные эскизы из истории генерации. Они заменены итоговыми Android-изображениями и не являются действующей спецификацией. Демонстрационные данные не содержат настоящих ключей/паролей. PNG показывают концепцию, не скриншоты готового приложения.

## 1. Основные экраны Android

Edit this Outward board for an ANDROID-ONLY project. Preserve the excellent light Graphite iPhone-like APPLICATION VISUAL STYLE, but now EVERY phone is Android: Android system status bars with centered punch-hole and Android bottom gesture bar, no Dynamic Island, no Apple/iOS names anywhere. Keep board size and four complete portrait devices side by side. Change board title to "Outward · Android". Subtitle "Концепция · демонстрационные данные". Phone labels OUTSIDE phones, left to right: "Отключено", "Подключено", "Профили", "Настройки".
Do NOT add any large title inside the phones. No Outward app-name header, no Profiles/Settings heading inside a screen. No dot next to connection status.
Phone1: main disconnected: modest "Не подключено", subtitle "VPN для устройства", gray outlined central power icon circle, action "Подключить", same Netherlands row "Нидерланды · 01" "VLESS · Reality"; stats "Сессия" value "—", "За месяц" value "2,4 ГБ". Bottom tabs "Подключение", "Профили", "Настройки", first selected. Monthly cumulative remains available when disconnected.
Phone2: keep existing connected main composition: text "Подключено" WITHOUT dot, green outlined power circle, neutral outlined "Отключить", Netherlands row, "Сессия" "00:18:42", "За месяц" "2,4 ГБ", "Проверка связи · 84 мс". First tab selected.
Phone3: keep existing profiles page without title: search "Поиск" plus button; grouped list Netherlands VLESS Reality selected, Germany Shadowsocks, Finland WireGuard, three-dot menus; "Добавить профиль". Profiles tab selected.
Phone4: REPLACE profiles with settings page, no title: grouped rows "Оформление" value "Системное"; "Язык" value "Русский"; second group "DNS" value "Через VPN"; "Поведение VPN"; "Виджет" value "Как добавить"; third group "Диагностика"; "Конфиденциальность"; "О приложении". Small footer "Настройки сети применятся при подключении". Settings tab selected.
All app content uses same compact native-looking grouped lists and monochrome bottom navigation as original. Palette light background #F5F5F4, panelwhite, charcoal text; green only connected state. No maps/shields/glow/gradients. No actual credentials.

## 2. Импорт, подключение и виджет Android

Edit this board into ANDROID-ONLY Outward VPN design. Keep three full portrait phone screens on left and widget column right. Preserve Graphite visual style, all readable Russian, board background, and no huge page titles inside phones. Board title "Outward · Android: импорт и виджет". Subtitle "Концепция · демонстрационные данные".
All three phones MUST show ANDROID system status bars with centered punch-hole and Android gesture bar, not Dynamic Island/iOS status bars. App content stays the restrained iPhone-like grouped-list visual style already approved.
Phone1 "Импорт" outside label: preserve existing import screen, small back and "Отмена", actions "Вставить", "QR", "Файл", "Ссылка или конфигурация" safe "vless://…", detected VLESS Reality, name Netherlands01, countryNetherlands, Save. No page title inside. Profiles selected bottom.
Phone2 outside label "Подключение…": REPLACE SETTINGS with connecting main screen: modest neutral status "Подключение…", subtitle "VPN для устройства", neutral outlined power circle with a partial neutral progress arc (not green). Primary button "Отменить". Netherlands flag server row "Нидерланды · 01", "VLESS · Reality". Small progress text "Проверка связи". Stats "Сессия" "—", "За месяц" "2,4 ГБ". No false green connected status. Main selected bottom. No large app title.
Phone3 outside label "Ошибка": preserve dark error screen, no title, no dot: "Не подключено"; pale red warning triangle; "Сервер не отвечает"; "Проверьте сеть или выберите другой профиль."; server row; "Повторить"; "Выбрать профиль"; "Открыть журнал". Main selected bottom.
RIGHT COLUMN: remove the entire iPhone2x2 section and ALL iOS references. Header "Виджет 1×1". Show exactly TWO SINGLE-CELL compact rounded-square Android home screen widgets side by side. Only centered power glyph INSIDE each, no app name, no profile name, no status text, no tiny button text. Left OFF background gray #DEDEDB and glyph gray #83837E. Right ON background pale green #E2F2E8 and glyph green #167749. Labels OUTSIDE below: "Выключен", "Включён".
Below show a modest schematic Android home-screen grid fragment as CONTEXT: 3 columns x2 rows with five neutral generic app icon placeholders and the SAME little on-state power widget occupying exactly one slot, no named apps or logos. Outside caption "Одна ячейка домашнего экрана". This is size evidence, not a decorative illustration.
Footer right: "Нажатие: подключить / отключить" and "Профиль выбран в приложении". Do not show any 2x2 widget. No status dots anywhere. Do not add marketing, maps, shields, glow or gradients.
