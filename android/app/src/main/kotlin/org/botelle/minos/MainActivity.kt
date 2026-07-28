package org.botelle.minos

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.botelle.minos.data.PRSource
import org.botelle.minos.data.PRSummary
import org.botelle.minos.ui.PRDetailScreen
import org.botelle.minos.ui.PRDetailViewModel
import org.botelle.minos.ui.PRListScreen
import org.botelle.minos.ui.PRListViewModel
import org.botelle.minos.ui.SettingsScreen
import org.botelle.minos.ui.SettingsViewModel
import org.botelle.minos.ui.theme.MinosTheme

class MainActivity : ComponentActivity() {
    private val deepLink = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        deepLink.value = intent?.dataString
        setContent {
            MinosTheme {
                MinosNavHost(deepLink)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        deepLink.value = intent.dataString
    }
}

/** minos://pr/{owner}/{repo}/{number}[?src=github] → nav route, or null. */
fun deepLinkRoute(raw: String): String? {
    val uri = Uri.parse(raw)
    if (uri.scheme != "minos" || uri.host != "pr") return null
    val seg = uri.pathSegments
    if (seg.size != 3) return null
    val src = uri.getQueryParameter("src") ?: "minos"
    return "pr/$src/${seg[0]}/${seg[1]}/${seg[2]}?state=open"
}

@Composable
fun MinosNavHost(deepLink: MutableState<String?>) {
    val nav = rememberNavController()
    val graph = LocalContext.current.graph
    val listVM: PRListViewModel = viewModel { PRListViewModel(graph) }

    LaunchedEffect(deepLink.value) {
        deepLink.value?.let { raw ->
            deepLinkRoute(raw)?.let { nav.navigate(it) }
            deepLink.value = null
        }
    }

    NavHost(navController = nav, startDestination = "list") {
        composable("list") {
            PRListScreen(
                vm = listVM,
                onOpenPR = { pr ->
                    nav.navigate(
                        "pr/${pr.src.name.lowercase()}/${pr.repo}/${pr.number}" +
                            "?state=${pr.state ?: "open"}"
                    )
                },
                onOpenSettings = { nav.navigate("settings") },
            )
        }
        composable("pr/{src}/{owner}/{name}/{number}?state={state}") { entry ->
            val args = entry.arguments
            val summary = PRSummary(
                repo = "${args?.getString("owner")}/${args?.getString("name")}",
                number = args?.getString("number")?.toIntOrNull() ?: 0,
                title = "", author = "",
                source = PRSource.entries.firstOrNull {
                    it.name.lowercase() == args?.getString("src")
                },
                state = args?.getString("state"),
            )
            val detailVM: PRDetailViewModel = viewModel(key = summary.id) {
                PRDetailViewModel(graph, summary)
            }
            PRDetailScreen(vm = detailVM, onBack = { nav.popBackStack() })
        }
        composable("settings") {
            val settingsVM: SettingsViewModel = viewModel { SettingsViewModel(graph) }
            SettingsScreen(vm = settingsVM, onClose = {
                nav.popBackStack()
                listVM.load()   // sheet-dismiss reload parity with iOS
            })
        }
    }
}

