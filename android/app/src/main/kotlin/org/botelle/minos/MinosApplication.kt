package org.botelle.minos

import android.app.Application
import android.content.Context
import org.botelle.minos.data.ForgejoClient
import org.botelle.minos.data.GitHubClient
import org.botelle.minos.data.PRService
import org.botelle.minos.data.ProxyClient
import org.botelle.minos.data.Settings
import org.botelle.minos.data.TokenStore

/** App-wide singletons — the analog of the iOS `.shared` instances. */
class Graph(context: Context) {
    val appContext: Context = context.applicationContext
    val settings = Settings(context)
    val tokens = TokenStore(context)
    val proxy = ProxyClient(settings, tokens)
    val github = GitHubClient(settings, tokens)
    val forgejo = ForgejoClient(settings, tokens)
    val prService = PRService(settings, proxy, github, forgejo)

    /** Which event streams this device wants pushes for (PRService.sources on iOS). */
    val pushSources: String
        get() = buildList {
            if (proxy.configured) add("forgejo")
            if (github.hasToken) add("github")
        }.joinToString(",")
}

class MinosApplication : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
    }
}

val Context.graph: Graph
    get() = (applicationContext as MinosApplication).graph
