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

async function sha512Hex(input: string): Promise<string> {
  const bytes = new TextEncoder().encode(input);
  const digest = await crypto.subtle.digest("SHA-512", bytes);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function timingSafeEqualStr(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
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

function redactPayload(raw: Record<string, unknown>): Record<string, unknown> {
  const { signature_key: _sig, ...safe } = raw;
  return safe;
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") {
    return json({ error: "Method not allowed" }, 405);
  }
  if (!SUPABASE_URL || !SERVICE_ROLE_KEY) {
    return json({ error: "Server not configured" }, 500);
  }

  let parsed: unknown;
  try {
    parsed = await req.json();
  } catch {
    return json({ error: "Invalid JSON payload" }, 400);
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    return json({ error: "Invalid JSON payload" }, 400);
  }
  const payload = parsed as Record<string, unknown>;
  const safePayload = redactPayload(payload);

  const orderId = String(payload.order_id ?? "").trim();
  const statusCode = String(payload.status_code ?? "").trim();
  const grossAmountRaw = String(payload.gross_amount ?? "").trim();
  const signatureKey = String(payload.signature_key ?? "").trim().toLowerCase();
  const txStatus = String(payload.transaction_status ?? "").trim().toLowerCase();
  const fraudStatus = String(payload.fraud_status ?? "").trim().toLowerCase();
  const gatewayTxId = String(payload.transaction_id ?? "").trim();

  if (!orderId || !statusCode || !grossAmountRaw || !signatureKey) {
    return json({ error: "Missing required notification fields" }, 400);
  }

  const db = createClient(SUPABASE_URL, SERVICE_ROLE_KEY, {
    auth: { autoRefreshToken: false, persistSession: false },
  });

  const serverKey = (Deno.env.get("MIDTRANS_SERVER_KEY") ?? "").trim() ||
    await edgeConfig(db, "midtrans_server_key");
  if (!serverKey) {
    return json({ error: "Gateway configuration unavailable" }, 500);
  }

  const expectedSig = (
    await sha512Hex(`${orderId}${statusCode}${grossAmountRaw}${serverKey}`)
  ).toLowerCase();

  if (!timingSafeEqualStr(expectedSig, signatureKey)) {
    console.warn(`Invalid Midtrans webhook signature for order_id=${orderId}`);
    return json({ error: "Invalid signature_key" }, 403);
  }

  const { data: txRow, error: txErr } = await db
    .from("payment_transactions")
    .select("id, order_id, gross_amount, status, environment")
    .eq("gateway_order_id", orderId)
    .maybeSingle();

  if (txErr) {
    console.error("payment_transactions lookup failed:", txErr.message);
    return json({ error: "Internal lookup error" }, 500);
  }
  if (!txRow) {
    return json({ ok: true, ignored: true, reason: "transaction_not_tracked" }, 200);
  }

  const incomingAmount = Math.round(Number(grossAmountRaw));
  if (!Number.isFinite(incomingAmount) || incomingAmount !== Number(txRow.gross_amount)) {
    console.warn(`Gross amount mismatch for ${orderId}: expected=${txRow.gross_amount}, got=${grossAmountRaw}`);
    return json({ error: "Amount mismatch" }, 400);
  }

  const env = String(txRow.environment ?? "sandbox").toLowerCase() === "production"
    ? "production"
    : "sandbox";
  const keyEnv = serverKey.startsWith("SB-") ? "sandbox" : "production";
  if (keyEnv !== env) {
    console.error(`Midtrans env/key mismatch for ${orderId}: txEnv=${env}, keyEnv=${keyEnv}`);
    return json({ error: "Gateway environment mismatch" }, 500);
  }

  if (
    statusCode === "200" &&
    (txStatus === "settlement" || (txStatus === "capture" && fraudStatus === "accept"))
  ) {
    // Fast-path idempotency: repeated settlement/capture delivery never re-deducts stock or fails on gateway re-fetch
    if (String(txRow.status ?? "").toLowerCase() === "paid") {
      return json({
        ok: true,
        action: "already_settled",
        idempotent: true,
        order_id: txRow.order_id,
      });
    }

    // Authoritative server-to-server verification prevents replayed pending/challenge signatures
    let verifiedJson: Record<string, unknown>;
    try {
      const verifyRes = await fetch(
        `${midtransCoreBaseUrl(env)}/v2/${encodeURIComponent(orderId)}/status`,
        {
          method: "GET",
          headers: {
            Accept: "application/json",
            Authorization: "Basic " + btoa(`${serverKey}:`),
          },
          signal: AbortSignal.timeout(10_000),
        },
      );
      if (!verifyRes.ok) {
        console.error(`Midtrans status re-verify HTTP ${verifyRes.status} for ${orderId}`);
        return json({ error: "Gateway verification failed" }, 502);
      }
      const rawVerified = await verifyRes.json();
      if (!rawVerified || typeof rawVerified !== "object" || Array.isArray(rawVerified)) {
        return json({ error: "Invalid gateway verification response" }, 502);
      }
      verifiedJson = redactPayload(rawVerified as Record<string, unknown>);
    } catch (err) {
      console.error("Midtrans status re-verify error:", err);
      return json({ error: "Gateway verification unavailable" }, 502);
    }

    const vCode = String(verifiedJson.status_code ?? "").trim();
    const vStatus = String(verifiedJson.transaction_status ?? "").trim().toLowerCase();
    const vFraud = String(verifiedJson.fraud_status ?? "").trim().toLowerCase();
    const vCurrency = String(verifiedJson.currency ?? "IDR").trim().toUpperCase();
    const vAmount = Math.round(Number(verifiedJson.gross_amount ?? NaN));
    const vOrderId = String(verifiedJson.order_id ?? "").trim();

    if (
      vOrderId !== orderId ||
      vCode !== "200" ||
      vCurrency !== "IDR" ||
      !Number.isFinite(vAmount) ||
      vAmount !== Number(txRow.gross_amount) ||
      !(vStatus === "settlement" || (vStatus === "capture" && vFraud === "accept"))
    ) {
      console.warn(`Midtrans authoritative verification rejected settlement for ${orderId}: status=${vStatus}, code=${vCode}, fraud=${vFraud}`);
      return json({ error: "Settlement verification mismatch" }, 403);
    }

    const verifiedTxId = String(verifiedJson.transaction_id ?? gatewayTxId).trim();
    const { data, error } = await db.rpc("finalize_gateway_payment", {
      p_gateway_order_id: orderId,
      p_gateway_tx_id: verifiedTxId,
      p_raw_notification: verifiedJson,
    });
    if (error || !(data as Record<string, unknown> | null)?.ok) {
      console.error("finalize_gateway_payment failed:", error?.message ?? JSON.stringify(data));
      return json({ error: "Failed to finalize payment" }, 500);
    }
    return json({ ok: true, action: "settled", result: data });
  }

  if (
    txStatus === "refund" ||
    txStatus === "partial_refund" ||
    txStatus === "chargeback" ||
    txStatus === "partial_chargeback"
  ) {
    const { data, error } = await db.rpc("reverse_gateway_payment", {
      p_gateway_order_id: orderId,
      p_gateway_status: txStatus,
      p_raw_notification: safePayload,
    });
    if (error || !(data as Record<string, unknown> | null)?.ok) {
      console.error("reverse_gateway_payment failed:", error?.message ?? JSON.stringify(data));
      return json({ error: "Failed to process reversal" }, 500);
    }
    return json({ ok: true, action: txStatus, result: data });
  }

  if (
    txStatus === "expire" ||
    txStatus === "cancel" ||
    txStatus === "deny" ||
    txStatus === "failure" ||
    (txStatus === "capture" && fraudStatus === "deny")
  ) {
    const { data, error } = await db.rpc("expire_gateway_payment", {
      p_gateway_order_id: orderId,
      p_gateway_status: txStatus === "capture" ? "deny" : txStatus,
      p_raw_notification: safePayload,
    });
    if (error || !(data as Record<string, unknown> | null)?.ok) {
      console.error("expire_gateway_payment failed:", error?.message ?? JSON.stringify(data));
      return json({ error: "Failed to expire payment" }, 500);
    }
    return json({ ok: true, action: txStatus, result: data });
  }

  if (String(txRow.status ?? "").toLowerCase() === "paid") {
    return json({
      ok: true,
      action: "already_settled",
      idempotent: true,
      order_id: txRow.order_id,
    });
  }

  const { error: updErr } = await db
    .from("payment_transactions")
    .update({
      gateway_transaction_id: gatewayTxId || undefined,
      raw_notification: safePayload,
      updated_at: new Date().toISOString(),
    })
    .eq("id", txRow.id)
    .eq("status", "pending");

  if (updErr) {
    console.error("pending payment_transactions update failed:", updErr.message);
    return json({ error: "Failed to update pending transaction" }, 500);
  }

  return json({ ok: true, action: "pending_acknowledged" });
});
