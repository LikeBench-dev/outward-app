package app.outward.android.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.outward.android.data.*
import app.outward.android.widget.PowerWidget
import app.outward.android.vpn.VpnRuntime
import app.outward.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class EditorDraft(val id: String? = null, val revision: Long = 1, val name: String = "", val source: String = "", val country: String = "",
    val dirty: Boolean = false, val valid: Boolean = false, val protocol: String = "", val error: String? = null) {
    override fun toString() = "EditorDraft(credentials=redacted)"
}
data class AppUiState(val loading: Boolean = true, val collection: ProfileCollection = ProfileCollection(), val preferences: AppPreferences = AppPreferences(),
    val draft: EditorDraft? = null, val busy: Boolean = false, val error: String? = null, val notice: String? = null, val storageError: String? = null, val importBusy: Boolean = false)

class AppModel(application: Application) : AndroidViewModel(application) {
    private val mutable = MutableStateFlow(AppUiState())
    val state = mutable.asStateFlow()
    private val mutex = Mutex()
    private var validation: Job? = null
    private var importJob: Job? = null
    private var draftEpoch = 0L
    private val store get() = ProfileStore(getApplication())
    init { refresh() }
    fun refresh() = operation {
        val collection = store.collection()
        val preferences = PreferencesStore(getApplication()).load()
        mutable.update { it.copy(loading = false, collection = collection, preferences = preferences, error = null, storageError = null) }
    }
    private fun operation(block: suspend () -> Unit) {
        viewModelScope.launch {
            mutex.withLock {
                mutable.update { it.copy(busy = true) }
                try { withContext(Dispatchers.IO) { block() } }
                catch (error: Exception) { val code = code(error); mutable.update { it.copy(loading = false, error = code,
                    storageError = if (code in setOf("STORAGE_INVALID", "STORAGE_VERSION", "STORAGE_KEY_UNAVAILABLE")) code else it.storageError) } }
                finally { mutable.update { it.copy(busy = false) } }
            }
        }
    }
    private fun code(error: Exception) = if (error is ProfileException) error.code.name else error.message?.takeIf {
        it in setOf("PROFILE_CHANGED", "PROFILE_NOT_FOUND", "PROFILE_LIMIT", "STORAGE_TOO_LARGE", "STORAGE_VERSION", "STORAGE_INVALID", "STORAGE_KEY_UNAVAILABLE", "INVALID_DNS", "DNS_OUTSIDE_TUNNEL", "INVALID_QR", "FILE_UNAVAILABLE")
    } ?: "ACTION_FAILED"
    private fun changed() {
        val collection = store.collection()
        VpnRuntime.coordinator.updateBackups(collection.backups)
        mutable.update { it.copy(collection = collection, error = null) }
        PowerWidget.updateAll(getApplication())
    }
    fun select(id: String) = operation { store.select(id); changed() }
    fun failover(enabled: Boolean, ids: List<String>) = operation { store.failover(enabled, ids); changed() }
    fun delete(id: String) = operation { store.delete(id); changed() }
    fun rename(profile: SavedProfile, name: String) = operation { store.update(profile.id, profile.source, name, profile.revision); changed() }
    fun edit(profile: SavedProfile? = null) {
        if (mutable.value.storageError != null) return
        draftEpoch++
        validation?.cancel()
        mutable.update { it.copy(draft = profile?.let { p -> EditorDraft(p.id, p.revision, p.name, p.source, p.countryCode.orEmpty(), valid = true, protocol = ProfileParser.parse(p.source).protocol.label) } ?: EditorDraft(), error = null) }
    }
    fun closeEditor() { draftEpoch++; validation?.cancel(); importJob?.cancel(); mutable.update { it.copy(draft = null, importBusy = false) } }
    fun draftName(name: String) { mutable.update { it.copy(draft = it.draft?.copy(name = ProfileCollection.limitName(name), dirty = true)) } }
    fun draftCountry(country: String) { mutable.update { it.copy(draft = it.draft?.copy(country = country, dirty = true)) } }
    fun draftSource(source: String) {
        validation?.cancel()
        if (source.length > ProfileParser.MAX_SOURCE_BYTES) { importError("TOO_LARGE"); return }
        mutable.update { it.copy(draft = it.draft?.copy(source = source, dirty = true, valid = false, error = null)) }
        validation = viewModelScope.launch {
            delay(180)
            val result = withContext(Dispatchers.Default) { runCatching { ProfileParser.parse(source) } }
            mutable.update { state -> if (state.draft?.source != source) state else state.copy(draft = state.draft.copy(valid = result.isSuccess,
                protocol = result.getOrNull()?.protocol?.label.orEmpty(), error = result.exceptionOrNull()?.let { code(it as? Exception ?: Exception()) })) }
        }
    }
    fun importText(source: String) {
        val epoch = draftEpoch
        viewModelScope.launch {
            val parsed = withContext(Dispatchers.Default) { runCatching { ProfileParser.parse(source) } }
            parsed.onSuccess { profile ->
                if (epoch != draftEpoch || mutable.value.draft == null) return@onSuccess
                validation?.cancel()
                mutable.update { state -> state.copy(draft = (state.draft ?: EditorDraft()).let { it.copy(source = source, name = it.name.ifBlank { ProfileCollection.limitName(profile.remark) },
                    protocol = profile.protocol.label, valid = true, dirty = true, error = null) }) }
            }.onFailure { if (epoch == draftEpoch) importError(code(it as? Exception ?: Exception())) }
        }
    }
    fun importError(code: String) { mutable.update { it.copy(draft = it.draft?.copy(error = code)) } }
    fun importFile(uri: Uri) {
        importJob?.cancel()
        val epoch = draftEpoch
        mutable.update { it.copy(importBusy = true) }
        importJob = viewModelScope.launch {
            try { val source = withContext(Dispatchers.IO) { ProfileImporter.read(getApplication(), uri) }; if (epoch == draftEpoch) importText(source) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { if (epoch == draftEpoch) importError(code(error)) }
            finally { if (epoch == draftEpoch) mutable.update { it.copy(importBusy = false) } }
        }
    }
    fun saveDraft() = operation {
        val draft = mutable.value.draft ?: return@operation
        ProfileParser.parse(draft.source)
        if (draft.id == null) store.add(draft.source, draft.name, countryCode = draft.country)
        else store.update(draft.id, draft.source, draft.name, draft.revision, draft.country)
        changed()
        mutable.update { it.copy(draft = null, notice = "SAVED") }
    }
    fun preferences(value: AppPreferences) = operation {
        PreferencesStore(getApplication()).save(value)
        mutable.update { it.copy(preferences = value, error = null) }
        PowerWidget.updateAll(getApplication())
    }
    fun dismissMessage() { mutable.update { it.copy(error = null, notice = null) } }
}
