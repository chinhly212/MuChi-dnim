import "jsr:@supabase/functions-js/edge-runtime.d.ts";
import { createClient } from "npm:@supabase/supabase-js@2";

const headers = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Content-Type": "application/json",
};
const response = (data: unknown, status = 200) =>
  new Response(JSON.stringify(data), { status, headers });

const url = Deno.env.get("SUPABASE_URL")!;
const anon = Deno.env.get("SUPABASE_ANON_KEY")!;
const secret = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")
  ?? (() => {
    const keys = Deno.env.get("SUPABASE_SECRET_KEYS");
    return keys ? JSON.parse(keys).default : undefined;
  })();
const admin = createClient(url, secret!, { auth: { autoRefreshToken: false, persistSession: false } });

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers });
  if (req.method !== "POST") return response({ error: "METHOD_NOT_ALLOWED" }, 405);
  try {
    const auth = req.headers.get("Authorization") ?? "";
    const token = auth.replace(/^Bearer\s+/i, "");
    if (!token || token === auth) return response({ error: "UNAUTHORIZED" }, 401);
    const caller = createClient(url, anon, { auth: { autoRefreshToken: false, persistSession: false } });
    const { data: userData, error: authError } = await caller.auth.getUser(token);
    if (authError || !userData.user) return response({ error: "UNAUTHORIZED" }, 401);
    const userId = userData.user.id;
    const body = await req.json();
    const { data: profile, error: profileError } = await admin.from("poco_profiles")
      .select("account_id").eq("user_id", userId).single();
    if (profileError) throw profileError;

    if (body.action === "account_status") {
      const { data: account, error: accountError } = await admin.from("poco_profiles")
        .select("plan,pro_expires_at,pro_permanent,status,ban_reason,daily_used")
        .eq("user_id", userId).single();
      if (accountError) throw accountError;
      const activePro = account.plan === "pro" &&
        (account.pro_permanent === true ||
          (account.pro_expires_at && new Date(account.pro_expires_at).getTime() > Date.now()));
      return response({
        ok: true,
        plan: activePro ? "pro" : "free",
        proExpiresAt: account.pro_expires_at,
        proPermanent: account.pro_permanent === true,
        status: account.status ?? "active",
        banReason: account.ban_reason,
        dailyUsed: account.daily_used ?? 0
      });
    }

    if (body.action === "report_error") {
      const { count, error: countError } = await admin.from("error_logs").select("id", { count: "exact", head: true })
        .eq("user_id", userId).gte("created_at", new Date(Date.now() - 60 * 60 * 1000).toISOString());
      if (countError) throw countError;
      if ((count ?? 0) >= 50) return response({ error: "RATE_LIMITED" }, 429);
      const { data, error } = await admin.from("error_logs").insert({
        user_id: userId, account_id: profile.account_id,
        http_status: Number(body.httpStatus) || null,
        error_code: String(body.errorCode ?? "").slice(0, 120) || null,
        message: String(body.message ?? "App error").slice(0, 2000),
        source: String(body.source ?? "android").slice(0, 80),
      }).select("id").single();
      if (error) throw error;
      return response({ ok: true, id: data.id });
    }

    if (body.action === "create_ticket") {
      const message = String(body.message ?? "").trim();
      if (!message) return response({ error: "MESSAGE_REQUIRED" }, 400);
      const { count, error: countError } = await admin.from("tickets").select("id", { count: "exact", head: true })
        .eq("user_id", userId).gte("created_at", new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString());
      if (countError) throw countError;
      if ((count ?? 0) >= 5) return response({ error: "TICKET_LIMIT_REACHED" }, 429);
      const { data, error } = await admin.from("tickets").insert({
        user_id: userId, account_id: profile.account_id,
        category: String(body.category ?? "support").slice(0, 60),
        subject: String(body.subject ?? "Yêu cầu hỗ trợ").slice(0, 200),
        message: message.slice(0, 5000),
      }).select("id").single();
      if (error) throw error;
      return response({ ok: true, id: data.id });
    }

    return response({ error: "UNKNOWN_ACTION" }, 400);
  } catch (error) {
    console.error("user-support error", error instanceof Error ? error.message : String(error));
    return response({ error: "SERVER_ERROR" }, 500);
  }
});
