import { createClient } from "jsr:@supabase/supabase-js@2";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL") ?? "";
const SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

async function edgeConfig(
  db: ReturnType<typeof createClient>,
  key: string,
): Promise<string> {
  const { data, error } = await db.rpc("edge_config", { p_key: key });
  if (error) return "";
  return typeof data === "string" ? data.trim() : "";
}

function timingSafeEqualStr(a: string, b: string): boolean {
  if (!a || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) {
    diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  }
  return diff === 0;
}

function midtransCoreBaseUrl(env: string): string {
  return env === "production"
    ? "https://api.midtrans.com"
    : "https://api.sandbox.midtrans.com";
}

function basicAuthHeader(serverKey: string): string {
  return "Basic " + btoa(`${serverKey}:`);
}

function isMidtransPaid(jsonBody: Record<string, unknown>, expectedAmount: number, expectedOrderId: string): boolean {
  const code = String(jsonBody.status_code ?? "").trim();
  const status = String(jsonBody.transaction_status ?? "").trim().toLowerCase();
  const fraud = String(jsonBody.fraud_status ?? "").trim().toLowerCase();
  const currency = String(jsonBody.currency ?? "IDR").trim().toUpperCase();
  const amount = Math.round(Number(jsonBody.gross_amount ?? NaN));
  const orderId = String(jsonBody.order_id ?? "").trim();

  if (code !== "200" || orderId !== expectedOrderId || currency !== "IDR") return false;
  if (!Number.isFinite(amount) || amount !== expectedAmount) return false;
  return status === "settlement" || (status === "capture" && fraud === "accept");
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") {
    return json({ error: "Method not allowed" }, 405);
  }
  if (!SUPABASE_URL || !SERVICE_ROLE_KEY) {
    return json({ error: "Server not configured" }, 500);
  }

  const db = createClient(SUPABASE_URL, SERVICE_ROLE_KEY, {
    auth: { autoRefreshToken: false, persistSession: false },
  });

  const authHeader = (req.headers.get("Authorization") ?? "").replace(/^Bearer\s+/i, "").trim();
  const providedSecret = (req.headers.get("x-notify-secret") ?? "").trim();
  const expectedSecret = (Deno.env.get("NOTIFY_SECRET") ?? "").trim() ||
    await edgeConfig(db, "notify_secret");

  const authorized =
    (SERVICE_ROLE_KEY && timingSafeEqualStr(authHeader, SERVICE_ROLE_KEY)) ||
    (expectedSecret && timingSafeEqualStr(providedSecret, expectedSecret));

  if (!authorized) {
    return json({ error: "Unauthorized" }, 401);
  }

  const nowIso = new Date().toISOString();
  const { data: candidates, error: qErr } = await db
    .from("orders")
    .select("id, status, payment_method, payment_status, expires_at, payment_expires_at, total_idr")
    .eq("status", "pending")
    .in("payment_status", ["unpaid", "rejected"])
    .or(`expires_at.lte.${nowIso},payment_expires_at.lte.${nowIso}`)
    .order("created_at", { ascending: true })
    .limit(25);

  if (qErr) {
    console.error("auto-cancel query failed:", qErr.message);
    return json({ error: "Failed to query expired orders" }, 500);
  }

  if (!candidates || candidates.length === 0) {
    return json({ ok: true, processed: 0, settled_instead: 0, cancelled: 0 });
  }

  const serverKey = (Deno.env.get("MIDTRANS_SERVER_KEY") ?? "").trim() ||
    await edgeConfig(db, "midtrans_server_key");

  let settledInstead = 0;
  let cancelled = 0;
  let skipped = 0;

  for (const ord of candidates) {
    const deadlineRaw = ord.expires_at ?? ord.payment_expires_at;
    const deadlineMs = deadlineRaw ? Date.parse(deadlineRaw) : NaN;
    if (!Number.isFinite(deadlineMs) || deadlineMs > Date.now()) {
      continue;
    }

    const { data: tx } = await db
      .from("payment_transactions")
      .select("id, gateway_order_id, gateway_transaction_id, environment, status, gross_amount")
      .eq("order_id", ord.id)
      .maybeSingle();

    if (tx && tx.gateway_order_id && serverKey) {
      const env = String(tx.environment ?? "sandbox").toLowerCase() === "production"
        ? "production"
        : "sandbox";
      const keyEnv = serverKey.startsWith("SB-") ? "sandbox" : "production";

      if (keyEnv === env) {
        try {
          const statusRes = await fetch(
            `${midtransCoreBaseUrl(env)}/v2/${encodeURIComponent(tx.gateway_order_id)}/status`,
            {
              method: "GET",
              headers: {
                Accept: "application/json",
                Authorization: basicAuthHeader(serverKey),
              },
              signal: AbortSignal.timeout(8_000),
            },
          );

          if (statusRes.ok) {
            const rawStatus = await statusRes.json().catch(() => ({}));
            const statusJson = (rawStatus && typeof rawStatus === "object" && !Array.isArray(rawStatus))
              ? (rawStatus as Record<string, unknown>)
              : {};

            if (isMidtransPaid(statusJson, Number(tx.gross_amount ?? ord.total_idr), tx.gateway_order_id)) {
              const verifiedTxId = String(statusJson.transaction_id ?? tx.gateway_transaction_id ?? "").trim();
              const { signature_key: _sig, ...safeJson } = statusJson;
              const { data: finRes } = await db.rpc("finalize_gateway_payment", {
                p_gateway_order_id: tx.gateway_order_id,
                p_gateway_tx_id: verifiedTxId,
                p_raw_notification: safeJson,
              });
              if ((finRes as Record<string, unknown> | null)?.ok) {
                settledInstead++;
                continue;
              }
            }

            const gwStatus = String(statusJson.transaction_status ?? "").trim().toLowerCase();
            if (gwStatus === "pending") {
              // Explicitly expire active pending transaction in Midtrans before cancelling locally
              await fetch(
                `${midtransCoreBaseUrl(env)}/v2/${encodeURIComponent(tx.gateway_order_id)}/expire`,
                {
                  method: "POST",
                  headers: {
                    Accept: "application/json",
                    "Content-Type": "application/json",
                    Authorization: basicAuthHeader(serverKey),
                  },
                  signal: AbortSignal.timeout(8_000),
                },
              ).catch((e) => console.warn(`Midtrans expire failed for ${tx.gateway_order_id}:`, e));
            }
          }
        } catch (err) {
          console.warn(`Midtrans pre-cancel check error for order=${ord.id}:`, err);
        }
      }
    }

    const { data: expRes, error: expErr } = await db.rpc("expire_order_atomic", {
      p_order_id: ord.id,
      p_reason: "Otomatis dibatalkan (batas waktu pembayaran habis)",
    });

    if (expErr) {
      console.error(`expire_order_atomic failed for order=${ord.id}:`, expErr.message);
      continue;
    }
    if ((expRes as Record<string, unknown> | null)?.skipped) {
      skipped++;
    } else if ((expRes as Record<string, unknown> | null)?.ok) {
      cancelled++;
    }
  }

  return json({
    ok: true,
    processed: candidates.length,
    settled_instead: settledInstead,
    cancelled,
    skipped,
  });
});
