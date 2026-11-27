import "jsr:@supabase/functions-js/edge-runtime.d.ts";
import { createClient } from "npm:@supabase/supabase-js@2";

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Content-Type": "application/json",
};

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: cors });

const projectUrl = Deno.env.get("SUPABASE_URL")!;
const anonKey = Deno.env.get("SUPABASE_ANON_KEY")!;
const secretKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")
  ?? (() => {
    const keys = Deno.env.get("SUPABASE_SECRET_KEYS");
    return keys ? JSON.parse(keys).default : undefined;
  })();

if (!projectUrl || !anonKey || !secretKey) {
  throw new Error("Missing Supabase server environment");
}

const admin = createClient(projectUrl, secretKey, {
  auth: { autoRefreshToken: false, persistSession: false },
});

async function requireAdmin(req: Request) {
  const header = req.headers.get("Authorization") ?? "";
  const token = header.replace(/^Bearer\s+/i, "");
  if (!token || token === header) throw new Error("UNAUTHORIZED");
  const caller = createClient(projectUrl, anonKey, {
    auth: { autoRefreshToken: false, persistSession: false },
  });
  const { data, error } = await caller.auth.getUser(token);
  if (error || !data.user) throw new Error("UNAUTHORIZED");
  const { data: full, error: adminError } = await admin.auth.admin.getUserById(data.user.id);
  if (adminError || !full.user) throw new Error("UNAUTHORIZED");
  const meta = full.user.app_metadata ?? {};
  const roles = Array.isArray(meta.roles) ? meta.roles : [];
  if (meta.role !== "admin" && !roles.includes("admin")) throw new Error("FORBIDDEN");
  return full.user;
}

async function audit(adminId: string, action: string, targetId?: string, details: Record<string, unknown> = {}) {
  const { error } = await admin.from("admin_audit_logs").insert({
    admin_user_id: adminId, target_user_id: targetId ?? null, action, details,
  });
  if (error) console.error("audit insert failed", error.message);
}

function todayVietnamStart() {
  const parts = new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Ho_Chi_Minh", year: "numeric", month: "2-digit", day: "2-digit",
  }).formatToParts(new Date());
  const part = (type: string) => parts.find((p) => p.type === type)?.value ?? "";
  return `${part("year")}-${part("month")}-${part("day")}T00:00:00+07:00`;
}

async function allAuthUsers() {
  const users: any[] = [];
  for (let page = 1; page <= 30; page++) {
    const { data, error } = await admin.auth.admin.listUsers({ page, perPage: 1000 });
    if (error) throw error;
    users.push(...data.users);
    if (data.users.length < 1000) break;
  }
  return users;
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (req.method !== "POST") return json({ error: "METHOD_NOT_ALLOWED" }, 405);

  try {
    const actor = await requireAdmin(req);
    const body = await req.json();
    const action = String(body.action ?? "");

    if (action === "dashboard") {
      const [videos, transactionsToday, transactionsAll, errors] = await Promise.all([
        admin.from("videos").select("id", { count: "exact", head: true }),
        admin.from("transactions").select("id", { count: "exact", head: true })
          .eq("status", "success").gte("created_at", todayVietnamStart()),
        admin.from("transactions").select("id", { count: "exact", head: true }).eq("status", "success"),
        admin.from("error_logs").select("id,user_id,account_id,http_status,error_code,message,created_at")
          .order("created_at", { ascending: false }).limit(30),
      ]);
      if (videos.error) throw videos.error;
      if (transactionsToday.error) throw transactionsToday.error;
      if (transactionsAll.error) throw transactionsAll.error;
      if (errors.error) throw errors.error;
      const ids = [...new Set((errors.data ?? []).map((x: any) => x.user_id).filter(Boolean))];
      const profiles = ids.length
        ? await admin.from("poco_profiles").select("user_id,account_id,display_name").in("user_id", ids)
        : { data: [], error: null };
      if (profiles.error) throw profiles.error;
      const profileMap = new Map((profiles.data ?? []).map((p: any) => [p.user_id, p]));
      return json({
        totalVideos: videos.count ?? 0,
        successfulTransactionsToday: transactionsToday.count ?? 0,
        totalSuccessfulTransactions: transactionsAll.count ?? 0,
        errorLogs: (errors.data ?? []).map((e: any) => ({
          ...e, profile: profileMap.get(e.user_id) ?? null,
        })),
      });
    }

    if (action === "users") {
      const term = String(body.query ?? "").trim();
      const selectFields = "user_id,account_id,display_name,nickname,avatar_url,plan,pro_expires_at,pro_permanent,status,ban_reason,daily_used,api_error,api_error_count,updated_at";
      let query = admin.from("poco_profiles").select(selectFields).order("updated_at", { ascending: false }).limit(150);
      if (term.includes("@")) {
        const matching = (await allAuthUsers()).filter((u: any) => u.email?.toLowerCase().includes(term.toLowerCase()));
        const ids = matching.map((u: any) => u.id);
        if (!ids.length) return json({ users: [] });
        query = query.in("user_id", ids);
        const { data, error } = await query;
        if (error) throw error;
        const emails = new Map(matching.map((u: any) => [u.id, u.email]));
        return json({ users: (data ?? []).map((p: any) => ({ ...p, email: emails.get(p.user_id) ?? null })) });
      }
      if (term) {
        const safe = term.replace(/[,%()]/g, " ").trim();
        if (/^\d{6}$/.test(safe)) query = query.eq("account_id", "MC-A" + safe);
        else query = query.or("account_id.ilike.%"+safe+"%,display_name.ilike.%"+safe+"%,nickname.ilike.%"+safe+"%");
      }
      const { data, error } = await query;
      if (error) throw error;
      return json({ users: (data ?? []).map((p: any) => ({ ...p, email: null })) });
    }

    if (action === "user_detail") {
      const userId = String(body.userId ?? "");
      const [{ data: profile, error }, auth] = await Promise.all([
        admin.from("poco_profiles").select("*").eq("user_id", userId).single(),
        admin.auth.admin.getUserById(userId),
      ]);
      if (error) throw error;
      if (auth.error) throw auth.error;
      return json({ profile, email: auth.data.user.email ?? null });
    }

    if (action === "grant_pro") {
      const userId = String(body.userId ?? "");
      const days = body.days === null ? null : Number(body.days);
      const permanent = body.permanent === true;
      if (!permanent && ![30, 90].includes(days)) return json({ error: "INVALID_PRO_PERIOD" }, 400);
      const { data, error } = await admin.rpc("admin_grant_pro", {
        p_user_id: userId, p_days: days, p_permanent: permanent,
      });
      if (error) throw error;
      const { data: profile, error: profileError } = await admin.from("poco_profiles").select("account_id").eq("user_id", userId).single();
      if (profileError) throw profileError;
      const { error: txError } = await admin.from("transactions").insert({
        user_id: userId, account_id: profile.account_id, provider: "manual",
        amount: 0, currency: "VND", status: "success", plan_days: permanent ? null : days,
        note: permanent ? "Cấp Pro vĩnh viễn thủ công" : "Gia hạn Pro thủ công +" + days + " ngày",
        completed_at: new Date().toISOString()
      });
      if (txError) throw txError;
      await audit(actor.id, "grant_pro", userId, { days, permanent, expiresAt: data });
      return json({ ok: true, expiresAt: data });
    }

    if (action === "downgrade_free") {
      const userId = String(body.userId ?? "");
      const { error } = await admin.from("poco_profiles").update({
        plan: "free", pro_expires_at: null, pro_permanent: false, updated_at: new Date().toISOString(),
      }).eq("user_id", userId);
      if (error) throw error;
      await audit(actor.id, "downgrade_free", userId);
      return json({ ok: true });
    }

    if (action === "set_ban") {
      const userId = String(body.userId ?? "");
      const banned = body.banned === true;
      const reason = String(body.reason ?? "").trim();
      if (banned && !reason) return json({ error: "BAN_REASON_REQUIRED" }, 400);
      const { error } = await admin.from("poco_profiles").update({
        status: banned ? "banned" : "active",
        ban_reason: banned ? reason.slice(0, 1000) : null,
        updated_at: new Date().toISOString(),
      }).eq("user_id", userId);
      if (error) throw error;
      await audit(actor.id, banned ? "ban_user" : "unban_user", userId, { reason: banned ? reason : null });
      return json({ ok: true });
    }

    if (action === "reset_daily") {
      const userId = String(body.userId ?? "");
      const { error } = await admin.from("poco_profiles").update({ daily_used: 0, updated_at: new Date().toISOString() }).eq("user_id", userId);
      if (error) throw error;
      await audit(actor.id, "reset_daily", userId);
      return json({ ok: true });
    }

    if (action === "clear_api_errors") {
      const userId = String(body.userId ?? "");
      const { error } = await admin.from("poco_profiles").update({
        api_error: null, api_error_count: 0, updated_at: new Date().toISOString(),
      }).eq("user_id", userId);
      if (error) throw error;
      await audit(actor.id, "clear_api_errors", userId);
      return json({ ok: true });
    }

    if (action === "delete_error_log") {
      const id = Number(body.id);
      const { error } = await admin.from("error_logs").delete().eq("id", id);
      if (error) throw error;
      await audit(actor.id, "delete_error_log", undefined, { logId: id });
      return json({ ok: true });
    }

    if (action === "tickets") {
      const { data, error } = await admin.from("tickets").select("*").order("created_at", { ascending: false }).limit(200);
      if (error) throw error;
      const ids = [...new Set((data ?? []).map((x: any) => x.user_id).filter(Boolean))];
      const profiles = ids.length ? await admin.from("poco_profiles").select("user_id,account_id,display_name,avatar_url").in("user_id", ids) : { data: [], error: null };
      if (profiles.error) throw profiles.error;
      const map = new Map((profiles.data ?? []).map((p: any) => [p.user_id, p]));
      return json({ tickets: (data ?? []).map((t: any) => ({ ...t, profile: map.get(t.user_id) ?? null })) });
    }

    if (action === "reply_ticket") {
      const id = String(body.id ?? "");
      const reply = String(body.reply ?? "").trim();
      if (!reply) return json({ error: "REPLY_REQUIRED" }, 400);
      const { error } = await admin.from("tickets").update({
        admin_reply: reply.slice(0, 5000), status: "answered",
        replied_at: new Date().toISOString(), updated_at: new Date().toISOString(),
      }).eq("id", id);
      if (error) throw error;
      await audit(actor.id, "reply_ticket", undefined, { ticketId: id });
      return json({ ok: true });
    }

    if (action === "transactions") {
      const { data, error } = await admin.from("transactions").select("*").order("created_at", { ascending: false }).limit(300);
      if (error) throw error;
      const ids = [...new Set((data ?? []).map((x: any) => x.user_id).filter(Boolean))];
      const profiles = ids.length ? await admin.from("poco_profiles").select("user_id,account_id,display_name").in("user_id", ids) : { data: [], error: null };
      if (profiles.error) throw profiles.error;
      const map = new Map((profiles.data ?? []).map((p: any) => [p.user_id, p]));
      return json({ transactions: (data ?? []).map((t: any) => ({ ...t, profile: map.get(t.user_id) ?? null })) });
    }

    return json({ error: "UNKNOWN_ACTION" }, 400);
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    const status = message === "UNAUTHORIZED" ? 401 : message === "FORBIDDEN" ? 403 : 500;
    if (status === 500) console.error("admin-api error", message);
    return json({ error: status === 500 ? "SERVER_ERROR" : message }, status);
  }
});
