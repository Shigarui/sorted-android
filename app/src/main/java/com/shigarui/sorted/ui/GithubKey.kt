package com.shigarui.sorted.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.WatchChecks
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.GithubGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun keyMessage(result: GithubGate.KeyTest) = when (result) {
    GithubGate.KeyTest.WORKS -> "GitHub accepted the key."
    GithubGate.KeyTest.BROAD -> "GitHub accepted the key, but it can do more than read public projects. A key without extra permissions is safer."
    GithubGate.KeyTest.REJECTED -> "GitHub rejected this key. Sorted keeps using public access. Check that you copied all of it and that it has not expired."
}

/** Manage watches → GitHub key. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GithubKeySettings() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by WatchChecks.revision.collectAsState()
    var open by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(App.prefs.githubKey.isNotEmpty()) }
    var input by remember { mutableStateOf("") } // never saved with the screen state
    var testing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val rejected = remember(revision, saved, testing) { AppFeeds.gate?.keyRejected == true }
    TextButton(onClick = { open = !open }) {
        Text("GitHub key · " + if (rejected) "Rejected, using public access" else if (saved) "On" else "Off")
    }
    if (!open) return
    fun test() {
        testing = true
        message = "Testing the key…"
        scope.launch {
            try {
                message = keyMessage(AppFeeds.testKey())
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppFeeds.CheckError) {
                message = "Key saved. " + e.reason
            } catch (e: Exception) {
                AppLog.e("GithubKey", "Key test failed", e)
                message = "Key saved, but GitHub could not be reached to test it."
            } finally {
                testing = false
                WatchChecks.revision.update { it + 1 }
            }
        }
    }
    Text("Optional. Most people do not need this. A key from your own GitHub account raises the limit from 60 to 5,000 checks an hour. " +
        "Create a fine-grained token with Public repositories access and no added permissions. " +
        "To list and track your own private projects, choose All repositories or Only select repositories instead, and add Contents as read-only. Only select repositories does not include ones you create later. " +
        "Sorted encrypts it on this device, sends it only to api.github.com, and leaves it out of backups, list sync and shared logs.", color = Pal.Text)
    OutlinedTextField(input, { input = it.trim().take(300); message = "" }, singleLine = true, enabled = !testing,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().stickField(),
        label = { Text(if (saved) "GitHub key (saved; type to replace)" else "GitHub key") })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = input.isNotEmpty() && !testing, onClick = {
            if (!GithubGate.looksLikeKey(input)) message = "That does not look like a GitHub key. It should start with github_pat_ or ghp_."
            else {
                App.prefs.githubKey = input
                input = ""
                saved = true
                test()
            }
        }) { Text("Save and test") }
        if (saved) {
            TextButton(enabled = !testing, onClick = { test() }) { Text("Test again") }
            TextButton(enabled = !testing, onClick = {
                App.prefs.githubKey = ""
                input = ""
                saved = false
                message = "Key removed from this device. To cancel it completely, delete it on GitHub too."
            }) { Text("Forget key") }
        }
        TextButton(onClick = {
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/settings/personal-access-tokens/new"))) }
                .onFailure { message = "Open github.com/settings/personal-access-tokens in a browser." }
        }) { Text("Create a key on GitHub") }
    }
    if (message.isNotEmpty()) Text(message, color = Pal.Gold)
}
