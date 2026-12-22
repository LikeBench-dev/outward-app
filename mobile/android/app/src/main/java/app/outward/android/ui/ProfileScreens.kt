package app.outward.android.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.outward.core.*
import java.util.Locale

@Composable fun ProfilesScreen(ui: AppUiState, activeId: String?, activeRevision: Long?, model: AppModel) {
    val w = LocalWords.current
    var query by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf<String?>(null) }
    var rename by remember { mutableStateOf<SavedProfile?>(null) }
    var newName by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<SavedProfile?>(null) }
    val filtered = remember(ui.collection, query) { ui.collection.profiles.filter { it.name.contains(query, true) || ProfileParser.parse(it.source).protocol.label.contains(query, true) } }
    LazyColumn(Modifier.fillMaxSize().testTag("profiles-list"), contentPadding = PaddingValues(20.dp)) {
        if (ui.storageError != null) item {
            Text(errorText(ui.storageError, w), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = model::refresh, enabled = !ui.busy) { Text(w.t("Повторить чтение", "Reload storage")) }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(query, { query = it }, Modifier.weight(1f).testTag("profile-search"), placeholder = { Text(w.t("Поиск", "Search")) }, singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) }, shape = RoundedCornerShape(12.dp))
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = { model.edit() }, enabled = !ui.busy && ui.storageError == null, modifier = Modifier.size(48.dp).testTag("profile-add")) { Icon(Icons.Outlined.Add, w.t("Добавить профиль", "Add profile")) }
            }
            Spacer(Modifier.height(20.dp))
        }
        if (filtered.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (query.isBlank()) w.t("Профилей пока нет", "No profiles yet") else w.t("Ничего не найдено", "No results"), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(if (query.isBlank()) w.t("Добавьте профиль своего сервера.", "Add your own server profile.") else w.t("Попробуйте другое название.", "Try another name."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (query.isNotBlank()) TextButton(onClick = { query = "" }) { Text(w.t("Очистить поиск", "Clear search")) }
            }
        }
        itemsIndexed(filtered, key = { _, p -> p.id }) { index, profile ->
            Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(
                topStart = if (index == 0) 14.dp else 0.dp, topEnd = if (index == 0) 14.dp else 0.dp,
                bottomStart = if (index == filtered.lastIndex) 14.dp else 0.dp, bottomEnd = if (index == filtered.lastIndex) 14.dp else 0.dp)) {
                Column {
                    Row(Modifier.fillMaxWidth().clickable(enabled = !ui.busy && ui.storageError == null) { model.select(profile.id) }.testTag("profile-${profile.id}")
                        .semantics { selected = ui.collection.selectedId == profile.id }.heightIn(min = 76.dp).padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        CountryFlag(profile.countryCode); Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(profile.name, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Text(ProfileParser.parse(profile.source).protocol.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (activeId == profile.id) Text(if (activeRevision == profile.revision) w.t("Используется сейчас", "In use now") else w.t("Изменения — для следующего подключения", "Changes apply to the next connection"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (ui.collection.selectedId == profile.id) Icon(Icons.Outlined.Check, w.t("Выбран", "Selected"), Modifier.padding(start = 6.dp).size(22.dp))
                        Box {
                            IconButton(onClick = { menu = profile.id }, enabled = !ui.busy && ui.storageError == null, modifier = Modifier.testTag("menu-${profile.id}")) { Icon(Icons.Outlined.MoreHoriz, w.t("Действия профиля", "Profile actions") + ": " + profile.name) }
                            DropdownMenu(expanded = menu == profile.id, onDismissRequest = { menu = null }) {
                                DropdownMenuItem(text = { Text(w.t("Изменить", "Edit")) }, onClick = { menu = null; model.edit(profile) })
                                DropdownMenuItem(text = { Text(w.t("Переименовать", "Rename")) }, onClick = { menu = null; rename = profile; newName = profile.name })
                                DropdownMenuItem(text = { Text(w.t("Удалить", "Delete")) }, onClick = { menu = null; deleting = profile })
                            }
                        }
                    }
                    if (index != filtered.lastIndex) InsetDivider()
                }
            }
        }
        item { Spacer(Modifier.height(20.dp)); Grouped { SettingsRow(w.t("Добавить профиль", "Add profile"), enabled = !ui.busy && ui.storageError == null, tag = "profile-add-row", onClick = { model.edit() }) } }
        if (activeId != null && activeId != ui.collection.selectedId) item { Spacer(Modifier.height(14.dp)); Text(w.t("Выбор применится при следующем подключении.", "The selection applies to the next connection."), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    rename?.let { profile -> AlertDialog(onDismissRequest = { rename = null }, title = { Text(w.t("Название профиля", "Profile name")) },
        text = { OutlinedTextField(newName, { newName = ProfileCollection.limitName(it) }, label = { Text(w.t("Название", "Name")) }, modifier = Modifier.testTag("rename-name")) },
        confirmButton = { TextButton(enabled = newName.isNotBlank(), onClick = { model.rename(profile, newName); rename = null }) { Text(w.t("Сохранить", "Save")) } },
        dismissButton = { TextButton(onClick = { rename = null }) { Text(w.t("Отмена", "Cancel")) } }) }
    deleting?.let { profile -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text(w.t("Удалить профиль?", "Delete profile?")) },
        text = { Text(profile.name + "\n\n" + if (profile.id == activeId) w.t("Активное соединение продолжит работу до отключения.", "The active connection will continue until you disconnect.") else w.t("Это действие нельзя отменить.", "This action cannot be undone.")) },
        confirmButton = { TextButton(onClick = { model.delete(profile.id); deleting = null }) { Text(w.t("Удалить", "Delete")) } },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text(w.t("Отмена", "Cancel")) } }) }
}

@Composable fun ProfileEditor(draft: EditorDraft, busy: Boolean, model: AppModel, importBusy: Boolean, onBack: () -> Unit, onQr: () -> Unit, onFile: () -> Unit, onPaste: () -> Unit, onAppSettings: () -> Unit) {
    val w = LocalWords.current
    var countryPicker by remember { mutableStateOf(false) }
    var showSource by remember { mutableStateOf(false) }
    val activity = LocalActivity.current
    DisposableEffect(showSource) {
        if (showSource) activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (showSource) activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }
    val large = LocalDensity.current.fontScale > 1.3f
    Column(Modifier.fillMaxSize().imePadding().testTag("profile-editor")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, enabled = !busy, modifier = Modifier.testTag("editor-back")) { Icon(Icons.Outlined.ArrowBack, w.t("Отмена", "Cancel")) }
            Text(if (draft.id == null) w.t("Добавить профиль", "Add profile") else w.t("Изменить профиль", "Edit profile"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = model::saveDraft, enabled = draft.valid && draft.dirty && !busy && !importBusy, modifier = Modifier.testTag("editor-save")) { Text(w.t("Сохранить", "Save")) }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            val actions: @Composable (Modifier) -> Unit = { modifier ->
                OutlinedButton(onClick = onPaste, enabled = !busy && !importBusy, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp), modifier = modifier.heightIn(min = 48.dp).testTag("import-paste"), shape = RoundedCornerShape(10.dp)) { Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(w.t("Вставить", "Paste")) }
                OutlinedButton(onClick = onQr, enabled = !busy && !importBusy, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp), modifier = modifier.heightIn(min = 48.dp).testTag("import-qr"), shape = RoundedCornerShape(10.dp)) { Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("QR") }
                OutlinedButton(onClick = onFile, enabled = !busy && !importBusy, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp), modifier = modifier.heightIn(min = 48.dp).testTag("import-file"), shape = RoundedCornerShape(10.dp)) { Icon(Icons.Outlined.FileOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(w.t("Файл", "File")) }
            }
            if (large) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { actions(Modifier.fillMaxWidth()) }
            else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions(Modifier.weight(1f)) }
            OutlinedTextField(draft.name, model::draftName, Modifier.fillMaxWidth().testTag("editor-name"), label = { Text(w.t("Название", "Name")) }, enabled = !busy, singleLine = true)
            OutlinedTextField(draft.source, model::draftSource, Modifier.fillMaxWidth().testTag("editor-source"), label = { Text(w.t("Ссылка или конфигурация", "Link or configuration")) },
                enabled = !busy && !importBusy, minLines = 4, maxLines = 8, isError = draft.error != null,
                visualTransformation = if (showSource) VisualTransformation.None else PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                supportingText = { Text(w.t("VLESS Reality, Shadowsocks или WireGuard. Сохранение не включает VPN.", "VLESS Reality, Shadowsocks or WireGuard. Saving does not connect VPN.")) })
            TextButton(onClick = { showSource = !showSource }) { Icon(if (showSource) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(if (showSource) w.t("Скрыть исходник", "Hide source") else w.t("Показать исходник", "Show source")) }
            if (draft.error != null) Text(errorText(draft.error, w), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("editor-error").semantics { liveRegion = LiveRegionMode.Polite })
            if (draft.error == "CAMERA_DENIED") TextButton(onClick = onAppSettings) { Text(w.t("Открыть настройки приложения", "Open app settings")) }
            if (draft.valid) Text(draft.protocol, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("editor-protocol"))
            Grouped { SettingsRow(w.t("Страна", "Country"), countryName(draft.country, w), enabled = !busy, tag = "editor-country", onClick = { countryPicker = true }) }
            Text(w.t("Страна — ваша метка профиля, а не проверенная география сервера.", "Country is your profile label, not verified server geography."), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (busy || importBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    if (countryPicker) CountryPicker(onDismiss = { countryPicker = false }, onSelect = { model.draftCountry(it); countryPicker = false })
}
fun countryName(code: String, w: Words): String = if (code.isBlank()) w.t("Не указана", "Not set") else Locale("", code).getDisplayCountry(if (w.en) Locale.ENGLISH else Locale.forLanguageTag("ru"))
@Composable private fun CountryPicker(onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    val w = LocalWords.current
    var query by remember { mutableStateOf("") }
    val countries = remember(w.en, query) { Locale.getISOCountries().filter { countryName(it, w).contains(query, true) || it.contains(query, true) }.sortedBy { countryName(it, w) } }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(w.t("Страна профиля", "Profile country")) }, text = {
        Column { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text(w.t("Поиск", "Search")) }, singleLine = true)
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                item { TextButton(onClick = { onSelect("") }) { Text(w.t("Не указана", "Not set")) } }
                items(countries, key = { it }) { code -> Row(Modifier.fillMaxWidth().clickable { onSelect(code) }.heightIn(min = 52.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CountryFlag(code); Spacer(Modifier.width(12.dp)); Text(countryName(code, w))
                } }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text(w.t("Закрыть", "Close")) } })
}
