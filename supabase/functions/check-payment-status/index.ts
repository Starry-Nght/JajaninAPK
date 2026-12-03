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
    return json({ error: "Server belum dikonfigurasi." }, 500);
  }

  const authHeader = req.headers.get("Authorization") ?? "";
  const token = authHeader.replace(/^Bearer\s+/i, "").trim();
  if (!token) {
    return json({ error: "Masuk dulu untuk memeriksa status pembayaran." }, 401);
  }

  const db = createClient(SUPABASE_URL, SERVICE_ROLE_KEY, {
    auth: { autoRefreshToken: false, persistSession: false },
  });

  const { data: userData, error: authErr } = await db.auth.getUser(token);
  if (authErr || !userData?.user) {
    return json({ error: "Sesi tidak valid." }, 401);
  }
  const userId = userData.user.id;

  let parsed: unknown;
  try {
    parsed = await req.json();
  } catch {
    return json({ error: "Format permintaan tidak valid." }, 400);
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    return json({ error: "Format permintaan tidak valid." }, 400);
  }
  const body = parsed as { order_id?: string; simulate_pay?: boolean };

  const orderId = String(body.order_id ?? "").trim();
  if (!orderId) {
    return json({ error: "order_id wajib diisi." }, 400);
  }

  const { data: order, error: orderErr } = await db
    .from("orders")
    .select("id, user_id, stall_id, status, payment_method, payment_status, expires_at, payment_expires_at, total_idr")
    .eq("id", orderId)
    .maybeSingle();

  if (orderErr) {
    console.error("check-payment-status order lookup failed:", orderErr.message);
    return json({ error: "Gagal memeriksa pesanan." }, 500);
  }
  if (!order) {
    return json({ error: "Pesanan tidak ditemukan." }, 404);
  }

  let authorized = order.user_id === userId;
  if (!authorized && order.stall_id) {
    const { data: stall } = await db
      .from("stalls")
      .select("owner_id")
      .eq("id", order.stall_id)
      .maybeSingle();
    authorized = stall?.owner_id === userId;
  }
  if (!authorized) {
    return json({ error: "Kamu tidak punya akses ke pesanan ini." }, 403);
  }

  if (order.payment_status === "paid") {
    return json({
      order_id: order.id,
      status: "paid",
      payment_status: "paid",
      message: "Pembayaran sudah lunas.",
    });
  }

  const { data: tx, error: txErr } = await db
    .from("payment_transactions")
    .select("id, order_id, environment, gateway_order_id, gateway_transaction_id, payment_channel, gross_amount, status, qr_url, redirect_url, expires_at")
    .eq("order_id", order.id)
    .maybeSingle();

  if (txErr) {
    console.error("check-payment-status tx lookup failed:", txErr.message);
    return json({ error: "Gagal memeriksa transaksi." }, 500);
  }
  if (!tx) {
    return json({
      order_id: order.id,
      status: order.payment_status,
      payment_status: order.payment_status,
      message: "Sesi pembayaran Midtrans belum dibuat.",
    });
  }

  const serverKey = (Deno.env.get("MIDTRANS_SERVER_KEY") ?? "").trim() ||
    await edgeConfig(db, "midtrans_server_key");
  if (!serverKey) {
    return json({ error: "Konfigurasi gateway belum tersedia di server." }, 500);
  }

  const env = String(tx.environment ?? "sandbox").toLowerCase() === "production"
    ? "production"
    : "sandbox";
  const keyEnv = serverKey.startsWith("SB-") ? "sandbox" : "production";
  const serverEnv = ((Deno.env.get("MIDTRANS_ENV") ?? "").trim() ||
    await edgeConfig(db, "midtrans_env") ||
    keyEnv).toLowerCase();

  if (keyEnv !== env) {
    console.error(`Midtrans env/key mismatch for order=${order.id}: txEnv=${env}, keyEnv=${keyEnv}`);
    return json({ error: "Konfigurasi environment gateway tidak cocok." }, 500);
  }

  if (body.simulate_pay === true) {
    const simDisabled = (Deno.env.get("DISABLE_SANDBOX_SIMULATION") ?? "").trim().toLowerCase() === "true";
    if (simDisabled || env !== "sandbox" || serverEnv !== "sandbox" || !serverKey.startsWith("SB-")) {
      return json({ error: "Simulasi pembayaran hanya tersedia pada mode Midtrans Sandbox." }, 403);
    }
    if (order.user_id !== userId) {
      return json({ error: "Hanya pembeli pemilik pesanan yang dapat melakukan simulasi pembayaran." }, 403);
    }
    const { data: callerProfile } = await db
      .from("profiles")
      .select("account_status")
      .eq("id", userId)
      .maybeSingle();
    if (callerProfile?.account_status === "suspended") {
      return json({ error: "Akun ditangguhkan." }, 403);
    }
    if (
      order.status !== "pending" ||
      String(order.payment_method ?? "").toLowerCase() !== "qris" ||
      tx.status !== "pending"
    ) {
      return json({ error: "Pesanan sudah tidak aktif atau kedaluwarsa." }, 400);
    }
    const orderDeadline = order.expires_at ?? order.payment_expires_at;
    const expMs = Math.min(
      tx.expires_at ? Date.parse(tx.expires_at) : Number.POSITIVE_INFINITY,
      orderDeadline ? Date.parse(orderDeadline) : Number.POSITIVE_INFINITY,
    );
    if (Number.isFinite(expMs) && expMs <= Date.now()) {
      await db.rpc("expire_unpaid_qris_orders");
      return json({ error: "Batas waktu pembayaran Midtrans telah habis." }, 400);
    }

    const simTxId = tx.gateway_transaction_id || `SANDBOX-${Date.now()}`;
    const { data: rpcData, error } = await db.rpc("finalize_gateway_payment", {
      p_gateway_order_id: tx.gateway_order_id,
      p_gateway_tx_id: simTxId,
      p_raw_notification: {
        transaction_status: "settlement",
        payment_type: tx.payment_channel ?? "snap",
        simulated_sandbox: true,
        settled_at: new Date().toISOString(),
      },
    });
    if (error || !(rpcData as Record<string, unknown> | null)?.ok) {
      console.error("simulate finalize_gateway_payment failed:", error?.message ?? JSON.stringify(rpcData));
      return json({ error: "Gagal menyelesaikan simulasi pembayaran." }, 500);
    }
    return json({
      order_id: order.id,
      gateway_order_id: tx.gateway_order_id,
      status: "paid",
      payment_status: "paid",
      message: "Pembayaran Midtrans Sandbox berhasil diselesaikan.",
    });
  }

  let statusRes: Response;
  let statusJson: Record<string, unknown>;
  try {
    statusRes = await fetch(
      `${midtransCoreBaseUrl(env)}/v2/${encodeURIComponent(tx.gateway_order_id)}/status`,
      {
        method: "GET",
        headers: {
          Accept: "application/json",
          Authorization: "Basic " + btoa(`${serverKey}:`),
        },
        signal: AbortSignal.timeout(10_000),
      },
    );
    const rawJson = await statusRes.json().catch(() => ({}));
    statusJson = (rawJson && typeof rawJson === "object" && !Array.isArray(rawJson))
      ? redactPayload(rawJson as Record<string, unknown>)
      : {};
  } catch (err) {
    console.error("Midtrans status fetch failed:", err);
    return json({ error: "Gagal menghubungi server Midtrans." }, 502);
  }

  const statusCode = String(statusJson.status_code ?? "").trim();
  if (statusRes.status === 404 || statusCode === "404") {
    return json({
      order_id: order.id,
      gateway_order_id: tx.gateway_order_id,
      status: "pending",
      payment_status: order.payment_status,
      qr_url: tx.qr_url,
      redirect_url: tx.redirect_url,
      expires_at: tx.expires_at,
      message: "Menunggu pembayaran diselesaikan di Midtrans.",
    });
  }
  if (!statusRes.ok) {
    console.error(`Midtrans status HTTP ${statusRes.status} for ${tx.gateway_order_id}`);
    return json({ error: "Server Midtrans sedang mengalami gangguan." }, 502);
  }

  const txStatus = String(statusJson.transaction_status ?? "").trim().toLowerCase();
  const fraudStatus = String(statusJson.fraud_status ?? "").trim().toLowerCase();
  const gatewayTxId = String(statusJson.transaction_id ?? tx.gateway_transaction_id ?? "").trim();
  const respOrderId = String(statusJson.order_id ?? "").trim();
  const respCurrency = String(statusJson.currency ?? "IDR").trim().toUpperCase();
  const respAmount = Math.round(Number(statusJson.gross_amount ?? NaN));

  if (
    statusCode === "200" &&
    (txStatus === "settlement" || (txStatus === "capture" && fraudStatus === "accept"))
  ) {
    if (
      respOrderId !== tx.gateway_order_id ||
      respCurrency !== "IDR" ||
      !Number.isFinite(respAmount) ||
      respAmount !== Number(tx.gross_amount)
    ) {
      console.error(`Midtrans status amount/id mismatch for ${tx.gateway_order_id}`);
      return json({ error: "Data transaksi Midtrans tidak sesuai." }, 502);
    }

    const { data: rpcData, error } = await db.rpc("finalize_gateway_payment", {
      p_gateway_order_id: tx.gateway_order_id,
      p_gateway_tx_id: gatewayTxId,
      p_raw_notification: statusJson,
    });
    if (error || !(rpcData as Record<string, unknown> | null)?.ok) {
      console.error("finalize_gateway_payment failed:", error?.message ?? JSON.stringify(rpcData));
      return json({ error: "Gagal mengonfirmasi pembayaran." }, 500);
    }
    return json({
      order_id: order.id,
      gateway_order_id: tx.gateway_order_id,
      status: "paid",
      payment_status: "paid",
      message: "Pembayaran Midtrans berhasil dikonfirmasi lunas.",
    });
  }

  if (
    txStatus === "refund" ||
    txStatus === "partial_refund" ||
    txStatus === "chargeback" ||
    txStatus === "partial_chargeback"
  ) {
    const { data: rpcData, error } = await db.rpc("reverse_gateway_payment", {
      p_gateway_order_id: tx.gateway_order_id,
      p_gateway_status: txStatus,
      p_raw_notification: statusJson,
    });
    if (error || !(rpcData as Record<string, unknown> | null)?.ok) {
      console.error("reverse_gateway_payment failed:", error?.message ?? JSON.stringify(rpcData));
      return json({ error: "Gagal memproses status pengembalian dana." }, 500);
    }
    return json({
      order_id: order.id,
      gateway_order_id: tx.gateway_order_id,
      status: txStatus,
      payment_status: "unpaid",
      message: "Pembayaran dikembalikan atau dibatalkan oleh gateway.",
    });
  }

  if (
    txStatus === "expire" ||
    txStatus === "cancel" ||
    txStatus === "deny" ||
    txStatus === "failure" ||
    (txStatus === "capture" && fraudStatus === "deny")
  ) {
    const { data: rpcData, error } = await db.rpc("expire_gateway_payment", {
      p_gateway_order_id: tx.gateway_order_id,
      p_gateway_status: txStatus === "capture" ? "deny" : txStatus,
      p_raw_notification: statusJson,
    });
    if (error || !(rpcData as Record<string, unknown> | null)?.ok) {
      console.error("expire_gateway_payment failed:", error?.message ?? JSON.stringify(rpcData));
      return json({ error: "Gagal memperbarui status kedaluwarsa." }, 500);
    }
    const expPayload = (rpcData ?? {}) as Record<string, unknown>;
    const canRetry = expPayload.can_retry === true;
    return json({
      order_id: order.id,
      gateway_order_id: tx.gateway_order_id,
      status: canRetry ? "deny" : (txStatus === "capture" ? "deny" : txStatus),
      payment_status: canRetry ? "rejected" : "unpaid",
      can_retry: canRetry,
      message: canRetry
        ? "Pembayaran ditolak oleh gateway. Silakan coba bayar lagi sebelum batas waktu."
        : "Pembayaran telah kedaluwarsa atau dibatalkan.",
    });
  }

  return json({
    order_id: order.id,
    gateway_order_id: tx.gateway_order_id,
    status: "pending",
    payment_status: order.payment_status,
    qr_url: tx.qr_url,
    redirect_url: tx.redirect_url,
    expires_at: tx.expires_at,
    message: "Menunggu pembayaran diselesaikan di Midtrans.",
  });
});
