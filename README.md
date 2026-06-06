# Telegram Native Auth for Supabase (Android)

Authenticate Android users with their Telegram account using the official [Telegram Login SDK](https://github.com/TelegramMessenger/telegram-login-android) and [Supabase](https://supabase.com).

No browser redirects. No WebViews. Opens the Telegram app directly.

## Why?

Supabase doesn't have a built-in Telegram provider, and their Custom OIDC provider fails because Telegram has no UserInfo endpoint. This solution bypasses that entirely using:

1. **Telegram Native SDK** → gets a signed JWT (id_token) from the Telegram app
2. **Supabase Edge Function** → verifies the JWT and creates a Supabase session

## Flow

```
User taps "Sign in with Telegram"
    → Telegram app opens → User confirms
    → id_token (JWT) returned to your app
    → App sends id_token to Edge Function
    → Edge Function verifies JWT against Telegram's JWKS
    → Creates/finds user in Supabase Auth
    → Returns access_token + refresh_token
    → App imports session → Done ✓
```

## Setup

### 1. BotFather Configuration

1. Open [@BotFather](https://t.me/BotFather) → your bot → **Bot Settings → Web Login**
2. Note your **Client ID** (numeric bot ID)
3. Under **Native Login** → **Add Native App**:
   - **Package Name**: your app's applicationId (e.g., `com.example.myapp`)
   - **SHA-256 Fingerprint**: run `./gradlew signingReport` and copy the SHA-256
4. You'll get a redirect link like `https://app{NUMBER}-login.tg.dev`

### 2. Supabase Setup

1. **Enable Email provider** in Dashboard → Authentication → Providers → Email
2. **Deploy the Edge Function**:

```bash
cd supabase-function
supabase functions deploy telegram-auth --no-verify-jwt
supabase secrets set TELEGRAM_BOT_ID=your_bot_client_id
```

### 3. Android Dependencies

Add GitHub Packages repo to `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://maven.pkg.github.com/TelegramMessenger/telegram-login-android")
            credentials {
                username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_USERNAME")
                password = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GITHUB_TOKEN")
            }
        }
    }
}
```

> You need a GitHub Personal Access Token with `read:packages` scope. Set `gpr.user` and `gpr.key` in `~/.gradle/gradle.properties`.

Add to `app/build.gradle.kts`:

```kotlin
dependencies {
    implementation("org.telegram:login-sdk:1.0.0")
    implementation("io.github.jan-tennert.supabase:supabase-kt:3.6.0")
    implementation("io.github.jan-tennert.supabase:auth-kt:3.6.0")
    implementation("io.ktor:ktor-client-android:3.4.3")
}
```

### 4. AndroidManifest.xml

```xml
<uses-permission android:name="android.permission.INTERNET" />

<activity
    android:name=".MainActivity"
    android:launchMode="singleTask"
    android:exported="true">
    
    <!-- Telegram login callback -->
    <intent-filter android:autoVerify="true">
        <action android:name="android.intent.action.VIEW" />
        <category android:name="android.intent.category.DEFAULT" />
        <category android:name="android.intent.category.BROWSABLE" />
        <data
            android:scheme="https"
            android:host="app{NUMBER}-login.tg.dev"
            android:pathPrefix="/tglogin" />
    </intent-filter>
</activity>
```

Replace `{NUMBER}` with the number from your BotFather redirect link.

### 5. Kotlin Code

See [`android-example/`](android-example/) for a complete working example.

**Initialize** (in `onCreate`):
```kotlin
TelegramLogin.init(
    clientId = "YOUR_BOT_CLIENT_ID",
    redirectUri = "https://app{NUMBER}-login.tg.dev/tglogin",
    scopes = listOf("profile", "phone")
)
```

**Start login**:
```kotlin
TelegramLogin.startLogin(activity)
```

**Handle callback** (in `onNewIntent`):
```kotlin
intent.data?.let { uri ->
    if (uri.host == "app{NUMBER}-login.tg.dev") {
        TelegramLogin.handleLoginResponse(uri,
            onSuccess = { loginData ->
                // Exchange token with Edge Function
                exchangeToken(loginData.idToken)
            },
            onError = { error -> /* handle error */ }
        )
    }
}
```

**Exchange token**:
```kotlin
suspend fun exchangeToken(idToken: String) {
    val client = HttpClient()
    val response = client.post("$SUPABASE_URL/functions/v1/telegram-auth") {
        header("apikey", SUPABASE_ANON_KEY)
        header("Authorization", "Bearer $SUPABASE_ANON_KEY")
        header("Content-Type", "application/json")
        setBody("""{"id_token":"$idToken"}""")
    }
    val json = Json.parseToJsonElement(response.bodyAsText()).jsonObject
    
    supabase.auth.importSession(UserSession(
        accessToken = json["access_token"]!!.jsonPrimitive.content,
        refreshToken = json["refresh_token"]!!.jsonPrimitive.content,
        expiresIn = 3600,
        tokenType = "bearer",
        user = null
    ))
    client.close()
}
```

## User Data

After login, the user's Telegram profile is stored in Supabase Auth `user_metadata`:

```json
{
  "telegram_id": "1234567890",
  "full_name": "John Doe",
  "username": "johndoe",
  "avatar_url": "https://t.me/i/userpic/...",
  "phone": "+998901234567"
}
```

Access it with:
```kotlin
val user = supabase.auth.currentUserOrNull()
val name = user?.userMetadata?.get("full_name")?.jsonPrimitive?.content
```

## Security

- **JWT verification**: The Edge Function verifies the id_token signature against [Telegram's JWKS](https://oauth.telegram.org/.well-known/jwks.json) — tokens can't be forged
- **Audience check**: Verifies the token was issued for your bot specifically
- **No secrets on client**: Bot token and service role key stay in Edge Function environment
- **`--no-verify-jwt`**: Required because unauthenticated users call this endpoint. The `apikey` header still provides rate limiting.

## File Structure

```
├── README.md
├── supabase-function/
│   └── telegram-auth/
│       └── index.ts          # Edge Function
└── android-example/
    └── TelegramAuth.kt       # Complete Kotlin example
```

## Troubleshooting

| Error | Fix |
|-------|-----|
| `UNAUTHORIZED_INVALID_JWT_FORMAT` | Deploy with `--no-verify-jwt` |
| `UNAUTHORIZED_NO_AUTH_HEADER` | Add both `apikey` and `Authorization: Bearer <anon_key>` headers |
| `Email logins are disabled` | Enable Email provider in Supabase Dashboard |
| `Invalid login credentials` | User was created without password. Redeploy the function (it now sets password on update) |
| Deep link not received | Check `launchMode="singleTask"` and intent filter host matches exactly |
| Token length=0 | SHA-256 fingerprint not registered in BotFather Native Login |

## License

MIT
