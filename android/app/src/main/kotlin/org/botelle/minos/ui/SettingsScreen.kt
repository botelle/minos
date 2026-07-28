package org.botelle.minos.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

private enum class TokenHelp { GITHUB, GITEA, PROXY }

private val Green = Color(0xFF2E7D32)
private val Amber = Color(0xFFEF6C00)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: SettingsViewModel, onClose: () -> Unit) {
    var tokenHelp by remember { mutableStateOf<TokenHelp?>(null) }
    val close = {
        vm.persistFields()
        onClose()
    }
    // Android 13+ gates notification display behind a runtime permission; we
    // register with the distributor either way (pushes just stay silent).
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { vm.enablePush() }
    val requestPushPermissionThenEnable = {
        if (Build.VERSION.SDK_INT >= 33) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.enablePush()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = close) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = { TextButton(onClick = close) { Text("Done") } },
            )
        }
    ) { padding ->
        Column(
            Modifier.padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader("GitHub") { tokenHelp = TokenHelp.GITHUB }
            if (vm.ghConnected) {
                ConnectedRow(if (vm.login.isEmpty()) "Token saved"
                    else "Connected as ${vm.login}")
                OutlinedButton(onClick = { vm.removeGitHubToken() }) {
                    Text("Remove token", color = MaterialTheme.colorScheme.error)
                }
            } else {
                SecretField(vm.pat, { vm.pat = it }, "Fine-grained personal access token")
                Button(
                    onClick = { vm.saveGitHubToken() },
                    enabled = !vm.busy && vm.pat.trim().isNotEmpty(),
                ) { Text(if (vm.busy) "Checking…" else "Validate & Save") }
            }
            InlineMsg(vm.ghMsg, vm.ghMsgOK)
            PlainField(vm.repos, { vm.repos = it },
                "Repositories (owner/repo, comma-separated)")
            Footer("The token is stored only encrypted on this phone and sent only to " +
                "api.github.com. Needs: Pull requests (R/W), Contents (R/W), Issues (R/W) " +
                "on the repos above. No token? Public repositories work read-only.")

            SectionHeader("Gitea / Forgejo / Codeberg") { tokenHelp = TokenHelp.GITEA }
            PlainField(vm.fjServer, { vm.fjServer = it }, "Server (e.g. codeberg.org)",
                keyboard = KeyboardType.Uri)
            if (vm.fjConnected) {
                ConnectedRow(if (vm.fjLogin.isEmpty()) "Token saved"
                    else "Connected as ${vm.fjLogin}")
                OutlinedButton(onClick = { vm.removeForgejoToken() }) {
                    Text("Remove token", color = MaterialTheme.colorScheme.error)
                }
            } else {
                SecretField(vm.fjPat, { vm.fjPat = it }, "Access token")
                Button(
                    onClick = { vm.saveForgejoToken() },
                    enabled = !vm.fjBusy && vm.fjServer.trim().isNotEmpty()
                        && vm.fjPat.trim().isNotEmpty(),
                ) { Text(if (vm.fjBusy) "Checking…" else "Validate & Save") }
            }
            InlineMsg(vm.fjMsg, vm.fjMsgOK)
            PlainField(vm.fjRepos, { vm.fjRepos = it },
                "Repositories (owner/repo, comma-separated)")
            Footer("Any Gitea-family server. Token scopes: read:user, " +
                "read/write:repository, read/write:issue. No token? Public repositories " +
                "work read-only.")

            SectionHeader("Merging")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("merge" to "Merge", "squash" to "Squash", "rebase" to "Rebase")
                    .forEachIndexed { i, (tag, label) ->
                        SegmentedButton(
                            selected = vm.mergeMethod == tag,
                            onClick = { vm.setMerge(tag) },
                            shape = SegmentedButtonDefaults.itemShape(index = i, count = 3),
                        ) { Text(label) }
                    }
            }
            Footer("Used when you tap Merge. Use the ⋮ next to Merge to pick a " +
                "different method for one pull request.")

            SectionHeader("Notifications")
            if (vm.upEndpoint.isEmpty()) {
                Button(onClick = requestPushPermissionThenEnable) { Text("Enable push") }
            } else {
                ConnectedRow("Push enabled via your UnifiedPush distributor")
                OutlinedButton(onClick = { vm.disablePush() }) {
                    Text("Disable push", color = MaterialTheme.colorScheme.error)
                }
            }
            InlineMsg(vm.upMsg, vm.upMsgOK)
            Footer("Pushes ride your own UnifiedPush distributor (e.g. an ntfy app " +
                "pointed at ntfy.sh or your own server) — no Google services, no " +
                "middleman. New-PR alerts require the custom proxy below (Forgejo) " +
                "or the GitHub webhook.")

            SectionHeader("Custom proxy (advanced)") { tokenHelp = TokenHelp.PROXY }
            PlainField(vm.proxyURL, { vm.proxyURL = it },
                "Proxy URL (e.g. minos.example.org)", keyboard = KeyboardType.Uri)
            PlainField(vm.proxyId, { vm.proxyId = it }, "Access client ID")
            if (vm.proxySaved) {
                ConnectedRow("Service-token secret saved")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { vm.testProxy() },
                        enabled = !vm.proxyBusy && vm.proxyURL.trim().isNotEmpty(),
                    ) { Text(if (vm.proxyBusy) "Checking…" else "Test connection") }
                    OutlinedButton(onClick = { vm.removeProxyCreds() }) {
                        Text("Remove credentials", color = MaterialTheme.colorScheme.error)
                    }
                }
            } else {
                SecretField(vm.proxySecret, { vm.proxySecret = it }, "Access client secret")
                Button(
                    onClick = { vm.saveProxyCreds() },
                    enabled = !vm.proxyBusy && vm.proxyURL.trim().isNotEmpty()
                        && vm.proxyId.trim().isNotEmpty()
                        && vm.proxySecret.trim().isNotEmpty(),
                ) { Text(if (vm.proxyBusy) "Checking…" else "Validate & Save") }
            }
            InlineMsg(vm.proxyMsg, vm.proxyMsgOK)
            Footer("For a git server on a private network: run a small minos proxy next " +
                "to it, publish the proxy through a Cloudflare Tunnel, and gate it with " +
                "an Access service token. Tap ? for the walkthrough.")
        }
    }

    tokenHelp?.let { kind ->
        TokenHelpSheet(kind) { tokenHelp = null }
    }
}

@Composable
private fun SectionHeader(title: String, onHelp: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.weight(1f))
        if (onHelp != null) {
            TextButton(onClick = onHelp) { Text("?") }
        }
    }
}

/** Validation result rendered right where the user is looking — not at the
 *  form bottom (off-screen; the iOS build-10 lesson). */
@Composable
private fun InlineMsg(msg: String?, ok: Boolean) {
    if (msg == null) return
    Text(
        (if (ok) "✓ " else "⚠ ") + msg,
        style = MaterialTheme.typography.bodyMedium,
        color = if (ok) Green else Amber,
    )
}

@Composable
private fun ConnectedRow(text: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("✓", color = Green, fontWeight = FontWeight.Bold)
        Text(text, color = Green, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun PlainField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    keyboard: KeyboardType = KeyboardType.Ascii,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SecretField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Footer(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TokenHelpSheet(kind: TokenHelp, onDismiss: () -> Unit) {
    val title = when (kind) {
        TokenHelp.GITHUB -> "GitHub token"
        TokenHelp.GITEA -> "Gitea / Forgejo / Codeberg token"
        TokenHelp.PROXY -> "Custom proxy"
    }
    val steps = when (kind) {
        TokenHelp.GITHUB -> listOf(
            "On github.com, tap your profile photo → Settings.",
            "Scroll to the bottom of the sidebar → Developer settings.",
            "Personal access tokens → Fine-grained tokens → Generate new token.",
            "Repository access: \"Only select repositories\" — pick the repos you want in Minos.",
            "Permissions → Repository permissions: set Pull requests, Contents, and Issues to Read and write.",
            "Generate token, copy it, and paste it here. GitHub shows it only once.",
        )
        TokenHelp.GITEA -> listOf(
            "On your server (e.g. codeberg.org), tap your avatar → Settings.",
            "Open the Applications tab.",
            "Under Manage Access Tokens, give the token a name (e.g. \"Minos\").",
            "Select permissions: user → Read, repository → Read and Write, issue → Read and Write.",
            "Generate Token, copy it, and paste it here. It's shown only once.",
        )
        TokenHelp.PROXY -> listOf(
            "Use this when your git server lives on a private network you don't want to expose. Instead, you publish a small proxy that talks to it.",
            "Run the minos proxy server next to your Forgejo/Gitea (a single Python app; point it at your server with an API token and a repo list).",
            "Publish the proxy with a Cloudflare Tunnel: install cloudflared, create a tunnel, and give it a public hostname (e.g. minos.example.org).",
            "In Cloudflare Zero Trust → Access, add an application for that hostname so only you can reach it.",
            "Zero Trust → Access → Service Auth → create a Service Token. Add a Service Auth policy for it on the application.",
            "Enter the hostname, the token's Client ID, and Client Secret here, then Validate & Save.",
        )
    }
    val footer = if (kind == TokenHelp.PROXY)
        "The client secret is stored only encrypted on this phone and sent only to your " +
            "proxy. Both Cloudflare's free tier and the proxy itself cost nothing to run."
    else
        "The token is stored only encrypted on this phone and sent only to the server " +
            "it belongs to. You can revoke it on the server at any time."

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            steps.forEachIndexed { i, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.size(22.dp)
                            .background(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("${i + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold)
                    }
                    Text(step, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f))
                }
            }
            Footer(footer)
        }
    }
}
