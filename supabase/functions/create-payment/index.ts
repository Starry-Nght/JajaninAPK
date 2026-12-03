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

function basicAuthHeader(serverKey: string): string {
  return "Basic " + btoa(`${serverKey}:`);
}

function midtransSnapBaseUrl(env: string): string {
  return env === "production"
    ? "https://app.midtrans.com"
    : "https://app.sandbox.midtrans.com";
}

function formatMidtransTimestampWib(date: Date): string {
  const wibMs = date.getTime() + 7 * 3600 * 1000;
  const w = new Date(wibMs);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${w.getUTCFullYear()}-${pad(w.getUTCMonth() + 1)}-${pad(w.getUTCDate())} ` +
    `${pad(w.getUTCHours())}:${pad(w.getUTCMinutes())}:${pad(w.getUTCSeconds())} +0700`;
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
    return json({ error: "Masuk dulu sebelum membayar." }, 401);
  }

  const db = createClient(SUPABASE_URL, SERVICE_ROLE_KEY, {
    auth: { autoRefreshToken: false, persistSession: false },
  });

  const { data: userData, error: authErr } = await db.auth.getUser(token);
  if (authErr || !userData?.user) {
    return json({ error: "Sesi tidak valid. Silakan masuk ulang." }, 401);
  }
  const userId = userData.user.id;

  const { data: callerProfile } = await db
    .from("profiles")
    .select("account_status, display_name, email")
    .eq("id", userId)
    .maybeSingle();
  if (callerProfile?.account_status === "suspended") {
    return json({ error: "Akun ditangguhkan. Hubungi developer Jajanin." }, 403);
  }

  let parsed: unknown;
  try {
    parsed = await req.json();
  } catch {
    return json({ error: "Format permintaan tidak valid." }, 400);
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    return json({ error: "Format permintaan tidak valid." }, 400);
  }
  const body = parsed as { order_id?: string; force_snap?: boolean };

  const orderId = String(body.order_id ?? "").trim();
  if (!orderId) {
    return json({ error: "order_id wajib diisi." }, 400);
  }

  const { data: order, error: orderErr } = await db
    .from("orders")
    .select("id, user_id, stall_id, status, total_idr, payment_method, payment_status, pickup_code, expires_at, payment_expires_at")
    .eq("id", orderId)
    .maybeSingle();

  if (orderErr) {
    console.error("create-payment order lookup failed:", orderErr.message);
    return json({ error: "Gagal memeriksa pesanan." }, 500);
  }
  if (!order) {
    return json({ error: "Pesanan tidak ditemukan." }, 404);
  }
  if (order.user_id !== userId) {
    return json({ error: "Kamu tidak memiliki akses ke pesanan ini." }, 403);
  }
  if (order.status !== "pending") {
    return json({ error: "Pesanan ini sudah tidak menunggu pembayaran." }, 400);
  }
  if (String(order.payment_method ?? "").toLowerCase() !== "qris") {
    return json({ error: "Pesanan ini menggunakan metode Tunai, bukan Midtrans." }, 400);
  }

  const serverKey = (Deno.env.get("MIDTRANS_SERVER_KEY") ?? "").trim() ||
    await edgeConfig(db, "midtrans_server_key");
  if (!serverKey) {
    return json({ error: "Konfigurasi gateway belum tersedia di server." }, 500);
  }
  const keyEnv = serverKey.startsWith("SB-") ? "sandbox" : "production";
  const envSetting = ((Deno.env.get("MIDTRANS_ENV") ?? "").trim() ||
    await edgeConfig(db, "midtrans_env") ||
    keyEnv).toLowerCase();
  const environment = envSetting === "production" ? "production" : "sandbox";

  const { data: existingTx } = await db
    .from("payment_transactions")
    .select("id, gateway_order_id, gateway_transaction_id, payment_channel, environment, status, gross_amount, qr_url, qr_string, redirect_url, expires_at")
    .eq("order_id", order.id)
    .maybeSingle();

  if (order.payment_status === "paid" || existingTx?.status === "paid") {
    return json({
      order_id: order.id,
      status: "paid",
      gross_amount: order.total_idr,
      environment: existingTx?.environment ?? environment,
      payment_channel: existingTx?.payment_channel ?? "midtrans",
      qr_url: null,
      qr_string: null,
      redirect_url: null,
      expires_at: null,
    });
  }

  // Enforce the original order deadline (expires_at / payment_expires_at) without infinite extension
  const rawDeadline = order.expires_at ?? order.payment_expires_at;
  const orderExpMs = rawDeadline ? Date.parse(rawDeadline) : Date.now() + 24 * 3600_000;
  const remainingMs = orderExpMs - Date.now();
  if (!Number.isFinite(remainingMs) || remainingMs <= 30_000) {
    await db.rpc("expire_unpaid_qris_orders");
    return json({ error: "Batas waktu pembayaran Midtrans untuk pesanan ini telah habis." }, 400);
  }

  const existingExpMs = existingTx?.expires_at ? Date.parse(existingTx.expires_at) : 0;
  if (
    existingTx &&
    existingTx.status === "pending" &&
    existingExpMs > Date.now() + 15_000 &&
    existingTx.redirect_url
  ) {
    return json({
      order_id: order.id,
      gateway_order_id: existingTx.gateway_order_id,
      gateway_transaction_id: existingTx.gateway_transaction_id,
      payment_channel: existingTx.payment_channel,
      environment: existingTx.environment,
      status: existingTx.status,
      gross_amount: existingTx.gross_amount,
      qr_url: existingTx.qr_url,
      qr_string: existingTx.qr_string,
      redirect_url: existingTx.redirect_url,
      expires_at: existingTx.expires_at,
    });
  }

  const { data: items } = await db
    .from("order_items")
    .select("menu_item_id, item_name, unit_price_idr, quantity")
    .eq("order_id", order.id);

  const itemDetails: Array<{ id: string; price: number; quantity: number; name: string }> = [];
  let itemsSum = 0;
  for (const it of items ?? []) {
    const price = Number(it.unit_price_idr ?? 0);
    const qty = Number(it.quantity ?? 1);
    if (price > 0 && qty > 0) {
      itemsSum += price * qty;
      itemDetails.push({
        id: String(it.menu_item_id ?? "menu").slice(0, 48),
        price,
        quantity: qty,
        name: String(it.item_name ?? "Menu Jajanin").slice(0, 50),
      });
    }
  }
  const diff = Number(order.total_idr) - itemsSum;
  if (diff > 0) {
    itemDetails.push({
      id: "service-fee",
      price: diff,
      quantity: 1,
      name: "Biaya Layanan Jajanin",
    });
  } else if (diff < 0 || itemDetails.length === 0) {
    itemDetails.length = 0;
    itemDetails.push({
      id: order.id.slice(0, 32),
      price: Number(order.total_idr),
      quantity: 1,
      name: `Pesanan #${order.pickup_code}`,
    });
  }

  const rawDisplay = String(callerProfile?.display_name ?? "").replace(/\[[^\]]+\]/g, "").trim() || "Pembeli Jajanin";
  const buyerEmail = String(callerProfile?.email ?? userData.user.email ?? "buyer@jajanin.app").trim();
  const suffix = crypto.randomUUID().replace(/-/g, "").slice(0, 6).toUpperCase();
  const snapOrderId = `JJN-${String(order.pickup_code ?? "000").slice(0, 6)}-${order.id.slice(0, 8)}-${suffix}`;

  // Match Midtrans expiry duration to the order's database deadline (expires_at)
  const durationMinutes = Math.max(1, Math.floor(remainingMs / 60_000));
  const expiresAtIso = new Date(orderExpMs).toISOString();

  const snapPayload = {
    transaction_details: {
      order_id: snapOrderId,
      gross_amount: Number(order.total_idr),
    },
    item_details: itemDetails,
    customer_details: {
      first_name: rawDisplay.slice(0, 40),
      email: buyerEmail,
    },
    expiry: {
      start_time: formatMidtransTimestampWib(new Date()),
      unit: "minutes",
      duration: durationMinutes,
    },
  };

  let snapRes: Response;
  let snapJson: Record<string, unknown>;
  try {
    snapRes = await fetch(`${midtransSnapBaseUrl(environment)}/snap/v1/transactions`, {
      method: "POST",
      headers: {
        Accept: "application/json",
        "Content-Type": "application/json",
        Authorization: basicAuthHeader(serverKey),
      },
      body: JSON.stringify(snapPayload),
      signal: AbortSignal.timeout(10_000),
    });
    const raw = await snapRes.json().catch(() => ({}));
    snapJson = (raw && typeof raw === "object" && !Array.isArray(raw))
      ? (raw as Record<string, unknown>)
      : {};
  } catch (err) {
    console.error("Midtrans Snap request failed:", err);
    return json({ error: "Gagal menghubungi server Midtrans." }, 502);
  }

  if (!snapRes.ok || !snapJson.redirect_url) {
    console.error("Midtrans Snap error:", JSON.stringify(snapJson));
    return json({ error: "Gagal membuat sesi pembayaran Midtrans. Coba lagi." }, 502);
  }

  const redirectUrl = String(snapJson.redirect_url);
  const gatewayTxId = snapJson.token ? String(snapJson.token) : null;
  const feeIdr = Math.min(1000, Number(order.total_idr));
  const netSeller = Math.max(0, Number(order.total_idr) - feeIdr);
  const nowIso = new Date().toISOString();

  // Never overwrite an already-paid transaction or an active pending transaction created by a concurrent request
  const txRecord = {
    order_id: order.id,
    provider: "midtrans",
    environment,
    gateway_order_id: snapOrderId,
    gateway_transaction_id: gatewayTxId,
    payment_channel: "snap",
    gross_amount: Number(order.total_idr),
    fee_idr: feeIdr,
    net_seller_amount: netSeller,
    status: "pending",
    qr_url: null,
    qr_string: null,
    redirect_url: redirectUrl,
    expires_at: expiresAtIso,
    raw_notification: snapJson,
    updated_at: nowIso,
  };

  if (existingTx) {
    const { data: updated, error: updErr } = await db
      .from("payment_transactions")
      .update(txRecord)
      .eq("id", existingTx.id)
      .neq("status", "paid")
      .select("gateway_order_id, gateway_transaction_id, payment_channel, environment, status, gross_amount, qr_url, qr_string, redirect_url, expires_at")
      .maybeSingle();

    if (updErr) {
      console.error("payment_transactions update failed:", updErr.message);
      return json({ error: "Gagal menyimpan sesi pembayaran." }, 500);
    }
    if (!updated) {
      return json({
        order_id: order.id,
        status: "paid",
        gross_amount: order.total_idr,
        environment,
        payment_channel: "midtrans",
        qr_url: null,
        qr_string: null,
        redirect_url: null,
        expires_at: null,
      });
    }
  } else {
    const { error: insErr } = await db
      .from("payment_transactions")
      .insert(txRecord);

    if (insErr) {
      // Unique conflict on order_id means a concurrent create-payment won the race; return the winner
      const { data: winner } = await db
        .from("payment_transactions")
        .select("gateway_order_id, gateway_transaction_id, payment_channel, environment, status, gross_amount, qr_url, qr_string, redirect_url, expires_at")
        .eq("order_id", order.id)
        .maybeSingle();
      if (winner) {
        return json({
          order_id: order.id,
          gateway_order_id: winner.gateway_order_id,
          gateway_transaction_id: winner.gateway_transaction_id,
          payment_channel: winner.payment_channel,
          environment: winner.environment,
          status: winner.status,
          gross_amount: winner.gross_amount,
          qr_url: winner.qr_url,
          qr_string: winner.qr_string,
          redirect_url: winner.redirect_url,
          expires_at: winner.expires_at,
        });
      }
      console.error("payment_transactions insert failed:", insErr.message);
      return json({ error: "Gagal menyimpan sesi pembayaran." }, 500);
    }
  }

  if (!order.payment_expires_at) {
    await db
      .from("orders")
      .update({ payment_expires_at: expiresAtIso })
      .eq("id", order.id)
      .eq("status", "pending")
      .neq("payment_status", "paid");
  }

  return json({
    order_id: order.id,
    gateway_order_id: snapOrderId,
    gateway_transaction_id: gatewayTxId,
    payment_channel: "snap",
    environment,
    status: "pending",
    gross_amount: Number(order.total_idr),
    qr_url: null,
    qr_string: null,
    redirect_url: redirectUrl,
    expires_at: expiresAtIso,
  });
});
