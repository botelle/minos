package org.botelle.minos.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.botelle.minos.Graph
import org.botelle.minos.data.TokenStore
import org.unifiedpush.android.connector.UnifiedPush

class SettingsViewModel(private val graph: Graph) : ViewModel() {

    // GitHub
    var pat by mutableStateOf("")
    var repos by mutableStateOf(graph.settings.githubRepos)
    var login by mutableStateOf(graph.settings.githubLogin)
    var busy by mutableStateOf(false)
        private set
    var ghConnected by mutableStateOf(graph.github.hasToken)
        private set

    // Gitea / Forgejo
    var fjServer by mutableStateOf(graph.settings.forgejoBaseURL)
    var fjPat by mutableStateOf("")
    var fjRepos by mutableStateOf(graph.settings.forgejoRepos)
    var fjLogin by mutableStateOf(graph.settings.forgejoLogin)
    var fjBusy by mutableStateOf(false)
        private set
    var fjConnected by mutableStateOf(graph.forgejo.hasToken)
        private set

    // Merging
    var mergeMethod by mutableStateOf(graph.settings.mergeMethod)
        private set

    // Proxy
    var proxyURL by mutableStateOf(graph.settings.proxyBaseURL)
    var proxyId by mutableStateOf(graph.settings.proxyClientId)
    var proxySecret by mutableStateOf("")
    var proxyBusy by mutableStateOf(false)
        private set
    var proxySaved by mutableStateOf(graph.tokens.has(TokenStore.PROXY_ACCESS_SECRET))
        private set
    var proxyMsg by mutableStateOf<String?>(null)
        private set
    var proxyMsgOK by mutableStateOf(false)
        private set

    var ghMsg by mutableStateOf<String?>(null)
        private set
    var ghMsgOK by mutableStateOf(false)
        private set
    var fjMsg by mutableStateOf<String?>(null)
        private set
    var fjMsgOK by mutableStateOf(false)
        private set

    // Push (UnifiedPush)
    var upEndpoint by mutableStateOf(graph.settings.upEndpoint)
        private set
    var upMsg by mutableStateOf<String?>(null)
        private set
    var upMsgOK by mutableStateOf(false)
        private set

    fun setMerge(method: String) {
        mergeMethod = method
        graph.settings.mergeMethod = method
    }

    fun enablePush() {
        val ctx = graph.appContext
        val distributors = UnifiedPush.getDistributors(ctx)
        if (distributors.isEmpty()) {
            upMsg = "No UnifiedPush app found — install ntfy (Play Store or F-Droid), " +
                "then try again."
            upMsgOK = false
            return
        }
        UnifiedPush.saveDistributor(ctx, distributors.first())
        UnifiedPush.registerApp(ctx)
        upMsg = "Requested registration via ${distributors.first()}…"
        upMsgOK = true
        viewModelScope.launch {
            // The endpoint arrives via PushReceiver; reflect it when it lands.
            repeat(10) {
                delay(500)
                val e = graph.settings.upEndpoint
                if (e.isNotEmpty()) {
                    upEndpoint = e
                    upMsg = "Push enabled — endpoint registered with your distributor."
                    upMsgOK = true
                    return@launch
                }
            }
        }
    }

    fun disablePush() {
        val ctx = graph.appContext
        val endpoint = graph.settings.upEndpoint
        UnifiedPush.unregisterApp(ctx)
        graph.settings.upEndpoint = ""
        upEndpoint = ""
        upMsg = "Push disabled."
        upMsgOK = true
        if (endpoint.isNotEmpty() && graph.proxy.configured) {
            viewModelScope.launch {
                try { graph.proxy.unregisterDevice(endpoint) } catch (_: Exception) {}
            }
        }
    }

    /** iOS "Done" semantics: persist the free-text fields. */
    fun persistFields() {
        graph.settings.githubRepos = repos.trim()
        graph.settings.forgejoBaseURL = fjServer.trim()
        graph.settings.forgejoRepos = fjRepos.trim()
        graph.settings.proxyBaseURL = proxyURL.trim()
        graph.settings.proxyClientId = proxyId.trim()
    }

    fun saveGitHubToken() {
        viewModelScope.launch {
            busy = true
            graph.tokens.save(TokenStore.GITHUB_PAT, pat.trim())
            try {
                val who = graph.github.validate()
                login = who
                graph.settings.githubLogin = who
                ghMsg = "Token works — hello, $who."
                ghMsgOK = true
                pat = ""
                ghConnected = true
                persistFields()
            } catch (e: Exception) {
                graph.tokens.delete(TokenStore.GITHUB_PAT)
                ghMsg = e.message ?: e.toString()
                ghMsgOK = false
            }
            busy = false
        }
    }

    fun removeGitHubToken() {
        graph.tokens.delete(TokenStore.GITHUB_PAT)
        graph.settings.githubLogin = ""
        login = ""
        ghConnected = false
        ghMsg = "Token removed."
        ghMsgOK = true
    }

    fun saveForgejoToken() {
        viewModelScope.launch {
            fjBusy = true
            persistFields()
            graph.tokens.save(TokenStore.FORGEJO_PAT, fjPat.trim())
            try {
                val who = graph.forgejo.validate()
                fjLogin = who
                graph.settings.forgejoLogin = who
                fjMsg = "Server token works — hello, $who."
                fjMsgOK = true
                fjPat = ""
                fjConnected = true
            } catch (e: Exception) {
                graph.tokens.delete(TokenStore.FORGEJO_PAT)
                fjMsg = e.message ?: e.toString()
                fjMsgOK = false
            }
            fjBusy = false
        }
    }

    fun removeForgejoToken() {
        graph.tokens.delete(TokenStore.FORGEJO_PAT)
        graph.settings.forgejoLogin = ""
        fjLogin = ""
        fjConnected = false
        fjMsg = "Server token removed."
        fjMsgOK = true
    }

    fun saveProxyCreds() {
        viewModelScope.launch {
            proxyBusy = true
            persistFields()
            graph.tokens.save(TokenStore.PROXY_ACCESS_SECRET, proxySecret.trim())
            try {
                graph.proxy.validate()
                proxySaved = true
                proxySecret = ""
                proxyMsg = "Connected — the proxy answered."
                proxyMsgOK = true
            } catch (e: Exception) {
                graph.tokens.delete(TokenStore.PROXY_ACCESS_SECRET)
                proxyMsg = e.message ?: e.toString()
                proxyMsgOK = false
            }
            proxyBusy = false
        }
    }

    fun testProxy() {
        viewModelScope.launch {
            proxyBusy = true
            persistFields()   // the secret can outlive a reinstall while URL/ID don't
            try {
                graph.proxy.validate()
                proxyMsg = "Connected — the proxy answered."
                proxyMsgOK = true
            } catch (e: Exception) {
                proxyMsg = e.message ?: e.toString()
                proxyMsgOK = false
            }
            proxyBusy = false
        }
    }

    fun removeProxyCreds() {
        graph.tokens.delete(TokenStore.PROXY_ACCESS_SECRET)
        proxySaved = false
        proxyMsg = "Proxy credentials removed."
        proxyMsgOK = true
    }
}
