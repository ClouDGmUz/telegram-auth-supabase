import { createClient } from "https://esm.sh/@supabase/supabase-js@2"
import * as jose from "https://deno.land/x/jose@v5.2.0/index.ts"

const TELEGRAM_JWKS_URL = "https://oauth.telegram.org/.well-known/jwks.json"
const TELEGRAM_ISSUER = "https://oauth.telegram.org"

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") {
    return new Response(null, {
      status: 204,
      headers: {
        "Access-Control-Allow-Origin": "*",
        "Access-Control-Allow-Headers": "authorization, content-type, apikey",
      },
    })
  }

  try {
    const { id_token } = await req.json()
    if (!id_token) {
      return error("Missing id_token", 400)
    }

    // Verify Telegram's JWT signature against their public keys
    const jwks = jose.createRemoteJWKSet(new URL(TELEGRAM_JWKS_URL))
    const { payload } = await jose.jwtVerify(id_token, jwks, {
      issuer: TELEGRAM_ISSUER,
      audience: Deno.env.get("TELEGRAM_BOT_ID")!,
    })

    // Extract user info from verified token
    const telegramId = payload.sub || String(payload.id)
    const name = (payload.name as string) || "User"
    const username = (payload.preferred_username as string) || ""
    const picture = (payload.picture as string) || ""
    const phone = (payload.phone_number as string) || ""

    // Create Supabase admin client
    const supabase = createClient(
      Deno.env.get("SUPABASE_URL")!,
      Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!
    )

    // Deterministic credentials for this Telegram user
    const email = `tg_${telegramId}@telegram.local`
    const password = `tg_${telegramId}_${Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!.slice(0, 16)}`

    // Find or create user
    const { data: { users } } = await supabase.auth.admin.listUsers()
    let user = users.find((u: any) => u.email === email)

    if (!user) {
      const { data, error: createErr } = await supabase.auth.admin.createUser({
        email,
        password,
        email_confirm: true,
        phone_confirm: true,
        phone: phone || undefined,
        user_metadata: {
          telegram_id: telegramId,
          full_name: name,
          username,
          avatar_url: picture,
          phone,
        },
        app_metadata: { provider: "telegram" },
      })
      if (createErr) return error(createErr.message, 500)
      user = data.user
    } else {
      // Update profile & reset password on every login
      await supabase.auth.admin.updateUserById(user.id, {
        password,
        phone: phone || undefined,
        user_metadata: {
          telegram_id: telegramId,
          full_name: name,
          username,
          avatar_url: picture,
          phone,
        },
      })
    }

    // Sign in to get session tokens
    const { data: session, error: signInErr } = await supabase.auth.signInWithPassword({
      email,
      password,
    })

    if (signInErr) return error(signInErr.message, 500)

    return new Response(
      JSON.stringify({
        access_token: session.session!.access_token,
        refresh_token: session.session!.refresh_token,
      }),
      {
        headers: {
          "Content-Type": "application/json",
          "Access-Control-Allow-Origin": "*",
        },
      }
    )
  } catch (e) {
    return error(e.message, 401)
  }
})

function error(msg: string, status = 400) {
  return new Response(JSON.stringify({ error: msg }), {
    status,
    headers: {
      "Content-Type": "application/json",
      "Access-Control-Allow-Origin": "*",
    },
  })
}
