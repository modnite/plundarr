package dev.arrhub.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URI
import dev.arrhub.AppGraph

sealed interface TestState {
    data object Idle : TestState
    data object Running : TestState
    data class Ok(val status: SystemStatus) : TestState
    data class Failed(val message: String) : TestState
}

/** Drives the green tick / red X next to each field. */
enum class FieldStatus { NONE, OK, ERROR }

data class ServiceForm(
    val service: ArrService,
    val enabled: Boolean,
    val host: String = "",
    val port: String = service.defaultPort.toString(),
    val useHttps: Boolean = false,
    val apiKey: String = "",
    val urlBase: String = "",
    val test: TestState = TestState.Idle,
    /** True once the user typed a port themselves; until then we pick it for them. */
    val portEdited: Boolean = false,
    /** Set when Test/Save is pressed with missing fields, so blanks turn red. */
    val showErrors: Boolean = false,
    val expanded: Boolean = false,
) {
    val hostError: String?
        get() = when {
            host.isBlank() -> "Required"
            host.trim().contains(' ') -> "No spaces"
            !HOST_REGEX.matches(host.trim()) -> "Not a valid address"
            else -> null
        }
    val portError: String?
        get() = port.trim().toIntOrNull().let { p -> if (p != null && p in 1..65535) null else "1 to 65535" }
    val apiKeyError: String?
        get() = if (apiKey.isBlank()) "Required" else null
    /** Radarr/Sonarr keys are 32 hex characters. Marked red, but the test still runs. */
    val apiKeyLooksOdd: Boolean
        get() = apiKey.isNotBlank() && !API_KEY_REGEX.matches(apiKey.trim())
    val isValid: Boolean get() = hostError == null && portError == null && apiKeyError == null

    val hostStatus get() = status(host.isNotBlank(), hostError)
    val portStatus get() = status(true, portError)
    val apiKeyStatus get() = when {
        apiKey.isNotBlank() && apiKeyLooksOdd -> FieldStatus.ERROR
        else -> status(apiKey.isNotBlank(), apiKeyError)
    }
    val urlBaseStatus get() = when {
        urlBase.isBlank() -> FieldStatus.NONE
        urlBase.trim().contains(' ') -> FieldStatus.ERROR
        else -> FieldStatus.OK
    }

    /** Header icon: green after a passing test, red after a failed one or when fields are wrong. */
    val cardStatus: FieldStatus get() = when {
        test is TestState.Ok -> FieldStatus.OK
        test is TestState.Failed -> FieldStatus.ERROR
        showErrors && !isValid -> FieldStatus.ERROR
        else -> FieldStatus.NONE
    }

    val summary: String get() = when {
        !enabled -> if (service.isLibrary) "Not used" else "Manage your indexers. Skip this if you don't use Prowlarr."
        test is TestState.Ok -> "Connected"
        test is TestState.Running -> "Testing…"
        test is TestState.Failed -> "Connection failed"
        host.isBlank() -> "Not set up"
        else -> "Not tested yet"
    }

    private fun status(filled: Boolean, error: String?) = when {
        error == null -> FieldStatus.OK
        filled || showErrors -> FieldStatus.ERROR
        else -> FieldStatus.NONE
    }

    fun toConfig() = ServerConfig(
        service = service,
        host = host.trim(),
        port = port.trim().toInt(),
        useHttps = useHttps,
        apiKey = apiKey.trim(),
        urlBase = urlBase.trim(),
    )

    /** Port we'd choose: 443/80 for a domain behind a reverse proxy, the app's own port for an IP. */
    fun suggestedPort(): String = when {
        isDomain(host) -> if (useHttps) "443" else "80"
        else -> service.defaultPort.toString()
    }

    companion object {
        private val API_KEY_REGEX = Regex("^[0-9a-fA-F]{32}$")
        private val HOST_REGEX = Regex("^[A-Za-z0-9.\\-:\\[\\]]+$")
        private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

        /** Local-network names (nas.local, server.lan, box.home.arpa): reached on the app's own port, like an IP. */
        private val LAN_SUFFIXES = listOf(
            ".local", ".lan", ".home", ".internal", ".localdomain", ".home.arpa", ".intranet", ".corp", ".private", ".localhost",
        )

        /**
         * A public domain, usually behind a reverse proxy on 80/443: "r.example.com" yes. An IP,
         * "localhost", a single-word name, IPv6 or a LAN name like "nas.local" no.
         */
        fun isDomain(host: String): Boolean {
            val h = host.trim().trimEnd('.').lowercase()
            return h.contains('.') && !IPV4.matches(h) && !h.contains(':') && h.any { it.isLetter() } &&
                LAN_SUFFIXES.none { h.endsWith(it) }
        }

        fun from(c: ServerConfig) = ServiceForm(
            service = c.service, enabled = true, host = c.host, port = c.port.toString(),
            useHttps = c.useHttps, apiKey = c.apiKey, urlBase = c.urlBase, portEdited = true,
        )
    }
}

data class SetupUiState(
    val forms: Map<ArrService, ServiceForm> = ArrService.entries.associateWith { ServiceForm(it, enabled = it.isLibrary) },
    val saving: Boolean = false,
    val error: String? = null,
    /** Set after a failed test on Save, so the user can choose to save anyway. */
    val offerSaveAnyway: Boolean = false,
    /** Shown after a backup is loaded into the form. */
    val notice: String? = null,
) {
    val enabledForms get() = forms.values.filter { it.enabled }
}

class SetupViewModel(
    private val store: CredentialStore,
    private val client: ArrStatusClient = ArrStatusClient(),
) : ViewModel() {

    private val _state = MutableStateFlow(SetupUiState())
    val state: StateFlow<SetupUiState> = _state.asStateFlow()

    init {
        // Pre-fill when opened from "Edit servers".
        viewModelScope.launch {
            val saved = store.allConfigs.first()
            if (saved.isNotEmpty()) {
                _state.update { s ->
                    s.copy(forms = ArrService.entries.associateWith { svc ->
                        saved[svc]?.let(ServiceForm::from) ?: ServiceForm(svc, enabled = false)
                    })
                }
            }
        }
    }

    fun edit(service: ArrService, change: (ServiceForm) -> ServiceForm) = _state.update { s ->
        val old = s.forms.getValue(service)
        val new = change(old)
        // Any change to the connection details invalidates the previous test result.
        val detailsChanged = new.copy(test = old.test, expanded = old.expanded, showErrors = old.showErrors) != old
        val reset = if (detailsChanged) new.copy(test = TestState.Idle) else new
        s.copy(forms = s.forms + (service to reset), error = null, offerSaveAnyway = false)
    }

    fun toggleExpanded(service: ArrService) = edit(service) { it.copy(expanded = !it.expanded) }

    fun onPortChanged(service: ArrService, input: String) =
        edit(service) { it.copy(port = input.filter(Char::isDigit).take(5), portEdited = true) }

    fun onHttpsChanged(service: ArrService, on: Boolean) = edit(service) {
        val f = it.copy(useHttps = on)
        if (f.portEdited) f else f.copy(port = f.suggestedPort())
    }

    /**
     * Typing a domain (r.example.com) switches to HTTPS on 443, since that's almost always a reverse
     * proxy. Pasting a full URL fills every field from it.
     */
    fun onHostChanged(service: ArrService, input: String) {
        val text = input.trim()
        if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
            val uri = runCatching { URI(text) }.getOrNull()
            if (uri?.host != null) {
                edit(service) {
                    val https = uri.scheme.equals("https", true)
                    it.copy(
                        host = uri.host.removePrefix("[").removeSuffix("]"),
                        useHttps = https,
                        port = if (uri.port != -1) uri.port.toString() else if (https) "443" else "80",
                        portEdited = true,
                        urlBase = uri.path.orEmpty().trimEnd('/').removeSuffix("/api/v3").removeSuffix("/api/v1").trim('/'),
                    )
                }
                return
            }
        }
        edit(service) {
            val wasDomain = ServiceForm.isDomain(it.host)
            var f = it.copy(host = input)
            val isDomain = ServiceForm.isDomain(input)
            if (!f.portEdited) {
                // Only auto-switch HTTPS on the transition, so the user can still turn it off.
                if (isDomain != wasDomain) f = f.copy(useHttps = isDomain)
                // Until the user types a port: 443/80 for a public domain, the app's own port for an IP or LAN name.
                f = f.copy(port = f.suggestedPort())
            }
            f
        }
    }

    /** Pre-fills the form from a backup. Nothing is saved until "Test and save". */
    /** [keepDeviceId]: the Jellyfin sign-in was made for this device already (Copy from phone does that). */
    fun applyRestore(contents: BackupContents, keepDeviceId: Boolean = false) {
        val configs = contents.servers
        // Jellyfin is optional and separate: save it straight away. Without a token it's an address-only
        // draft that stays hidden until the user signs in from the Jellyfin row.
        // Each device keeps its own Jellyfin device ID. Sharing one made Jellyfin treat phone and TV as the
        // same device, so signing in on one cancelled the other's sign-in.
        contents.jellyfin?.let { jf ->
            viewModelScope.launch {
                AppGraph.jellyfinStore.save(if (keepDeviceId) jf else jf.copy(deviceId = dev.arrhub.jellyfin.JellyfinConfig.newDeviceId()))
            }
        }
        val byService = configs.associateBy { it.service }
        val missingKeys = configs.filter { it.apiKey.isBlank() }.map { it.service.displayName }
        _state.update { s ->
            s.copy(
                forms = ArrService.entries.associateWith { svc ->
                    byService[svc]?.let { ServiceForm.from(it).copy(expanded = it.apiKey.isBlank()) }
                        ?: ServiceForm(svc, enabled = false)
                },
                error = null,
                offerSaveAnyway = false,
                notice = buildString {
                    if (configs.isNotEmpty()) append("Loaded ${configs.joinToString(" and ") { it.service.displayName }} from the backup.")
                    contents.jellyfin?.let { jf ->
                        append(if (jf.isReady) " Jellyfin restored." else " Jellyfin address restored; tap the Jellyfin row to sign in.")
                    }
                    if (missingKeys.isNotEmpty()) append(" Enter the API key for ${missingKeys.joinToString(" and ")}.")
                    append(" Choose Test and save to finish.")
                },
            )
        }
    }

    /** Always clickable: if fields are missing, mark them and say what's wrong instead of doing nothing. */
    fun test(service: ArrService) {
        val form = _state.value.forms.getValue(service)
        if (!form.isValid) {
            edit(service) { it.copy(showErrors = true, expanded = true, test = TestState.Failed(missingMessage(it))) }
            return
        }
        setForm(service) { it.copy(test = TestState.Running) }
        viewModelScope.launch {
            val result = checkWithHttpsFallback(form)
            setForm(service) { it.copy(test = result.fold({ r -> TestState.Ok(r) }, { e -> TestState.Failed(e.message ?: "Failed") })) }
        }
    }

    /**
     * Tests the form. A domain on plain HTTP port 80 that fails is tried once more as HTTPS on 443:
     * reverse proxies and Cloudflare often only serve the apps over HTTPS (port 80 just redirects or
     * shows a default page). When that works, the form switches to HTTPS 443 and says so.
     */
    private suspend fun checkWithHttpsFallback(form: ServiceForm): Result<SystemStatus> {
        val first = client.check(form.toConfig())
        if (first.isSuccess || form.useHttps || form.port.trim() != "80" || !ServiceForm.isDomain(form.host)) return first
        val https = form.copy(useHttps = true, port = "443")
        val second = client.check(https.toConfig())
        if (second.isSuccess) {
            setForm(form.service) { it.copy(useHttps = true, port = "443", portEdited = true) }
            _state.update { it.copy(notice = "${form.service.displayName} only answers over HTTPS, so it now uses HTTPS on port 443.") }
            return second
        }
        return first
    }

    private fun missingMessage(f: ServiceForm): String {
        val bad = listOfNotNull(
            f.hostError?.let { "address" }, f.portError?.let { "port" }, f.apiKeyError?.let { "API key" },
        )
        return "Fill in the ${bad.joinToString(", ")} first."
    }

    private fun setForm(service: ArrService, change: (ServiceForm) -> ServiceForm) = _state.update { s ->
        s.copy(forms = s.forms + (service to change(s.forms.getValue(service))))
    }

    /** Puts one server's saved details back in its form, for its page in Settings. */
    fun load(service: ArrService) {
        viewModelScope.launch {
            val saved = store.allConfigs.first()[service]
            _state.update { s ->
                s.copy(
                    forms = s.forms + (service to (saved?.let(ServiceForm::from) ?: ServiceForm(service, enabled = true))),
                    saving = false, error = null, offerSaveAnyway = false, notice = null,
                )
            }
        }
    }

    /** "Test and save" on one server's page: the others are left alone. */
    fun saveOne(service: ArrService, onDone: () -> Unit, force: Boolean = false) {
        if (_state.value.saving) return
        val form = _state.value.forms.getValue(service)
        if (form.enabled && !form.isValid) {
            setForm(service) { it.copy(showErrors = true, expanded = true, test = TestState.Failed(missingMessage(it))) }
            _state.update { it.copy(error = "Some details are missing. They're marked in red.") }
            return
        }
        viewModelScope.launch {
            if (!form.enabled) {
                if (service.isLibrary && store.allConfigs.first().keys.none { it.isLibrary && it != service }) {
                    _state.update { it.copy(error = "Plundarr needs Radarr or Sonarr. To remove both, use Log out in Settings.") }
                    return@launch
                }
                store.clear(service)
                onDone()
                return@launch
            }
            _state.update { it.copy(saving = true, error = null, offerSaveAnyway = false) }
            if (!force && form.test !is TestState.Ok) {
                setForm(service) { it.copy(test = TestState.Running) }
                val r = checkWithHttpsFallback(form)
                setForm(service) { it.copy(test = r.fold({ st -> TestState.Ok(st) }, { e -> TestState.Failed(e.message ?: "Failed") })) }
                if (r.isFailure) {
                    _state.update { it.copy(saving = false, error = "A connection test failed.", offerSaveAnyway = true) }
                    return@launch
                }
            }
            store.save(_state.value.forms.getValue(service).toConfig())
            _state.update { it.copy(saving = false) }
            onDone()
        }
    }

    /** Tests every enabled server that hasn't passed yet, then saves if all pass. */
    fun save(onDone: () -> Unit, force: Boolean = false) {
        if (_state.value.saving) return
        // A server nobody filled in is one they don't use.
        _state.value.enabledForms.filter { it.host.isBlank() && it.apiKey.isBlank() }.let { empty ->
            if (_state.value.enabledForms.any { it.service.isLibrary && it !in empty }) empty.forEach { f -> setForm(f.service) { it.copy(enabled = false) } }
            else if (_state.value.enabledForms.all { it in empty }) { _state.update { it.copy(error = "Add Radarr, Sonarr or both first.") }; return }
        }
        val s = _state.value
        if (s.enabledForms.none { it.service.isLibrary }) {
            _state.update { it.copy(error = "Turn on Radarr, Sonarr or both. Prowlarr is an extra.") }
            return
        }
        val invalid = s.enabledForms.filter { !it.isValid }
        if (invalid.isNotEmpty()) {
            invalid.forEach { f -> setForm(f.service) { it.copy(showErrors = true, expanded = true, test = TestState.Failed(missingMessage(it))) } }
            _state.update { it.copy(error = "Some details are missing. They're marked in red.") }
            return
        }
        _state.update { it.copy(saving = true, error = null, offerSaveAnyway = false) }
        viewModelScope.launch {
            var allOk = true
            if (!force) {
                for (form in s.enabledForms) {
                    if (form.test is TestState.Ok) continue
                    setForm(form.service) { it.copy(test = TestState.Running) }
                    val r = checkWithHttpsFallback(form)
                    setForm(form.service) {
                        it.copy(
                            test = r.fold({ st -> TestState.Ok(st) }, { e -> TestState.Failed(e.message ?: "Failed") }),
                            expanded = it.expanded || r.isFailure,
                        )
                    }
                    if (r.isFailure) allOk = false
                }
            }
            if (!allOk) {
                _state.update { it.copy(saving = false, error = "A connection test failed.", offerSaveAnyway = true) }
                return@launch
            }
            for (svc in ArrService.entries) {
                val form = _state.value.forms.getValue(svc)
                if (form.enabled) store.save(form.toConfig()) else store.clear(svc)
            }
            _state.update { it.copy(saving = false) }
            onDone()
        }
    }
}
