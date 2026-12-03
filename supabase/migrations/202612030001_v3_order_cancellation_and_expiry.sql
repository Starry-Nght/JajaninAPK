-- ============================================================================
-- Migration: 202612030001_v3_order_cancellation_and_expiry.sql
-- Purpose:
--   1. Add `expires_at` (default 24h, configurable via app_config 'order_expiry_hours')
--      and `needs_refund` flag on `public.orders`.
--   2. Atomic `buyer_cancel_order(p_order_id)` & `expire_order_atomic(p_order_id, p_reason)`
--      with row-level locking (`FOR UPDATE`) and single-restore stock idempotency.
--   3. Allow buyer to cancel ANY unpaid pending order (including unpaid pre-orders),
--      while strictly rejecting cancellation of any paid (`payment_status = 'paid'`) order.
--   4. Prevent `finalize_gateway_payment` from re-activating cancelled orders:
--      flag `needs_refund = true` for admin refund and do NOT deliver/deduct stock.
--   5. Fix `expire_gateway_payment` so `deny` while deadline has not passed allows retry.
-- ============================================================================

-- 1. Schema additions
ALTER TABLE public.orders
    ADD COLUMN IF NOT EXISTS expires_at timestamptz,
    ADD COLUMN IF NOT EXISTS needs_refund boolean NOT NULL DEFAULT false;

UPDATE public.orders
   SET expires_at = COALESCE(expires_at, payment_expires_at, created_at + interval '24 hours')
 WHERE expires_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_orders_pending_expires_at
    ON public.orders (expires_at)
    WHERE status = 'pending' AND payment_status IN ('unpaid', 'rejected');

-- 2. Configurable order expiry hours helper (default: 24 hours, range 1..168)
CREATE OR REPLACE FUNCTION public.get_order_expiry_hours()
RETURNS integer
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    v_raw text;
    v_hours integer;
begin
    v_raw := public.edge_config('order_expiry_hours');
    if v_raw ~ '^[0-9]+$' then
        v_hours := v_raw::integer;
        if v_hours >= 1 and v_hours <= 168 then
            return v_hours;
        end if;
    end if;
    return 24;
exception when others then
    return 24;
end;
$function$;

REVOKE ALL ON FUNCTION public.get_order_expiry_hours() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_order_expiry_hours() TO authenticated, service_role;

-- 3. Harden guard_order_mutation()
CREATE OR REPLACE FUNCTION public.guard_order_mutation()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    order_seller boolean;
    v_item record;
    v_exp_hours integer;
begin
    if coalesce(current_setting('app.qris_expiry_sweep', true), '') = 'on'
       and TG_OP = 'UPDATE'
       and old.status = 'pending'
       and old.payment_status in ('unpaid', 'rejected')
       and coalesce(old.expires_at, old.payment_expires_at) is not null
       and coalesce(old.expires_at, old.payment_expires_at) <= now()
       and new.status = 'cancelled'
       and new.user_id is not distinct from old.user_id
       and new.total_idr is not distinct from old.total_idr then
        if old.stock_deducted then
            perform set_config('app.internal_stock_op', 'on', true);
            for v_item in
                select agg.menu_item_id, agg.total_qty
                  from (
                      select oi.menu_item_id, sum(oi.quantity)::integer as total_qty
                        from public.order_items oi
                       where oi.order_id = new.id
                         and oi.menu_item_id is not null
                       group by oi.menu_item_id
                  ) agg
                  join public.menu_items mi on mi.id = agg.menu_item_id
                 order by mi.id
                   for update of mi
            loop
                update public.menu_items
                   set stock = stock + v_item.total_qty
                 where id = v_item.menu_item_id
                   and stock is not null;
            end loop;
            perform set_config('app.internal_stock_op', '', true);
        end if;
        new.stock_deducted := false;
        new.payment_expires_at := null;
        return new;
    end if;

    if public.is_system_or_service_context() then
        if TG_OP = 'DELETE' then
            return old;
        end if;
        return new;
    end if;

    if uid is null then
        raise exception 'Sesi berakhir. Silakan masuk ulang.';
    end if;

    if coalesce(current_setting('app.daily_reset_active', true), '') = 'on'
       and public.is_developer()
       and TG_OP = 'UPDATE'
       and old.status in ('pending', 'confirmed', 'preparing', 'processing', 'ready')
       and new.status in ('completed', 'cancelled')
       and new.user_id is not distinct from old.user_id
       and new.total_idr is not distinct from old.total_idr then
        if new.status = 'cancelled' and old.stock_deducted then
            perform set_config('app.internal_stock_op', 'on', true);
            for v_item in
                select agg.menu_item_id, agg.total_qty
                  from (
                      select oi.menu_item_id, sum(oi.quantity)::integer as total_qty
                        from public.order_items oi
                       where oi.order_id = new.id
                         and oi.menu_item_id is not null
                       group by oi.menu_item_id
                  ) agg
                  join public.menu_items mi on mi.id = agg.menu_item_id
                 order by mi.id
                   for update of mi
            loop
                update public.menu_items
                   set stock = stock + v_item.total_qty
                 where id = v_item.menu_item_id
                   and stock is not null;
            end loop;
            perform set_config('app.internal_stock_op', '', true);
            new.stock_deducted := false;
            new.payment_expires_at := null;
        end if;
        return new;
    end if;

    if TG_OP = 'INSERT' then
        if coalesce(current_setting('app.place_order_rpc', true), '') <> 'on' then
            raise exception 'Pesanan hanya dapat dibuat melalui sistem checkout resmi.';
        end if;
        new.status := 'pending';
        new.payment_status := 'unpaid';
        new.paid_at := null;
        new.verified_by := null;
        new.payment_reference := null;
        new.payment_proof_url := null;
        new.needs_refund := false;
        if new.payment_method is not null
           and lower(new.payment_method) not in ('cash', 'qris') then
            raise exception 'Metode bayar tidak valid.';
        end if;
        if coalesce(current_setting('app.internal_stock_op', true), '') <> 'on' then
            new.stock_deducted := false;
        end if;
        v_exp_hours := public.get_order_expiry_hours();
        new.expires_at := now() + make_interval(hours => v_exp_hours);
        if lower(coalesce(new.payment_method, '')) = 'qris' then
            new.payment_expires_at := new.expires_at;
        else
            new.payment_expires_at := null;
        end if;
        return new;
    end if;

    order_seller := public.is_seller() and public.is_order_for_seller(new.id);

    if order_seller and public.i_am_suspended() then
        raise exception 'Akun ditangguhkan. Hubungi developer Jajanin.';
    end if;

    -- BUYER MUTATIONS
    if not order_seller then
        if public.i_am_suspended() then
            raise exception 'Akun ditangguhkan. Hubungi developer Jajanin.';
        end if;

        if old.user_id = uid and new.status = 'cancelled' then
            if old.payment_status in ('waiting_verification', 'paid') then
                raise exception 'Pesanan yang sudah lunas tidak dapat dibatalkan.';
            end if;
        end if;

        if old.user_id = uid
           and old.status = 'pending'
           and new.status = 'cancelled'
           and old.payment_status not in ('paid', 'waiting_verification')
           and new.payment_status is not distinct from old.payment_status
           and new.payment_proof_url is not distinct from old.payment_proof_url
           and new.order_mode is not distinct from old.order_mode
           and new.pickup_date is not distinct from old.pickup_date
           and new.total_idr is not distinct from old.total_idr
           and new.payment_method is not distinct from old.payment_method
           and new.user_id is not distinct from old.user_id
           and new.stall_id is not distinct from old.stall_id
           and new.pickup_code is not distinct from old.pickup_code
           and new.paid_at is not distinct from old.paid_at
           and new.verified_by is not distinct from old.verified_by then
            if coalesce(current_setting('app.buyer_cancel', true), '') = 'on' then
                return new;
            end if;
            if old.stock_deducted then
                perform set_config('app.internal_stock_op', 'on', true);
                for v_item in
                    select agg.menu_item_id, agg.total_qty
                      from (
                          select oi.menu_item_id, sum(oi.quantity)::integer as total_qty
                            from public.order_items oi
                           where oi.order_id = new.id
                             and oi.menu_item_id is not null
                           group by oi.menu_item_id
                      ) agg
                      join public.menu_items mi on mi.id = agg.menu_item_id
                     order by mi.id
                       for update of mi
                loop
                    update public.menu_items
                       set stock = stock + v_item.total_qty
                     where id = v_item.menu_item_id
                       and stock is not null;
                end loop;
                perform set_config('app.internal_stock_op', '', true);
            end if;
            new.stock_deducted := false;
            new.payment_expires_at := null;
            new.payment_reference := coalesce(nullif(trim(new.payment_reference), ''), 'Dibatalkan oleh pembeli');
            return new;
        end if;

        if old.user_id = uid
           and old.status = 'pending'
           and lower(coalesce(old.payment_method, '')) = 'qris'
           and old.payment_status in ('unpaid', 'rejected')
           and new.status is not distinct from old.status
           and new.payment_status = 'waiting_verification'
           and nullif(trim(coalesce(new.payment_proof_url, '')), '') is not null
           and new.total_idr is not distinct from old.total_idr
           and new.user_id is not distinct from old.user_id
           and new.stall_id is not distinct from old.stall_id
           and new.pickup_code is not distinct from old.pickup_code
           and new.paid_at is not distinct from old.paid_at
           and new.verified_by is not distinct from old.verified_by
           and new.stock_deducted is not distinct from old.stock_deducted then
            if coalesce(old.expires_at, old.payment_expires_at) is not null
               and coalesce(old.expires_at, old.payment_expires_at) <= now() then
                raise exception 'Batas waktu pembayaran telah habis.';
            end if;
            return new;
        end if;

        raise exception 'Pembeli tidak diizinkan mengubah pesanan setelah dikonfirmasi atau dibayar.';
    end if;

    -- SELLER MUTATIONS
    if TG_OP = 'DELETE' then
        raise exception 'Penjual tidak dapat menghapus riwayat pesanan.';
    end if;

    if old.status in ('completed', 'cancelled') then
        raise exception 'Pesanan yang sudah selesai atau dibatalkan tidak dapat diubah lagi.';
    end if;

    if new.total_idr is distinct from old.total_idr
       or new.user_id is distinct from old.user_id
       or new.stall_id is distinct from old.stall_id
       or new.pickup_code is distinct from old.pickup_code
       or new.payment_method is distinct from old.payment_method
       or new.order_mode is distinct from old.order_mode
       or new.pickup_date is distinct from old.pickup_date then
        raise exception 'Detail pesanan tidak dapat dimodifikasi oleh penjual.';
    end if;

    if new.status <> old.status then
        if new.status = 'cancelled' then
            if old.status = 'ready' then
                raise exception 'Pesanan yang sudah siap diambil tidak dapat dibatalkan oleh penjual.';
            end if;
            if old.payment_status = 'paid' then
                raise exception 'Pesanan yang sudah lunas tidak dapat dibatalkan oleh penjual.';
            end if;
            if lower(coalesce(old.payment_method, '')) = 'qris'
               and (old.payment_status = 'waiting_verification' or nullif(trim(coalesce(old.payment_proof_url, '')), '') is not null) then
                raise exception 'Pesanan Midtrans sedang diproses dan tidak dapat dibatalkan manual.';
            end if;
            if nullif(trim(coalesce(new.payment_reference, '')), '') is null then
                raise exception 'Alasan pembatalan wajib diisi.';
            end if;
            if old.stock_deducted and coalesce(current_setting('app.skip_stock_restore', true), '') <> 'on' then
                perform set_config('app.internal_stock_op', 'on', true);
                for v_item in
                    select agg.menu_item_id, agg.total_qty
                      from (
                          select oi.menu_item_id, sum(oi.quantity)::integer as total_qty
                            from public.order_items oi
                           where oi.order_id = new.id
                             and oi.menu_item_id is not null
                           group by oi.menu_item_id
                      ) agg
                      join public.menu_items mi on mi.id = agg.menu_item_id
                     order by mi.id
                       for update of mi
                loop
                    update public.menu_items
                       set stock = stock + v_item.total_qty
                     where id = v_item.menu_item_id
                       and stock is not null;
                end loop;
                perform set_config('app.internal_stock_op', '', true);
            end if;
            new.stock_deducted := false;
            new.payment_expires_at := null;
        else
            if lower(coalesce(old.payment_method, '')) = 'qris' and old.payment_status <> 'paid' then
                raise exception 'Menunggu pembayaran Midtrans lunas otomatis sebelum memproses pesanan.';
            end if;
            if old.order_mode = 'pre_order'
               and old.pickup_date is not null
               and public.wib_today() < old.pickup_date
               and new.status in ('confirmed', 'preparing', 'processing', 'ready', 'completed') then
                raise exception 'Pesanan Pre-Order dijadwalkan untuk %. Baru dapat diproses pada hari pengambilan.', old.pickup_date;
            end if;
            if new.status = 'completed' and coalesce(new.payment_status, 'unpaid') <> 'paid' then
                raise exception 'Pesanan harus berstatus lunas sebelum diselesaikan.';
            end if;
            if not (
                (old.status = 'pending' and new.status in ('confirmed', 'preparing', 'processing', 'ready')) or
                (old.status = 'confirmed' and new.status in ('preparing', 'processing', 'ready', 'completed')) or
                (old.status in ('preparing', 'processing') and new.status in ('ready', 'completed')) or
                (old.status = 'ready' and new.status = 'completed')
            ) then
                raise exception 'Transisi status pesanan tidak valid (% -> %).', old.status, new.status;
            end if;
        end if;
    end if;

    if new.payment_status is distinct from old.payment_status then
        if lower(coalesce(old.payment_method, '')) = 'qris' then
            raise exception 'Pembayaran Midtrans bersifat otomatis dan tidak dapat diubah manual oleh penjual.';
        end if;
        if lower(coalesce(old.payment_method, '')) = 'cash' and new.payment_status = 'paid' then
            new.paid_at := coalesce(new.paid_at, now());
            new.verified_by := uid;
            new.payment_expires_at := null;
        else
            raise exception 'Perubahan status pembayaran tidak valid.';
        end if;
    end if;

    return new;
end;
$function$;

-- 4. Atomic Buyer Cancel RPC (prevents race condition with webhook & auto-cancel cron)
CREATE OR REPLACE FUNCTION public.buyer_cancel_order(p_order_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    v_ord public.orders%rowtype;
    v_tx public.payment_transactions%rowtype;
    v_item record;
    v_now timestamptz := now();
    v_restored boolean := false;
begin
    if uid is null then
        raise exception 'Sesi berakhir. Silakan masuk ulang.';
    end if;
    if public.i_am_suspended() then
        raise exception 'Akun ditangguhkan. Hubungi developer Jajanin.';
    end if;

    select *
      into v_ord
      from public.orders
     where id = p_order_id
       for update;

    if not found then
        raise exception 'Pesanan tidak ditemukan.';
    end if;
    if v_ord.user_id <> uid then
        raise exception 'Kamu tidak memiliki akses ke pesanan ini.';
    end if;

    -- Lock payment transaction if present
    select *
      into v_tx
      from public.payment_transactions
     where order_id = p_order_id
       for update;

    if v_ord.payment_status = 'paid' or (v_tx.id is not null and v_tx.status = 'paid') then
        raise exception 'Pesanan yang sudah lunas tidak dapat dibatalkan.';
    end if;
    if v_ord.payment_status = 'waiting_verification' then
        raise exception 'Pembayaran sedang diverifikasi dan tidak dapat dibatalkan.';
    end if;
    if v_ord.status = 'cancelled' then
        return jsonb_build_object('ok', true, 'idempotent', true, 'order_id', p_order_id, 'status', 'cancelled');
    end if;
    if v_ord.status <> 'pending' then
        raise exception 'Pesanan sudah dikonfirmasi penjual dan tidak bisa dibatalkan.';
    end if;

    perform set_config('app.buyer_cancel', 'on', true);

    if v_ord.stock_deducted then
        perform set_config('app.internal_stock_op', 'on', true);
        for v_item in
            select agg.menu_item_id, agg.total_qty
              from (
                  select oi.menu_item_id, sum(oi.quantity)::integer as total_qty
                    from public.order_items oi
                   where oi.order_id = v_ord.id
                     and oi.menu_item_id is not null
                   group by oi.menu_item_id
              ) agg
              join public.menu_items mi on mi.id = agg.menu_item_id
             order by mi.id
               for update of mi
        loop
            update public.menu_items
               set stock = stock + v_item.total_qty,
                   updated_at = v_now
             where id = v_item.menu_item_id
               and stock is not null;
            v_restored := true;
        end loop;
        perform set_config('app.internal_stock_op', '', true);
    end if;

    if v_tx.id is not null and v_tx.status = 'pending' then
        update public.payment_transactions
           set status = 'cancelled',
               updated_at = v_now
         where id = v_tx.id;
    end if;

    update public.orders
       set status = 'cancelled',
           stock_deducted = false,
           payment_expires_at = null,
           payment_reference = 'Dibatalkan oleh pembeli',
           updated_at = v_now
     where id = v_ord.id;

    perform set_config('app.buyer_cancel', '', true);

    return jsonb_build_object(
        'ok', true,
        'idempotent', false,
        'order_id', v_ord.id,
        'status', 'cancelled',
        'stock_restored', v_restored
    );
end;
$function$;

REVOKE ALL ON FUNCTION public.buyer_cancel_order(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.buyer_cancel_order(uuid) TO authenticated, service_role;

-- 5. Atomic single-order expiry RPC for scheduled auto-cancel job
CREATE OR REPLACE FUNCTION public.expire_order_atomic(
    p_order_id uuid,
    p_reason text DEFAULT 'Otomatis dibatalkan (batas waktu pembayaran habis)'
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    v_ord public.orders%rowtype;
    v_tx public.payment_transactions%rowtype;
    v_item record;
    v_now timestamptz := now();
    v_restored boolean := false;
    v_clean_reason text := left(coalesce(nullif(trim(p_reason), ''), 'Otomatis dibatalkan (batas waktu pembayaran habis)'), 220);
begin
    if not public.is_system_or_service_context() then
        raise exception 'Akses ditolak.';
    end if;

    select *
      into v_ord
      from public.orders
     where id = p_order_id
       for update;

    if not found then
        return jsonb_build_object('ok', false, 'error', 'order_not_found');
    end if;

    select *
      into v_tx
      from public.payment_transactions
     where order_id = p_order_id
       for update;

    if v_ord.payment_status = 'paid' or (v_tx.id is not null and v_tx.status = 'paid') then
        return jsonb_build_object('ok', true, 'skipped', 'already_paid', 'order_id', v_ord.id);
    end if;

    if v_ord.status = 'cancelled' and not coalesce(v_ord.stock_deducted, false) then
        return jsonb_build_object('ok', true, 'idempotent', true, 'order_id', v_ord.id, 'status', 'cancelled');
    end if;

    if v_ord.status <> 'pending' then
        return jsonb_build_object('ok', true, 'skipped', 'not_pending', 'order_id', v_ord.id, 'status', v_ord.status);
    end if;

    perform set_config('app.gateway_webhook', 'on', true);

    if v_ord.stock_deducted then
        perform set_config('app.internal_stock_op', 'on', true);
        for v_item in
            select agg.menu_item_id, agg.total_qty
              from (
                  select oi.menu_item_id, sum(oi.quantity)::integer as total_qty
                    from public.order_items oi
                   where oi.order_id = v_ord.id
                     and oi.menu_item_id is not null
                   group by oi.menu_item_id
              ) agg
              join public.menu_items mi on mi.id = agg.menu_item_id
             order by mi.id
               for update of mi
        loop
            update public.menu_items
               set stock = stock + v_item.total_qty,
                   updated_at = v_now
             where id = v_item.menu_item_id
               and stock is not null;
            v_restored := true;
        end loop;
        perform set_config('app.internal_stock_op', '', true);
    end if;

    if v_tx.id is not null and v_tx.status = 'pending' then
        update public.payment_transactions
           set status = 'expired',
               updated_at = v_now
         where id = v_tx.id;
    end if;

    update public.orders
       set status = 'cancelled',
           stock_deducted = false,
           payment_expires_at = null,
           payment_reference = v_clean_reason,
           updated_at = v_now
     where id = v_ord.id;

    perform set_config('app.gateway_webhook', '', true);

    return jsonb_build_object(
        'ok', true,
        'idempotent', false,
        'order_id', v_ord.id,
        'status', 'cancelled',
        'stock_restored', v_restored
    );
end;
$function$;

REVOKE ALL ON FUNCTION public.expire_order_atomic(uuid, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.expire_order_atomic(uuid, text) TO service_role;

-- 6. Upgrade finalize_gateway_payment():
--    NEVER re-activate a cancelled order! If payment arrives for a cancelled order,
--    flag needs_refund = true, keep status = 'cancelled', do NOT deduct stock, do NOT deliver.
CREATE OR REPLACE FUNCTION public.finalize_gateway_payment(
    p_gateway_order_id text,
    p_gateway_tx_id text DEFAULT NULL::text,
    p_raw_notification jsonb DEFAULT NULL::jsonb
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    v_tx public.payment_transactions%rowtype;
    v_ord public.orders%rowtype;
    v_stall_id uuid;
    v_stall_owner uuid;
    v_stall_name text;
    v_convo_id uuid;
    v_item record;
    v_did_deduct boolean := false;
    v_fee integer := 0;
    v_net integer := 0;
    v_ref text;
    v_now timestamptz := now();
    v_safe_raw jsonb := case when p_raw_notification is not null then p_raw_notification - 'signature_key' else null end;
    v_final_status text;
    v_ledger_status text := 'available';
    v_needs_refund boolean := false;
    v_idem_key text := 'settle:' || trim(coalesce(p_gateway_order_id, '')) || ':' || coalesce(nullif(trim(p_gateway_tx_id), ''), 'default');
    v_result jsonb;
begin
    if not public.is_system_or_service_context() then
        raise exception 'Akses ditolak: hanya server payment gateway yang dapat menyelesaikan transaksi.';
    end if;

    select *
      into v_tx
      from public.payment_transactions
     where gateway_order_id = p_gateway_order_id
       for update;

    if not found then
        return jsonb_build_object('ok', false, 'error', 'transaction_not_found');
    end if;

    select *
      into v_ord
      from public.orders
     where id = v_tx.order_id
       for update;

    if not found then
        return jsonb_build_object('ok', false, 'error', 'order_not_found');
    end if;

    -- Idempotency check
    if (v_ord.payment_status = 'paid' and v_tx.status = 'paid')
       or exists (select 1 from public.payment_webhook_events e where e.idempotency_key = v_idem_key) then
        return jsonb_build_object(
            'ok', true,
            'already_paid', true,
            'idempotent', true,
            'order_id', v_ord.id,
            'payment_status', v_ord.payment_status,
            'needs_refund', coalesce(v_ord.needs_refund, false)
        );
    end if;

    perform set_config('app.gateway_webhook', 'on', true);

    v_fee := coalesce(v_tx.fee_idr, least(1000, v_ord.total_idr));
    v_net := greatest(0, v_ord.total_idr - v_fee);
    v_ref := 'Midtrans ' || upper(coalesce(v_tx.environment, 'sandbox')) || ' #' || coalesce(nullif(trim(p_gateway_tx_id), ''), p_gateway_order_id);

    if v_ord.status = 'cancelled' then
        -- Cancelled / expired order received late payment -> flag for admin refund, NEVER deliver or deduct stock
        v_final_status := 'cancelled';
        v_ledger_status := 'reversed';
        v_needs_refund := true;
        v_did_deduct := false;
        v_ref := left('PERLU REFUND ADMIN (pembayaran masuk setelah pesanan dibatalkan) · ' || v_ref, 220);
    else
        v_final_status := v_ord.status;
        v_did_deduct := coalesce(v_ord.stock_deducted, false);
        if not v_did_deduct then
            for v_item in
                select agg.menu_item_id, agg.total_qty as quantity, mi.stock
                  from (
                      select oi.menu_item_id, sum(oi.quantity)::integer as total_qty
                        from public.order_items oi
                       where oi.order_id = v_ord.id
                         and oi.menu_item_id is not null
                       group by oi.menu_item_id
                  ) agg
                  join public.menu_items mi on mi.id = agg.menu_item_id
                 order by mi.id
                   for update of mi
            loop
                if v_item.stock is not null then
                    if v_item.stock < v_item.quantity then
                        v_final_status := 'cancelled';
                        v_ledger_status := 'reversed';
                        v_needs_refund := true;
                        v_did_deduct := false;
                        v_ref := left('PERLU REFUND ADMIN (stok tidak mencukupi saat pelunasan) · ' || v_ref, 220);
                        exit;
                    end if;
                end if;
            end loop;

            if v_final_status <> 'cancelled' then
                perform set_config('app.internal_stock_op', 'on', true);
                for v_item in
                    select agg.menu_item_id, agg.total_qty as quantity, mi.stock
                      from (
                          select oi.menu_item_id, sum(oi.quantity)::integer as total_qty
                            from public.order_items oi
                           where oi.order_id = v_ord.id
                             and oi.menu_item_id is not null
                           group by oi.menu_item_id
                      ) agg
                      join public.menu_items mi on mi.id = agg.menu_item_id
                     order by mi.id
                loop
                    if v_item.stock is not null then
                        update public.menu_items
                           set stock = stock - v_item.quantity,
                               updated_at = v_now
                         where id = v_item.menu_item_id
                           and stock >= v_item.quantity;
                        v_did_deduct := true;
                    end if;
                end loop;
                perform set_config('app.internal_stock_op', '', true);
            end if;
        end if;
    end if;

    update public.orders
       set payment_status = 'paid',
           status = v_final_status,
           needs_refund = v_needs_refund,
           paid_at = coalesce(paid_at, v_now),
           payment_reference = v_ref,
           payment_expires_at = null,
           stock_deducted = v_did_deduct,
           updated_at = v_now
     where id = v_ord.id;

    update public.payment_transactions
       set status = 'paid',
           gateway_transaction_id = coalesce(nullif(trim(p_gateway_tx_id), ''), gateway_transaction_id),
           paid_at = coalesce(paid_at, v_now),
           raw_notification = coalesce(v_safe_raw, raw_notification),
           updated_at = v_now
     where id = v_tx.id;

    select s.id, s.owner_id, coalesce(nullif(trim(s.name), ''), 'Warung Jajanin')
      into v_stall_id, v_stall_owner, v_stall_name
      from public.stalls s
     where s.id = v_ord.stall_id;

    if v_stall_id is not null and v_stall_owner is not null then
        insert into public.seller_ledger (
            stall_id, seller_id, order_id, gross_amount, fee_idr, net_amount, status
        )
        values (
            v_stall_id, v_stall_owner, v_ord.id, v_ord.total_idr, v_fee, v_net, v_ledger_status
        )
        on conflict (order_id) do nothing;

        if v_final_status <> 'cancelled' and not v_needs_refund then
            select c.id
              into v_convo_id
              from public.conversations c
             where c.buyer_id = v_ord.user_id
               and c.seller_id = v_stall_owner
               and c.merged_into is null
             limit 1;

            if v_convo_id is not null and not exists (
                select 1
                  from public.chat_messages m
                 where m.conversation_id = v_convo_id
                   and m.message_type = 'auto_reply'
                   and m.body like '%#' || v_ord.pickup_code || '%lunas otomatis%'
            ) then
                insert into public.chat_messages (conversation_id, sender_id, body, message_type, is_read, created_at)
                values (
                    v_convo_id,
                    v_stall_owner,
                    'Pembayaran Midtrans untuk pesanan #' || v_ord.pickup_code || ' telah lunas otomatis. Pesananmu sedang menunggu konfirmasi penjual di ' || v_stall_name || '.',
                    'auto_reply',
                    false,
                    v_now
                );
                update public.conversations
                   set last_message_at = v_now,
                       updated_at = v_now
                 where id = v_convo_id;
            end if;
        end if;
    end if;

    v_result := jsonb_build_object(
        'ok', true,
        'already_paid', false,
        'idempotent', false,
        'order_id', v_ord.id,
        'payment_status', 'paid',
        'order_status', v_final_status,
        'needs_refund', v_needs_refund,
        'late_settlement_refund_required', v_needs_refund,
        'net_seller_amount', case when v_ledger_status = 'available' then v_net else 0 end
    );

    insert into public.payment_webhook_events (
        idempotency_key, gateway_order_id, gateway_transaction_id, event_status, order_id, result
    )
    values (
        v_idem_key, p_gateway_order_id, nullif(trim(coalesce(p_gateway_tx_id, '')), ''), 'settlement', v_ord.id, v_result
    )
    on conflict (idempotency_key) do nothing;

    perform set_config('app.gateway_webhook', '', true);

    return v_result;
end;
$function$;

-- 8. Update expire_unpaid_qris_orders() fallback sweep to use expires_at
CREATE OR REPLACE FUNCTION public.expire_unpaid_qris_orders()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    v_count integer := 0;
    v_ids uuid[];
begin
    if auth.uid() is null and not public.is_system_or_service_context() then
        return 0;
    end if;

    select array_agg(o.id)
      into v_ids
      from (
          select o2.id
            from public.orders o2
           where o2.status = 'pending'
             and o2.payment_status in ('unpaid', 'rejected')
             and coalesce(o2.expires_at, o2.payment_expires_at) is not null
             and coalesce(o2.expires_at, o2.payment_expires_at) <= now()
           order by coalesce(o2.expires_at, o2.payment_expires_at) asc
           limit 25
             for update skip locked
      ) o;

    if v_ids is null or array_length(v_ids, 1) = 0 then
        return 0;
    end if;

    perform set_config('app.qris_expiry_sweep', 'on', true);

    update public.payment_transactions pt
       set status = 'expired',
           updated_at = now()
     where pt.order_id = any(v_ids)
       and pt.status = 'pending';

    update public.orders o
       set status = 'cancelled',
           payment_reference = 'Otomatis dibatalkan (batas waktu pembayaran habis)',
           payment_expires_at = null,
           updated_at = now()
     where o.id = any(v_ids);

    get diagnostics v_count = row_count;
    perform set_config('app.qris_expiry_sweep', '', true);
    return v_count;
end;
$function$;

-- 7. Upgrade expire_gateway_payment():
--    For 'deny' / 'failure' while deadline has NOT passed: mark tx failed & order payment_status='rejected'
--    so buyer can retry payment before expires_at. For 'expire'/'cancel' (or deny past deadline), cancel order & release stock once.
CREATE OR REPLACE FUNCTION public.expire_gateway_payment(
    p_gateway_order_id text,
    p_gateway_status text DEFAULT 'expired'::text,
    p_raw_notification jsonb DEFAULT NULL::jsonb
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    v_tx public.payment_transactions%rowtype;
    v_ord public.orders%rowtype;
    v_item record;
    v_raw_status text := lower(coalesce(p_gateway_status, 'expired'));
    v_norm_status text := case v_raw_status
        when 'cancel' then 'cancelled'
        when 'cancelled' then 'cancelled'
        when 'deny' then 'failed'
        when 'failure' then 'failed'
        else 'expired'
    end;
    v_now timestamptz := now();
    v_deadline timestamptz;
    v_can_retry boolean := false;
    v_safe_raw jsonb := case when p_raw_notification is not null then p_raw_notification - 'signature_key' else null end;
    v_idem_key text := 'expire:' || trim(coalesce(p_gateway_order_id, '')) || ':' || v_norm_status;
    v_restored boolean := false;
    v_result jsonb;
begin
    if not public.is_system_or_service_context() then
        raise exception 'Akses ditolak.';
    end if;

    select *
      into v_tx
      from public.payment_transactions
     where gateway_order_id = p_gateway_order_id
       for update;

    if not found then
        return jsonb_build_object('ok', false, 'error', 'transaction_not_found');
    end if;

    select *
      into v_ord
      from public.orders
     where id = v_tx.order_id
       for update;

    if not found then
        return jsonb_build_object('ok', false, 'error', 'order_not_found');
    end if;

    if v_ord.payment_status = 'paid' then
        return jsonb_build_object('ok', true, 'skipped', 'already_paid', 'order_id', v_ord.id);
    end if;

    if v_ord.status = 'cancelled' and not coalesce(v_ord.stock_deducted, false) and v_tx.status in ('expired', 'failed', 'cancelled') then
        return jsonb_build_object('ok', true, 'idempotent', true, 'order_id', v_ord.id, 'status', v_tx.status, 'can_retry', false);
    end if;

    v_deadline := coalesce(v_ord.expires_at, v_ord.payment_expires_at);
    v_can_retry := (v_norm_status = 'failed') and v_ord.status = 'pending' and (v_deadline is null or v_deadline > v_now);

    perform set_config('app.gateway_webhook', 'on', true);

    update public.payment_transactions
       set status = v_norm_status,
           raw_notification = coalesce(v_safe_raw, raw_notification),
           updated_at = v_now
     where id = v_tx.id;

    if v_can_retry then
        update public.orders
           set payment_status = 'rejected',
               payment_reference = 'Pembayaran ditolak oleh gateway. Silakan coba bayar lagi sebelum batas waktu.',
               updated_at = v_now
         where id = v_ord.id;
    elsif v_ord.status = 'pending' then
        if v_ord.stock_deducted then
            perform set_config('app.internal_stock_op', 'on', true);
            for v_item in
                select agg.menu_item_id, agg.total_qty
                  from (
                      select oi.menu_item_id, sum(oi.quantity)::integer as total_qty
                        from public.order_items oi
                       where oi.order_id = v_ord.id
                         and oi.menu_item_id is not null
                       group by oi.menu_item_id
                  ) agg
                  join public.menu_items mi on mi.id = agg.menu_item_id
                 order by mi.id
                   for update of mi
            loop
                update public.menu_items
                   set stock = stock + v_item.total_qty,
                       updated_at = v_now
                 where id = v_item.menu_item_id
                   and stock is not null;
                v_restored := true;
            end loop;
            perform set_config('app.internal_stock_op', '', true);
        end if;

        update public.orders
           set status = 'cancelled',
               payment_reference = 'Pembayaran Midtrans ' || case v_norm_status when 'cancelled' then 'dibatalkan' when 'failed' then 'gagal' else 'kedaluwarsa' end,
               payment_expires_at = null,
               stock_deducted = false,
               updated_at = v_now
         where id = v_ord.id;
    end if;

    v_result := jsonb_build_object(
        'ok', true,
        'idempotent', false,
        'order_id', v_ord.id,
        'status', v_norm_status,
        'can_retry', v_can_retry,
        'stock_restored', v_restored
    );

    insert into public.payment_webhook_events (
        idempotency_key, gateway_order_id, gateway_transaction_id, event_status, order_id, result
    )
    values (
        v_idem_key, p_gateway_order_id, v_tx.gateway_transaction_id, v_norm_status, v_ord.id, v_result
    )
    on conflict (idempotency_key) do nothing;

    perform set_config('app.gateway_webhook', '', true);

    return v_result;
end;
$function$;

-- 8. Update expire_unpaid_qris_orders() fallback sweep to use expires_at
CREATE OR REPLACE FUNCTION public.expire_unpaid_qris_orders()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    v_count integer := 0;
    v_ids uuid[];
begin
    if auth.uid() is null and not public.is_system_or_service_context() then
        return 0;
    end if;

    select array_agg(o.id)
      into v_ids
      from (
          select o2.id
            from public.orders o2
           where o2.status = 'pending'
             and o2.payment_status in ('unpaid', 'rejected')
             and coalesce(o2.expires_at, o2.payment_expires_at) is not null
             and coalesce(o2.expires_at, o2.payment_expires_at) <= now()
           order by coalesce(o2.expires_at, o2.payment_expires_at) asc
           limit 25
             for update skip locked
      ) o;

    if v_ids is null or array_length(v_ids, 1) = 0 then
        return 0;
    end if;

    perform set_config('app.qris_expiry_sweep', 'on', true);

    update public.payment_transactions pt
       set status = 'expired',
           updated_at = now()
     where pt.order_id = any(v_ids)
       and pt.status = 'pending';

    update public.orders o
       set status = 'cancelled',
           payment_reference = 'Otomatis dibatalkan (batas waktu pembayaran habis)',
           payment_expires_at = null,
           updated_at = now()
     where o.id = any(v_ids);

    get diagnostics v_count = row_count;
    perform set_config('app.qris_expiry_sweep', '', true);
    return v_count;
end;
$function$;
