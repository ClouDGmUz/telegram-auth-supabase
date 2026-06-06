package com.example.telegramauth

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.auth.user.UserSession
import io.github.jan.supabase.createSupabaseClient
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.telegram.login.TelegramLogin

// ─── Configuration ───────────────────────────────────────────────────────────

private const val SUPABASE_URL = "https://YOUR_PROJECT.supabase.co"
private const val SUPABASE_ANON_KEY = "your_anon_key"
private const val TELEGRAM_BOT_ID = "your_bot_client_id"
private const val TELEGRAM_REDIRECT_HOST = "appNUMBER-login.tg.dev" // from BotFather
private const val TELEGRAM_REDIRECT_URI = "https://$TELEGRAM_REDIRECT_HOST/tglogin"

// ─── Supabase Client ─────────────────────────────────────────────────────────

val supabase = createSupabaseClient(
    supabaseUrl = SUPABASE_URL,
    supabaseKey = SUPABASE_ANON_KEY
) {
    install(Auth)
}

// ─── Activity ────────────────────────────────────────────────────────────────

class MainActivity : AppCompatActivity() {

    private var authLoading by mutableStateOf(false)
    private var authError by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Initialize Telegram Login SDK
        TelegramLogin.init(
            clientId = TELEGRAM_BOT_ID,
            redirectUri = TELEGRAM_REDIRECT_URI,
            scopes = listOf("profile", "phone")
        )

        handleTelegramIntent(intent)

        setContent {
            MaterialTheme {
                var isLoggedIn by mutableStateOf(false)

                LaunchedEffect(Unit) {
                    supabase.auth.sessionStatus.collect { status ->
                        isLoggedIn = status is SessionStatus.Authenticated
                    }
                }

                if (isLoggedIn) {
                    // Your main app content
                    LoggedInScreen()
                } else {
                    LoginScreen(
                        loading = authLoading,
                        error = authError,
                        onLogin = { TelegramLogin.startLogin(this@MainActivity) }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleTelegramIntent(intent)
    }

    private fun handleTelegramIntent(intent: Intent?) {
        intent?.data?.let { uri ->
            if (uri.host == TELEGRAM_REDIRECT_HOST) {
                authLoading = true
                authError = null
                TelegramLogin.handleLoginResponse(uri,
                    onSuccess = { loginData ->
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                exchangeToken(loginData.idToken)
                            } catch (e: Exception) {
                                authError = e.message
                            } finally {
                                authLoading = false
                            }
                        }
                    },
                    onError = { error ->
                        authLoading = false
                        authError = error.message
                    }
                )
            }
        }
    }
}

// ─── Token Exchange ──────────────────────────────────────────────────────────

@OptIn(kotlin.time.ExperimentalTime::class)
private suspend fun exchangeToken(idToken: String) {
    val body = buildJsonObject { put("id_token", idToken) }
    val client = HttpClient()
    val response = client.post("$SUPABASE_URL/functions/v1/telegram-auth") {
        header("apikey", SUPABASE_ANON_KEY)
        header("Authorization", "Bearer $SUPABASE_ANON_KEY")
        header("Content-Type", "application/json")
        setBody(body.toString())
    }
    val json = Json.parseToJsonElement(response.bodyAsText()).jsonObject
    client.close()

    val accessToken = json["access_token"]?.jsonPrimitive?.content
        ?: throw Exception(json["error"]?.jsonPrimitive?.content ?: "Unknown error")
    val refreshToken = json["refresh_token"]!!.jsonPrimitive.content

    supabase.auth.importSession(
        UserSession(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresIn = 3600,
            tokenType = "bearer",
            user = null
        )
    )
}

// ─── UI ──────────────────────────────────────────────────────────────────────

@Composable
fun LoginScreen(loading: Boolean, error: String?, onLogin: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("My App", style = MaterialTheme.typography.headlineLarge)
        Spacer(modifier = Modifier.height(48.dp))

        if (loading) {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(16.dp))
            Text("Signing in...")
        } else {
            Button(onClick = onLogin) {
                Text("Sign in with Telegram")
            }
        }

        error?.let {
            Spacer(modifier = Modifier.height(16.dp))
            Text(it, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
fun LoggedInScreen() {
    val user = supabase.auth.currentUserOrNull()
    val name = user?.userMetadata?.get("full_name")?.jsonPrimitive?.content ?: "User"

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("Welcome, $name!", style = MaterialTheme.typography.headlineMedium)
        Spacer(modifier = Modifier.height(16.dp))
        Button(onClick = {
            CoroutineScope(Dispatchers.IO).launch { supabase.auth.signOut() }
        }) {
            Text("Sign Out")
        }
    }
}
