-- ============================================================================
-- Migration: 202612070001_v4_dual_bucket_daily_reset_and_po_quota.sql
-- Purpose:
--   Upgrade Jajanin from single shared stock pool to Dual-Bucket Inventory (Option A):
--     1. Kantong 1 — Stok Harian (Ready Stock / same_day):
--        - Controlled by `menu_items.daily_stock_capacity` (1..100).
--        - Automatically resets at 00:00 WIB every morning (lazy evaluation + pg_cron
--          00:05 WIB + atomic materialization inside `place_order_v3`).
--        - Editing `daily_stock_capacity` mid-day saves the new daily capacity AND
--          adjusts today's remaining `stock = greatest(0, new_cap - today_same_day_used)`.
--     2. Kantong 2 — Stok PO (Date-Based Quota per pickup_date):
--        - Independent quota per calendar date (`po_daily_quota`, fallback `daily_stock_capacity`).
--        - Pre-Order (`pre_order`) does NOT deduct `menu_items.stock` (Stok Harian hari ini)
--          and is NOT blocked when today's Ready Stock is 0 (for `both` & `next_day`).
--        - Products with `order_schedule = 'next_day'` (PO Saja) only require
--          `po_daily_quota` (1..100); `daily_stock_capacity` and `stock` may be NULL/0.
--     3. Yesterday `same_day` cancellations / expirations never inflate today's freshly
--        reset `stock` (`orders.stock_bucket_date` guard).
-- ============================================================================

-- 1. Schema additions
ALTER TABLE public.menu_items
    ADD COLUMN IF NOT EXISTS daily_stock_capacity integer,
    ADD COLUMN IF NOT EXISTS stock_last_reset_wib date;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conname = 'menu_items_daily_stock_capacity_chk'
           AND conrelid = 'public.menu_items'::regclass
    ) THEN
        ALTER TABLE public.menu_items
            ADD CONSTRAINT menu_items_daily_stock_capacity_chk
            CHECK (daily_stock_capacity IS NULL OR (daily_stock_capacity >= 0 AND daily_stock_capacity <= 100));
    END IF;
END $$;

ALTER TABLE public.orders
    ADD COLUMN IF NOT EXISTS stock_bucket_date date;

-- 2. Backfill existing orders & menu_items cleanly under internal_stock_op
DO $$
DECLARE
    v_wib_date date := (now() at time zone 'Asia/Jakarta')::date;
BEGIN
    PERFORM set_config('app.internal_stock_op', 'on', true);

    UPDATE public.orders
       SET stock_bucket_date = pickup_date
     WHERE order_mode = 'same_day'
       AND stock_deducted = true
       AND stock_bucket_date IS NULL;

    UPDATE public.menu_items
       SET daily_stock_capacity = CASE
               WHEN order_schedule = 'next_day' THEN NULL
               ELSE COALESCE(
                   daily_stock_capacity,
                   CASE WHEN COALESCE(stock, 0) > 0 THEN LEAST(100, stock) ELSE 10 END
               )
           END,
           stock_last_reset_wib = CASE
               WHEN order_schedule = 'next_day' THEN NULL
               ELSE COALESCE(stock_last_reset_wib, v_wib_date)
           END,
           po_daily_quota = CASE
               WHEN order_schedule IN ('next_day', 'both') THEN
                   COALESCE(po_daily_quota, CASE WHEN COALESCE(stock, 0) > 0 THEN LEAST(100, stock) ELSE 10 END)
               ELSE po_daily_quota
           END,
           stock = CASE
               WHEN order_schedule = 'next_day' THEN NULL
               ELSE stock
           END;

    PERFORM set_config('app.internal_stock_op', '', true);
END $$;

-- 3. Helpers for today's same_day consumption & effective daily stock evaluation
CREATE OR REPLACE FUNCTION public.same_day_used_on_date(
    p_menu_item_id uuid,
    p_wib_date date DEFAULT ((now() at time zone 'Asia/Jakarta')::date)
)
RETURNS integer
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path TO ''
AS $function$
    select coalesce(sum(oi.quantity), 0)::integer
      from public.order_items oi
      join public.orders o on o.id = oi.order_id
     where oi.menu_item_id = p_menu_item_id
       and o.order_mode = 'same_day'
       and o.pickup_date = p_wib_date
       and o.status <> 'cancelled'
       and coalesce(o.stock_deducted, false) = true
       and not (
           lower(coalesce(o.payment_method, '')) = 'qris'
           and o.payment_status in ('unpaid', 'rejected')
           and coalesce(o.expires_at, o.payment_expires_at) is not null
           and coalesce(o.expires_at, o.payment_expires_at) <= now()
       );
$function$;

REVOKE ALL ON FUNCTION public.same_day_used_on_date(uuid, date) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.same_day_used_on_date(uuid, date) TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.effective_daily_stock(
    p_stock integer,
    p_daily_capacity integer,
    p_last_reset date,
    p_order_schedule text,
    p_wib_date date DEFAULT ((now() at time zone 'Asia/Jakarta')::date)
)
RETURNS integer
LANGUAGE sql
IMMUTABLE
SET search_path TO ''
AS $function$
    select case
        when p_order_schedule = 'next_day' then null::integer
        when p_daily_capacity is not null and (p_last_reset is null or p_last_reset < p_wib_date) then p_daily_capacity
        else p_stock
    end;
$function$;

REVOKE ALL ON FUNCTION public.effective_daily_stock(integer, integer, date, text, date) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.effective_daily_stock(integer, integer, date, text, date) TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.reset_daily_menu_stocks(
    p_wib_date date DEFAULT ((now() at time zone 'Asia/Jakarta')::date)
)
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
DECLARE
    v_count integer := 0;
BEGIN
    IF auth.uid() IS NOT NULL AND NOT public.is_system_or_service_context() THEN
        RAISE EXCEPTION 'Akses ditolak.';
    END IF;

    PERFORM set_config('app.internal_stock_op', 'on', true);

    UPDATE public.menu_items
       SET stock = greatest(0, daily_stock_capacity - public.same_day_used_on_date(id, p_wib_date)),
           stock_last_reset_wib = p_wib_date,
           updated_at = now()
     WHERE order_schedule IN ('same_day', 'both')
       AND daily_stock_capacity IS NOT NULL
       AND (stock_last_reset_wib IS NULL OR stock_last_reset_wib < p_wib_date);

    GET DIAGNOSTICS v_count = ROW_COUNT;

    PERFORM set_config('app.internal_stock_op', '', true);
    RETURN v_count;
END;
$function$;

REVOKE ALL ON FUNCTION public.reset_daily_menu_stocks(date) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reset_daily_menu_stocks(date) TO service_role;

-- Schedule daily 00:05 WIB (17:05 UTC) automatic ready-stock reset if pg_cron is installed
DO $$
DECLARE
    v_job_id bigint;
BEGIN
    IF EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'cron') THEN
        SELECT jobid INTO v_job_id FROM cron.job WHERE jobname = 'jajanin_daily_stock_reset';
        IF v_job_id IS NOT NULL THEN
            PERFORM cron.unschedule(v_job_id);
        END IF;
        PERFORM cron.schedule(
            'jajanin_daily_stock_reset',
            '5 17 * * *',
            $cron$SELECT public.reset_daily_menu_stocks();$cron$
        );
    END IF;
END $$;

-- 4. Upgrade guard_menu_mutation() for Dual-Bucket + Mid-Day Capacity Edit + PO-Only (next_day)
CREATE OR REPLACE FUNCTION public.guard_menu_mutation()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    v_internal_stock_op boolean := (
        public.is_system_or_service_context()
        or pg_trigger_depth() > 1
        or coalesce(current_setting('app.internal_stock_op', true), '') = 'on'
        or coalesce(current_setting('app.skip_stock_restore', true), '') = 'on'
    );
    v_wib_date date := (now() at time zone 'Asia/Jakarta')::date;
    v_cap integer;
    v_today_used integer;
begin
    if public.is_system_or_service_context() then
        if TG_OP = 'DELETE' then
            return old;
        end if;
        return new;
    end if;

    if public.is_developer() then
        raise exception 'Developer tidak mengelola produk.';
    end if;

    if public.i_am_suspended() then
        raise exception 'Akun ditangguhkan. Hubungi developer Jajanin.';
    end if;

    if not v_internal_stock_op and not public.is_seller() then
        raise exception 'Hanya penjual terverifikasi yang dapat mengelola produk.';
    end if;

    if TG_OP = 'DELETE' then
        return old;
    end if;

    if not v_internal_stock_op then
        new.name := left(trim(coalesce(new.name, '')), 120);
        if char_length(new.name) < 2 then
            raise exception 'Nama menu minimal 2 karakter.';
        end if;
        if new.price_idr is null or new.price_idr < 500 or new.price_idr > 10000000 then
            raise exception 'Harga menu harus antara Rp 500 sampai Rp 10.000.000.';
        end if;
        if new.variant_sections is null or jsonb_typeof(new.variant_sections) <> 'array' then
            new.variant_sections := '[]'::jsonb;
        end if;
        if new.po_start_date is not null and new.po_end_date is not null and new.po_end_date < new.po_start_date then
            raise exception 'Batas akhir Pre-Order tidak boleh sebelum tanggal mulai Pre-Order.';
        end if;

        if new.order_schedule = 'next_day' then
            -- PO Saja: only po_daily_quota is required (1..100); Stok Harian may be empty/0
            if new.po_daily_quota is null or new.po_daily_quota < 1 or new.po_daily_quota > 100 then
                raise exception 'Kuota PO per tanggal wajib diisi antara 1 sampai 100 untuk produk Pre-Order.';
            end if;
            new.daily_stock_capacity := null;
            new.stock := null;
            new.stock_last_reset_wib := null;
        else
            -- Same-Day or Both: daily_stock_capacity is required (1..100)
            if new.order_schedule = 'both' and new.po_daily_quota is not null then
                if new.po_daily_quota < 1 or new.po_daily_quota > 100 then
                    raise exception 'Kuota PO per tanggal harus antara 1 sampai 100.';
                end if;
            end if;

            if TG_OP = 'INSERT' then
                v_cap := coalesce(nullif(new.daily_stock_capacity, 0), new.stock);
                if v_cap is null or v_cap < 1 or v_cap > 100 then
                    raise exception 'Stok harian wajib diisi antara 1 sampai 100 sebelum menjual produk.';
                end if;
                new.daily_stock_capacity := v_cap;
                new.stock := v_cap;
                new.stock_last_reset_wib := v_wib_date;
            elsif TG_OP = 'UPDATE' then
                v_today_used := public.same_day_used_on_date(new.id, v_wib_date);

                if (new.daily_stock_capacity is distinct from old.daily_stock_capacity)
                   or (old.order_schedule = 'next_day') then
                    if new.daily_stock_capacity is null or new.daily_stock_capacity < 1 or new.daily_stock_capacity > 100 then
                        raise exception 'Stok harian wajib diisi antara 1 sampai 100.';
                    end if;
                    new.stock := greatest(0, new.daily_stock_capacity - v_today_used);
                    new.stock_last_reset_wib := v_wib_date;
                elsif new.stock is distinct from old.stock then
                    if new.stock is null or new.stock < 0 or new.stock > 100 then
                        raise exception 'Stok wajib diisi antara 0 sampai 100.';
                    end if;
                    if new.stock > 0 then
                        new.daily_stock_capacity := least(100, greatest(1, new.stock + v_today_used));
                    else
                        new.daily_stock_capacity := coalesce(old.daily_stock_capacity, 1);
                    end if;
                    new.stock_last_reset_wib := v_wib_date;
                elsif new.is_available = true and old.is_available = false then
                    v_cap := coalesce(new.daily_stock_capacity, new.stock);
                    if v_cap is null or v_cap < 1 or v_cap > 100 then
                        raise exception 'Stok harian wajib diisi antara 1 sampai 100 sebelum mengaktifkan produk.';
                    end if;
                end if;
            end if;
        end if;
    end if;

    return new;
end;
$function$;

-- 5. Upgrade guard_order_mutation():
--    Restore menu_items.stock ONLY for same_day orders from today's WIB stock bucket
--    so cancelled/expired yesterday orders never inflate today's reset stock, and
--    pre_order cancellations never touch today's Ready Stock.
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
    v_exp_mins integer;
    v_wib_today date := (now() at time zone 'Asia/Jakarta')::date;
    v_can_restore boolean;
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
        v_can_restore := old.stock_deducted
            and old.order_mode = 'same_day'
            and coalesce(old.stock_bucket_date, old.pickup_date) = v_wib_today;
        if v_can_restore then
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
                   and order_schedule <> 'next_day'
                   and stock is not null
                   and (stock_last_reset_wib is null or stock_last_reset_wib = v_wib_today);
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
        v_can_restore := new.status = 'cancelled'
            and old.stock_deducted
            and old.order_mode = 'same_day'
            and coalesce(old.stock_bucket_date, old.pickup_date) = v_wib_today;
        if v_can_restore then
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
                   and order_schedule <> 'next_day'
                   and stock is not null
                   and (stock_last_reset_wib is null or stock_last_reset_wib = v_wib_today);
            end loop;
            perform set_config('app.internal_stock_op', '', true);
        end if;
        if new.status = 'cancelled' then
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
        if lower(coalesce(new.payment_method, '')) = 'qris' then
            v_exp_mins := public.get_payment_expiry_minutes();
            new.expires_at := now() + make_interval(mins => v_exp_mins);
            new.payment_expires_at := new.expires_at;
        else
            v_exp_hours := public.get_order_expiry_hours();
            new.expires_at := now() + make_interval(hours => v_exp_hours);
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

        if TG_OP = 'DELETE' then
            raise exception 'Pesanan tidak dapat dihapus secara langsung.';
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
            v_can_restore := old.stock_deducted
                and old.order_mode = 'same_day'
                and coalesce(old.stock_bucket_date, old.pickup_date) = v_wib_today;
            if v_can_restore then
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
                       and order_schedule <> 'next_day'
                       and stock is not null
                       and (stock_last_reset_wib is null or stock_last_reset_wib = v_wib_today);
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
       or new.pickup_date is distinct from old.pickup_date
       or (new.status <> 'cancelled' and new.stock_deducted is distinct from old.stock_deducted) then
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
            v_can_restore := old.stock_deducted
                and coalesce(current_setting('app.skip_stock_restore', true), '') <> 'on'
                and old.order_mode = 'same_day'
                and coalesce(old.stock_bucket_date, old.pickup_date) = v_wib_today;
            if v_can_restore then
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
                       and order_schedule <> 'next_day'
                       and stock is not null
                       and (stock_last_reset_wib is null or stock_last_reset_wib = v_wib_today);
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
               and v_wib_today < old.pickup_date
               and new.status in ('preparing', 'processing', 'ready', 'completed') then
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

-- 6. Upgrade place_order_v3():
--    - Dual-Bucket Option A: same_day uses & resets daily ready stock; pre_order uses
--      date-based PO quota (`po_daily_quota` / fallback `daily_stock_capacity`) and
--      NEVER deducts today's ready stock (`menu_items.stock`).
CREATE OR REPLACE FUNCTION public.place_order_v3(
    p_items jsonb,
    p_payment_method text,
    p_order_mode text DEFAULT 'same_day'::text,
    p_pickup_session text DEFAULT 'Istirahat 1'::text,
    p_pickup_date text DEFAULT NULL::text
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    method text := lower(trim(coalesce(p_payment_method, '')));
    v_mode text := lower(trim(coalesce(p_order_mode, 'same_day')));
    v_session text := trim(coalesce(p_pickup_session, 'Istirahat 1'));
    v_raw_date text := trim(coalesce(p_pickup_date, ''));
    v_order_id uuid := gen_random_uuid();
    total bigint := 1000;
    it jsonb;
    it_row record;
    agg_row record;
    pid uuid;
    qty integer;
    v_variant text;
    v_display_item_name text;
    prod_name text;
    prod_price integer;
    prod_available boolean;
    prod_stock integer;
    prod_daily_cap integer;
    prod_last_reset date;
    prod_stall_id uuid;
    prod_schedule text;
    prod_po_dates text;
    prod_cutoff_hour smallint;
    prod_daily_quota integer;
    prod_effective_quota integer;
    prod_require_qris boolean;
    prod_allow_weekend boolean;
    prod_po_start_date date;
    prod_po_end_date date;
    prod_variants jsonb;
    v_has_required_variants boolean;
    v_allowed_dates text[];
    v_stall_id uuid := null;
    v_stall_owner uuid := null;
    v_stall_name text := 'Warung Jajanin';
    v_stall_open boolean := true;
    v_owner_status text := 'active';
    v_owner_is_seller boolean := false;
    v_requires_qris boolean := false;
    v_requires_qris_reason text := '';
    wib_now timestamp := now() at time zone 'Asia/Jakarta';
    wib_date date := (now() at time zone 'Asia/Jakarta')::date;
    v_pickup_date date;
    v_cutoff_ts timestamp;
    v_used_quota integer;
    v_buyer_po_count integer;
    v_unpaid_qris_count integer;
    v_expires_at timestamptz := null;
    v_pay_expires_at timestamptz := null;
    v_any_stock_deducted boolean := false;
    v_stock_bucket_date date := null;
    stall_order_num integer;
    new_pickup_code text;
    v_convo_id uuid;
    v_items_summary text := '';
    v_total_qty integer := 0;
    v_first_title text := '';
    v_first_img text := '';
    v_sched_text text := '';
    v_order_card_json text;
    v_chat_ts timestamptz;
begin
    if uid is null then
        raise exception 'Masuk dulu sebelum memesan.';
    end if;

    perform pg_advisory_xact_lock(hashtext(uid::text)::bigint);
    perform public.expire_unpaid_qris_orders();

    if exists (select 1 from public.profiles p where p.id = uid and p.account_status = 'suspended') then
        raise exception 'Akun ditangguhkan. Hubungi developer Jajanin.';
    end if;

    if method not in ('cash', 'qris') then
        raise exception 'Metode bayar tidak valid.';
    end if;
    if v_mode not in ('same_day', 'pre_order') then
        raise exception 'Jadwal pengambilan tidak valid.';
    end if;
    if v_session = '' then
        v_session := 'Istirahat 1';
    end if;
    if char_length(v_session) > 40 then
        raise exception 'Sesi pengambilan terlalu panjang.';
    end if;

    if method = 'qris' then
        select count(*)::integer
          into v_unpaid_qris_count
          from public.orders o
         where o.user_id = uid
           and o.status = 'pending'
           and lower(coalesce(o.payment_method, '')) = 'qris'
           and o.payment_status in ('unpaid', 'rejected');
        if v_unpaid_qris_count >= 2 then
            raise exception 'Kamu masih punya 2 pesanan Midtrans yang belum dibayar. Selesaikan atau batalkan dulu sebelum memesan lagi.';
        end if;
    end if;

    if v_mode = 'same_day' then
        v_pickup_date := wib_date;
    else
        if v_raw_date = '' then
            v_pickup_date := wib_date + 1;
        else
            v_pickup_date := public.try_parse_iso_date(v_raw_date);
            if v_pickup_date is null then
                raise exception 'Format tanggal pengambilan tidak valid (YYYY-MM-DD).';
            end if;
        end if;
        if v_pickup_date < (wib_date + 1) then
            raise exception 'Tanggal Pre-Order minimal mulai besok.';
        end if;
        if v_pickup_date > (wib_date + 30) then
            raise exception 'Tanggal Pre-Order maksimal 30 hari ke depan.';
        end if;

        select count(*)::integer
          into v_buyer_po_count
          from public.orders o
         where o.user_id = uid
           and o.order_mode = 'pre_order'
           and o.pickup_date = v_pickup_date
           and o.status <> 'cancelled';
        if v_buyer_po_count >= 2 then
            raise exception 'Maksimal 2 pesanan Pre-Order aktif untuk tanggal %.', v_pickup_date::text;
        end if;

        if v_pickup_date > (wib_date + 3) then
            v_requires_qris := true;
            v_requires_qris_reason := 'Pre-Order lebih dari 3 hari wajib pembayaran Midtrans di muka.';
        end if;
    end if;

    if jsonb_typeof(p_items) <> 'array' or jsonb_array_length(p_items) = 0 then
        raise exception 'Keranjang masih kosong.';
    end if;
    if jsonb_array_length(p_items) > 30 then
        raise exception 'Maksimal 30 baris menu dalam satu pesanan.';
    end if;

    for it in select * from jsonb_array_elements(p_items) loop
        begin
            pid := (it ->> 'menu_item_id')::uuid;
            qty := (it ->> 'quantity')::integer;
        exception when others then
            raise exception 'Format item tidak valid.';
        end;
        if pid is null or qty is null or qty < 1 or qty > 99 then
            raise exception 'Jumlah per menu harus antara 1 sampai 99.';
        end if;
    end loop;

    for agg_row in
        select (el ->> 'menu_item_id')::uuid as menu_item_id,
               sum((el ->> 'quantity')::integer)::integer as total_qty
          from jsonb_array_elements(p_items) as el
         group by (el ->> 'menu_item_id')::uuid
         order by (el ->> 'menu_item_id')::uuid
    loop
        perform pg_advisory_xact_lock(hashtext('menu_item:' || agg_row.menu_item_id::text)::bigint);
        perform 1 from public.menu_items mi where mi.id = agg_row.menu_item_id for update;
        if not found then
            raise exception 'Menu tidak ditemukan.';
        end if;
    end loop;

    for it in select * from jsonb_array_elements(p_items) loop
        pid := (it ->> 'menu_item_id')::uuid;
        qty := (it ->> 'quantity')::integer;
        v_variant := left(trim(coalesce(it ->> 'variant_label', '')), 120);

        select mi.stall_id, mi.name, mi.price_idr, mi.is_available, mi.stock,
               mi.daily_stock_capacity, mi.stock_last_reset_wib,
               mi.order_schedule, coalesce(mi.po_dates, ''),
               mi.po_cutoff_hour, mi.po_daily_quota, mi.po_require_qris, mi.po_allow_weekend,
               mi.po_start_date, mi.po_end_date,
               coalesce(mi.variant_sections, '[]'::jsonb)
          into prod_stall_id, prod_name, prod_price, prod_available, prod_stock,
               prod_daily_cap, prod_last_reset,
               prod_schedule, prod_po_dates,
               prod_cutoff_hour, prod_daily_quota, prod_require_qris, prod_allow_weekend,
               prod_po_start_date, prod_po_end_date,
               prod_variants
          from public.menu_items mi
         where mi.id = pid;

        if not found then
            raise exception 'Menu tidak ditemukan.';
        end if;
        if v_stall_id is null then
            v_stall_id := prod_stall_id;
        elsif v_stall_id <> prod_stall_id then
            raise exception 'Semua menu dalam satu pesanan harus dari warung yang sama.';
        end if;
        if not prod_available then
            raise exception 'Menu % sedang tidak tersedia.', prod_name;
        end if;
        if prod_price is null or prod_price <= 0 then
            raise exception 'Harga menu % tidak valid.', prod_name;
        end if;

        if jsonb_typeof(prod_variants) = 'array' then
            select exists (
                select 1
                  from jsonb_array_elements(prod_variants) sec
                 where jsonb_typeof(sec -> 'options') = 'array'
                   and jsonb_array_length(sec -> 'options') > 0
            ) into v_has_required_variants;
        else
            v_has_required_variants := false;
        end if;

        if v_has_required_variants and v_variant = '' then
            raise exception 'Pilih varian / rasa terlebih dahulu untuk menu %.', prod_name;
        end if;

        if v_mode = 'same_day' and prod_schedule = 'next_day' then
            raise exception 'Menu % khusus Pre-Order (pilih tanggal ambil).', prod_name;
        end if;
        if v_mode = 'pre_order' and prod_schedule = 'same_day' then
            raise exception 'Menu % khusus ambil Hari Ini.', prod_name;
        end if;

        if v_mode = 'pre_order' then
            if prod_po_start_date is not null and wib_date < prod_po_start_date then
                raise exception 'Pre-Order % baru dibuka mulai tanggal %.', prod_name, prod_po_start_date::text;
            end if;
            if prod_po_end_date is not null and wib_date > prod_po_end_date then
                raise exception 'Batas pemesanan Pre-Order % telah berakhir pada %.', prod_name, prod_po_end_date::text;
            end if;

            if not prod_allow_weekend and extract(isodow from v_pickup_date) in (6, 7) then
                raise exception 'Pre-Order hanya tersedia pada hari sekolah (Senin-Jumat).';
            end if;

            v_cutoff_ts := (v_pickup_date - 1)::timestamp + make_interval(hours => prod_cutoff_hour);
            if wib_now >= v_cutoff_ts then
                raise exception 'Batas pemesanan PO % untuk tanggal % sudah ditutup (maks. H-1 pukul %:00 WIB).',
                    prod_name, v_pickup_date::text, lpad(prod_cutoff_hour::text, 2, '0');
            end if;

            if prod_schedule = 'next_day' and trim(prod_po_dates) = '' then
                raise exception 'Penjual belum menentukan tanggal kalender PO untuk menu %.', prod_name;
            end if;
            if trim(prod_po_dates) <> '' then
                select array_agg(parsed::text)
                  into v_allowed_dates
                  from (
                      select public.try_parse_iso_date(d) as parsed
                        from unnest(string_to_array(prod_po_dates, ',')) as d
                  ) t
                 where parsed is not null;
                if v_allowed_dates is null or array_length(v_allowed_dates, 1) = 0 then
                    raise exception 'Tanggal kalender PO untuk menu % tidak valid.', prod_name;
                end if;
                if not (v_pickup_date::text = any(v_allowed_dates)) then
                    raise exception 'Tanggal PO % tidak tersedia untuk menu %.', v_pickup_date::text, prod_name;
                end if;
            end if;

            if prod_require_qris then
                v_requires_qris := true;
                if v_requires_qris_reason = '' then
                    v_requires_qris_reason := 'Menu PO ' || prod_name || ' mewajibkan pembayaran Midtrans di muka.';
                end if;
            end if;
        end if;

        total := total + (prod_price::bigint * qty::bigint);
        if total > 2000000000 then
            raise exception 'Total pesanan melebihi batas transaksi.';
        end if;
    end loop;

    -- Bucket validation:
    --   * same_day -> materializes daily morning reset if needed, validates against daily Ready Stock
    --   * pre_order -> validates against date-based PO quota (`po_daily_quota` / fallback `daily_stock_capacity`), NEVER touches Ready Stock
    for agg_row in
        select (el ->> 'menu_item_id')::uuid as menu_item_id,
               sum((el ->> 'quantity')::integer)::integer as total_qty
          from jsonb_array_elements(p_items) as el
         group by (el ->> 'menu_item_id')::uuid
         order by (el ->> 'menu_item_id')::uuid
    loop
        select mi.name, mi.stock, mi.daily_stock_capacity, mi.stock_last_reset_wib, mi.order_schedule, mi.po_daily_quota
          into prod_name, prod_stock, prod_daily_cap, prod_last_reset, prod_schedule, prod_daily_quota
          from public.menu_items mi
         where mi.id = agg_row.menu_item_id;

        if v_mode = 'same_day' then
            if prod_schedule <> 'next_day'
               and prod_daily_cap is not null
               and (prod_last_reset is null or prod_last_reset < wib_date) then
                perform set_config('app.internal_stock_op', 'on', true);
                prod_stock := greatest(0, prod_daily_cap - public.same_day_used_on_date(agg_row.menu_item_id, wib_date));
                update public.menu_items
                   set stock = prod_stock,
                       stock_last_reset_wib = wib_date,
                       updated_at = now()
                 where id = agg_row.menu_item_id;
                perform set_config('app.internal_stock_op', '', true);
            end if;

            if prod_stock is not null then
                if prod_stock <= 0 then
                    raise exception 'Stok hari ini untuk % sudah habis (0).', prod_name;
                end if;
                if prod_stock < agg_row.total_qty then
                    raise exception 'Stok hari ini untuk % tidak mencukupi (tersisa %).', prod_name, prod_stock;
                end if;
                v_any_stock_deducted := true;
                v_stock_bucket_date := wib_date;
            end if;
        else
            -- pre_order: lock & check per-date PO quota only
            prod_effective_quota := coalesce(prod_daily_quota, prod_daily_cap);
            if prod_effective_quota is not null then
                perform pg_advisory_xact_lock(hashtext('po_quota:' || agg_row.menu_item_id::text || ':' || v_pickup_date::text)::bigint);
                select coalesce(sum(oi.quantity), 0)::integer
                  into v_used_quota
                  from public.order_items oi
                  join public.orders o on o.id = oi.order_id
                 where oi.menu_item_id = agg_row.menu_item_id
                   and o.order_mode = 'pre_order'
                   and o.pickup_date = v_pickup_date
                   and o.status <> 'cancelled'
                   and not (
                       lower(coalesce(o.payment_method, '')) = 'qris'
                       and o.payment_status in ('unpaid', 'rejected')
                       and coalesce(o.expires_at, o.payment_expires_at) is not null
                       and coalesce(o.expires_at, o.payment_expires_at) <= now()
                   );
                if (v_used_quota + agg_row.total_qty) > prod_effective_quota then
                    if v_used_quota >= prod_effective_quota then
                        raise exception 'Kuota PO % pada tanggal % sudah habis.', prod_name, v_pickup_date::text;
                    else
                        raise exception 'Kuota PO % pada tanggal % tidak cukup (tersisa % porsi).',
                            prod_name, v_pickup_date::text, greatest(0, prod_effective_quota - v_used_quota);
                    end if;
                end if;
            end if;
        end if;
    end loop;

    select s.owner_id,
           coalesce(nullif(trim(s.name), ''), 'Warung Jajanin'),
           coalesce(s.is_open, true),
           coalesce(p.account_status, 'active'),
           (coalesce(p.role, '') = 'seller' or coalesce(p.is_seller_verified, false) = true)
      into v_stall_owner, v_stall_name, v_stall_open, v_owner_status, v_owner_is_seller
      from public.stalls s
      left join public.profiles p on p.id = s.owner_id
     where s.id = v_stall_id;
    if not found then
        raise exception 'Warung tidak ditemukan.';
    end if;
    if not v_stall_open then
        raise exception 'Warung sedang tutup dan belum menerima pesanan.';
    end if;
    if v_stall_owner is not null then
        if v_owner_status = 'suspended' then
            raise exception 'Warung ini sedang ditangguhkan dan tidak dapat menerima pesanan.';
        end if;
        if not v_owner_is_seller then
            raise exception 'Warung ini belum terverifikasi untuk menerima pesanan.';
        end if;
        if v_stall_owner = uid then
            raise exception 'Kamu tidak bisa memesan menu dari warung milik sendiri.';
        end if;
    end if;

    if v_mode = 'pre_order' and v_requires_qris and method <> 'qris' then
        raise exception '%', v_requires_qris_reason;
    end if;

    if exists (
        select 1
          from public.orders o
         where o.user_id = uid
           and o.stall_id = v_stall_id
           and o.total_idr = total::integer
           and o.order_mode = v_mode
           and o.pickup_date is not distinct from v_pickup_date
           and lower(coalesce(o.payment_method, '')) = method
           and o.status <> 'cancelled'
           and o.created_at >= now() - interval '5 seconds'
    ) then
        raise exception 'Pesanan serupa baru saja dibuat. Periksa daftar pesananmu sebelum memesan ulang.';
    end if;

    if method = 'qris' then
        v_expires_at := now() + make_interval(mins => public.get_payment_expiry_minutes());
        v_pay_expires_at := v_expires_at;
    else
        v_expires_at := now() + make_interval(hours => public.get_order_expiry_hours());
    end if;

    perform pg_advisory_xact_lock(hashtext('stall:' || v_stall_id::text)::bigint);

    select count(*) + 1 into stall_order_num
      from public.orders o
     where o.stall_id = v_stall_id
        or (o.stall_id is null and exists (
            select 1 from public.order_items oi
            join public.menu_items mi on mi.id = oi.menu_item_id
            where oi.order_id = o.id and mi.stall_id = v_stall_id
        ));
    new_pickup_code := lpad(stall_order_num::text, 3, '0');
    while exists (select 1 from public.orders where pickup_code = new_pickup_code) loop
        stall_order_num := stall_order_num + 1;
        new_pickup_code := lpad(stall_order_num::text, 3, '0');
    end loop;

    perform set_config('app.place_order_rpc', 'on', true);
    perform set_config('app.internal_stock_op', 'on', true);

    insert into public.orders (
        id, user_id, stall_id, status, total_idr, payment_method, payment_status,
        pickup_code, order_mode, pickup_date, pickup_session,
        expires_at, payment_expires_at, stock_deducted, stock_bucket_date
    )
    values (
        v_order_id, uid, v_stall_id, 'pending', total::integer, method, 'unpaid',
        new_pickup_code, v_mode, v_pickup_date, v_session,
        v_expires_at, v_pay_expires_at, v_any_stock_deducted, v_stock_bucket_date
    );

    perform set_config('app.place_order_rpc', '', true);

    if v_mode = 'same_day' then
        for agg_row in
            select (el ->> 'menu_item_id')::uuid as menu_item_id,
                   sum((el ->> 'quantity')::integer)::integer as total_qty
              from jsonb_array_elements(p_items) as el
             group by (el ->> 'menu_item_id')::uuid
             order by (el ->> 'menu_item_id')::uuid
        loop
            select mi.name, mi.stock
              into prod_name, prod_stock
              from public.menu_items mi
             where mi.id = agg_row.menu_item_id;

            if prod_stock is not null then
                update public.menu_items
                   set stock = stock - agg_row.total_qty,
                       updated_at = now()
                 where id = agg_row.menu_item_id
                   and stock >= agg_row.total_qty;
                if not found then
                    raise exception 'Stok % berubah saat memesan, coba lagi.', prod_name;
                end if;
            end if;
        end loop;
    end if;

    perform set_config('app.internal_stock_op', '', true);

    for it_row in
        select (el ->> 'menu_item_id')::uuid as menu_item_id,
               (el ->> 'quantity')::integer as quantity,
               left(trim(coalesce(el ->> 'variant_label', '')), 120) as variant_label
          from jsonb_array_elements(p_items) as el
    loop
        select mi.name, mi.price_idr
          into prod_name, prod_price
          from public.menu_items mi
         where mi.id = it_row.menu_item_id;

        v_display_item_name := case
            when it_row.variant_label <> '' then left(prod_name || ' (' || it_row.variant_label || ')', 140)
            else prod_name
        end;

        insert into public.order_items (order_id, menu_item_id, item_name, variant_label, unit_price_idr, quantity)
        values (v_order_id, it_row.menu_item_id, v_display_item_name, it_row.variant_label, prod_price, it_row.quantity);
    end loop;

    if v_stall_owner is not null and v_stall_owner <> uid then
        begin
            perform pg_advisory_xact_lock(hashtext('chat_pair:' || uid::text || ':' || v_stall_owner::text)::bigint);

            update public.conversations as conv
               set order_id = null,
                   conversation_type = 'product_inquiry'
             where conv.order_id = v_order_id
               and (conv.buyer_id <> uid or conv.seller_id <> v_stall_owner or conv.merged_into is not null);

            v_chat_ts := now();

            select c.id
              into v_convo_id
              from public.conversations c
             where c.buyer_id = uid
               and c.seller_id = v_stall_owner
               and c.merged_into is null
             order by coalesce(c.last_message_at, c.updated_at, c.created_at) desc
             limit 1
               for update;

            if v_convo_id is null then
                insert into public.conversations (buyer_id, seller_id, stall_id, order_id, conversation_type, last_message_at)
                values (uid, v_stall_owner, v_stall_id, v_order_id, 'order', v_chat_ts)
                returning id into v_convo_id;
            else
                update public.conversations
                   set stall_id = coalesce(v_stall_id, stall_id),
                       order_id = v_order_id,
                       conversation_type = 'order',
                       last_message_at = v_chat_ts,
                       updated_at = v_chat_ts
                 where id = v_convo_id;
            end if;

            select string_agg(oi.item_name || ' ' || oi.quantity || 'x', ', '),
                   coalesce(sum(oi.quantity), 0)::integer,
                   min(oi.item_name),
                   (
                       select mi.image_url
                         from public.order_items oi2
                         join public.menu_items mi on mi.id = oi2.menu_item_id
                        where oi2.order_id = v_order_id
                          and mi.image_url is not null
                        limit 1
                   )
              into v_items_summary, v_total_qty, v_first_title, v_first_img
              from public.order_items oi
             where oi.order_id = v_order_id;

            v_sched_text := case
                when v_mode = 'pre_order' then 'PO ' || v_pickup_date::text || ' · ' || v_session
                else 'Hari ini · ' || v_session
            end;

            v_order_card_json := jsonb_build_object(
                'kind', 'order_card',
                'order_id', v_order_id::text,
                'pickup_code', new_pickup_code,
                'stall_name', v_stall_name,
                'title', coalesce(v_first_title, 'Pesanan Jajanin'),
                'items_summary', left(coalesce(v_items_summary, 'Pesanan Jajanin'), 140),
                'total_qty', v_total_qty,
                'total_idr', total::integer,
                'payment_method', method,
                'payment_status', 'unpaid',
                'status', 'pending',
                'schedule', left(v_sched_text, 100),
                'image_url', coalesce(v_first_img, '')
            )::text;

            insert into public.chat_messages (conversation_id, sender_id, body, message_type, is_read, created_at)
            values (v_convo_id, uid, v_order_card_json, 'order_card', false, v_chat_ts);
        exception when others then
            raise warning 'auto_chat on place_order_v3 failed for order %: %', v_order_id, sqlerrm;
        end;
    end if;

    return jsonb_build_object(
        'id', v_order_id,
        'pickup_code', new_pickup_code,
        'total_idr', total::integer,
        'payment_method', method,
        'status', 'pending',
        'payment_status', 'unpaid',
        'order_mode', v_mode,
        'pickup_date', v_pickup_date::text,
        'pickup_session', v_session,
        'expires_at', v_expires_at,
        'payment_expires_at', v_pay_expires_at,
        'stock_deducted', v_any_stock_deducted,
        'stock_bucket_date', v_stock_bucket_date
    );
end;
$function$;

-- 7. Upgrade cancellation / expiry / payment settlement / reversal RPCs for Dual-Bucket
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
    v_wib_today date := (now() at time zone 'Asia/Jakarta')::date;
    v_restored boolean := false;
    v_can_restore boolean;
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

    v_can_restore := v_ord.stock_deducted
        and v_ord.order_mode = 'same_day'
        and coalesce(v_ord.stock_bucket_date, v_ord.pickup_date) = v_wib_today;

    if v_can_restore then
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
               and order_schedule <> 'next_day'
               and stock is not null
               and (stock_last_reset_wib is null or stock_last_reset_wib = v_wib_today);
            if found then
                v_restored := true;
            end if;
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
    v_wib_today date := (now() at time zone 'Asia/Jakarta')::date;
    v_restored boolean := false;
    v_can_restore boolean;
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

    v_can_restore := v_ord.stock_deducted
        and v_ord.order_mode = 'same_day'
        and coalesce(v_ord.stock_bucket_date, v_ord.pickup_date) = v_wib_today;

    if v_can_restore then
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
               and order_schedule <> 'next_day'
               and stock is not null
               and (stock_last_reset_wib is null or stock_last_reset_wib = v_wib_today);
            if found then
                v_restored := true;
            end if;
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
    v_wib_today date := (now() at time zone 'Asia/Jakarta')::date;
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
        v_final_status := 'cancelled';
        v_ledger_status := 'reversed';
        v_needs_refund := true;
        v_did_deduct := false;
        v_ref := left('PERLU REFUND ADMIN (pembayaran masuk setelah pesanan dibatalkan) · ' || v_ref, 220);
    else
        v_final_status := v_ord.status;
        v_did_deduct := coalesce(v_ord.stock_deducted, false);

        -- Only same_day orders use/deduct menu_items.stock; pre_order uses date-based PO quota
        if v_ord.order_mode = 'same_day' and not v_did_deduct then
            for v_item in
                select agg.menu_item_id, agg.total_qty as quantity, mi.stock, mi.daily_stock_capacity, mi.stock_last_reset_wib, mi.order_schedule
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
                if v_item.order_schedule <> 'next_day' and v_item.stock is not null then
                    if public.effective_daily_stock(v_item.stock, v_item.daily_stock_capacity, v_item.stock_last_reset_wib, v_item.order_schedule, v_wib_today) < v_item.quantity then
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
                    select agg.menu_item_id, agg.total_qty as quantity, mi.stock, mi.daily_stock_capacity, mi.stock_last_reset_wib, mi.order_schedule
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
                    if v_item.order_schedule <> 'next_day' and v_item.stock is not null then
                        update public.menu_items
                           set stock = greatest(0, public.effective_daily_stock(stock, daily_stock_capacity, stock_last_reset_wib, order_schedule, v_wib_today) - v_item.quantity),
                               stock_last_reset_wib = v_wib_today,
                               updated_at = v_now
                         where id = v_item.menu_item_id;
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
           stock_bucket_date = case when v_ord.order_mode = 'same_day' and v_did_deduct then coalesce(stock_bucket_date, v_wib_today) else stock_bucket_date end,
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
    v_wib_today date := (now() at time zone 'Asia/Jakarta')::date;
    v_deadline timestamptz;
    v_can_retry boolean := false;
    v_safe_raw jsonb := case when p_raw_notification is not null then p_raw_notification - 'signature_key' else null end;
    v_idem_key text := 'expire:' || trim(coalesce(p_gateway_order_id, '')) || ':' || v_norm_status;
    v_restored boolean := false;
    v_can_restore boolean;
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
        v_can_restore := v_ord.stock_deducted
            and v_ord.order_mode = 'same_day'
            and coalesce(v_ord.stock_bucket_date, v_ord.pickup_date) = v_wib_today;
        if v_can_restore then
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
                   and order_schedule <> 'next_day'
                   and stock is not null
                   and (stock_last_reset_wib is null or stock_last_reset_wib = v_wib_today);
                if found then
                    v_restored := true;
                end if;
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

CREATE OR REPLACE FUNCTION public.reverse_gateway_payment(
    p_gateway_order_id text,
    p_gateway_status text DEFAULT 'refund'::text,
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
    v_now timestamptz := now();
    v_wib_today date := (now() at time zone 'Asia/Jakarta')::date;
    v_safe_raw jsonb := case when p_raw_notification is not null then p_raw_notification - 'signature_key' else null end;
    v_norm_status text := lower(coalesce(nullif(trim(p_gateway_status), ''), 'refund'));
    v_is_full_reversal boolean := v_norm_status in ('refund', 'chargeback');
    v_idem_key text := 'reverse:' || trim(coalesce(p_gateway_order_id, '')) || ':' || v_norm_status;
    v_reason text := left('Midtrans ' || upper(v_norm_status), 120);
    v_restored boolean := false;
    v_can_restore boolean;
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

    if exists (select 1 from public.payment_webhook_events e where e.idempotency_key = v_idem_key) then
        return jsonb_build_object(
            'ok', true,
            'idempotent', true,
            'order_id', v_ord.id,
            'reversed', true
        );
    end if;

    perform set_config('app.gateway_webhook', 'on', true);

    update public.payment_transactions
       set status = 'cancelled',
           raw_notification = coalesce(v_safe_raw, raw_notification),
           updated_at = v_now
     where id = v_tx.id;

    update public.seller_ledger
       set status = 'reversed'
     where order_id = v_ord.id
       and status = 'available';

    if v_is_full_reversal and v_ord.status in ('pending', 'confirmed') then
        v_can_restore := coalesce(v_ord.stock_deducted, false)
            and v_ord.order_mode = 'same_day'
            and coalesce(v_ord.stock_bucket_date, v_ord.pickup_date) = v_wib_today;
        if v_can_restore then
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
                   and order_schedule <> 'next_day'
                   and stock is not null
                   and (stock_last_reset_wib is null or stock_last_reset_wib = v_wib_today);
                if found then
                    v_restored := true;
                end if;
            end loop;
            perform set_config('app.internal_stock_op', '', true);
        end if;

        update public.orders
           set status = 'cancelled',
               payment_status = 'unpaid',
               stock_deducted = false,
               payment_expires_at = null,
               payment_reference = left(v_reason || ' (stok dikembalikan) · ' || coalesce(payment_reference, ''), 220),
               updated_at = v_now
         where id = v_ord.id;
    else
        update public.orders
           set payment_reference = left(v_reason || ' · ' || coalesce(payment_reference, ''), 220),
               updated_at = v_now
         where id = v_ord.id;
    end if;

    v_result := jsonb_build_object(
        'ok', true,
        'idempotent', false,
        'order_id', v_ord.id,
        'reversed', true,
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

CREATE OR REPLACE FUNCTION public.cancel_seller_order_v2(
    p_order_id uuid,
    p_reason text,
    p_restore_stock boolean DEFAULT true,
    p_mark_out_of_stock boolean DEFAULT false
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    v_reason text := left(trim(coalesce(p_reason, '')), 220);
    v_order record;
    v_restore boolean := coalesce(p_restore_stock, true) and not coalesce(p_mark_out_of_stock, false);
    v_wib_today date := (now() at time zone 'Asia/Jakarta')::date;
begin
    if uid is null then
        raise exception 'Sesi berakhir. Silakan masuk ulang.';
    end if;
    if v_reason = '' then
        raise exception 'Alasan pembatalan wajib diisi.';
    end if;
    if not public.is_seller() or not public.is_order_for_seller(p_order_id) then
        raise exception 'Gagal membatalkan pesanan. Pastikan ini pesanan warungmu.';
    end if;
    if public.i_am_suspended() then
        raise exception 'Akun ditangguhkan. Hubungi developer Jajanin.';
    end if;

    select id, status, stall_id, stock_deducted, order_mode, pickup_date, stock_bucket_date,
           payment_method, payment_status, payment_proof_url
      into v_order
      from public.orders
     where id = p_order_id
       for update;
    if not found then
        raise exception 'Pesanan tidak ditemukan.';
    end if;
    if v_order.status in ('ready', 'completed', 'cancelled') then
        raise exception 'Pesanan yang sudah siap diambil, selesai, atau dibatalkan tidak dapat dibatalkan.';
    end if;
    if v_order.payment_status = 'paid' then
        raise exception 'Pesanan yang sudah lunas tidak dapat dibatalkan oleh penjual.';
    end if;
    if lower(coalesce(v_order.payment_method, '')) = 'qris' then
        if v_order.payment_status = 'waiting_verification'
           or nullif(trim(coalesce(v_order.payment_proof_url, '')), '') is not null then
            raise exception 'Pesanan Midtrans sedang diproses dan tidak dapat dibatalkan manual.';
        end if;
    end if;

    if not v_restore then
        perform set_config('app.skip_stock_restore', 'on', true);
    end if;

    update public.orders
       set status = 'cancelled',
           payment_reference = v_reason,
           updated_at = now()
     where id = p_order_id;

    perform set_config('app.skip_stock_restore', '', true);

    if coalesce(p_mark_out_of_stock, false) then
        perform set_config('app.internal_stock_op', 'on', true);
        update public.menu_items mi
           set stock = 0,
               stock_last_reset_wib = v_wib_today,
               updated_at = now()
          from public.order_items oi
         where oi.order_id = p_order_id
           and oi.menu_item_id = mi.id
           and mi.order_schedule <> 'next_day'
           and mi.stock is not null
           and (v_order.stall_id is null or mi.stall_id = v_order.stall_id);
        perform set_config('app.internal_stock_op', '', true);
    end if;

    return jsonb_build_object(
        'ok', true,
        'order_id', p_order_id,
        'stock_restored', (
            v_order.stock_deducted
            and v_restore
            and v_order.order_mode = 'same_day'
            and coalesce(v_order.stock_bucket_date, v_order.pickup_date) = v_wib_today
        ),
        'marked_out_of_stock', coalesce(p_mark_out_of_stock, false)
    );
end;
$function$;

-- 8. Upgrade po_slot_availability():
--    Independent date-based quota per pickup date (NOT bounded by today's Ready Stock).
CREATE OR REPLACE FUNCTION public.po_slot_availability(p_menu_item_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    mi record;
    wib_now timestamp := now() at time zone 'Asia/Jakarta';
    wib_date date := (now() at time zone 'Asia/Jakarta')::date;
    v_dates date[];
    v_d date;
    v_used integer;
    v_paid integer;
    v_reserved integer;
    v_effective_quota integer;
    v_remaining integer;
    v_cutoff timestamp;
    v_closed boolean;
    v_reason text;
    v_result jsonb := '{}'::jsonb;
begin
    if auth.uid() is null then
        raise exception 'Masuk dulu untuk melihat ketersediaan PO.';
    end if;

    select id, order_schedule, stock, daily_stock_capacity, is_available,
           coalesce(po_dates, '') as po_dates,
           po_cutoff_hour, po_daily_quota, po_require_qris, po_allow_weekend,
           po_start_date, po_end_date, pickup_sessions
      into mi
      from public.menu_items
     where id = p_menu_item_id;

    if not found then
        return jsonb_build_object('dates', '{}'::jsonb);
    end if;

    v_effective_quota := coalesce(mi.po_daily_quota, mi.daily_stock_capacity);

    if trim(mi.po_dates) <> '' then
        select array_agg(distinct parsed order by parsed)
          into v_dates
          from (
              select public.try_parse_iso_date(d) as parsed
                from unnest(string_to_array(mi.po_dates, ',')) as d
          ) t
         where parsed is not null
           and parsed between (wib_date + 1) and (wib_date + 30);
    else
        select array_agg((wib_date + gs)::date order by gs)
          into v_dates
          from generate_series(1, 14) as gs;
    end if;

    if v_dates is not null then
        foreach v_d in array v_dates loop
            v_cutoff := (v_d - 1)::timestamp + make_interval(hours => mi.po_cutoff_hour);
            v_closed := false;
            v_reason := null;

            if not mi.is_available then
                v_closed := true;
                v_reason := 'Menu sedang nonaktif';
            elsif mi.order_schedule = 'same_day' then
                v_closed := true;
                v_reason := 'Menu khusus ambil Hari Ini';
            elsif mi.po_start_date is not null and wib_date < mi.po_start_date then
                v_closed := true;
                v_reason := 'PO dibuka mulai ' || mi.po_start_date::text;
            elsif mi.po_end_date is not null and wib_date > mi.po_end_date then
                v_closed := true;
                v_reason := 'Batas PO berakhir ' || mi.po_end_date::text;
            elsif not mi.po_allow_weekend and extract(isodow from v_d) in (6, 7) then
                v_closed := true;
                v_reason := 'Hari libur (Sabtu/Minggu)';
            elsif wib_now >= v_cutoff then
                v_closed := true;
                v_reason := 'Lewat batas pesan H-1 ' || lpad(mi.po_cutoff_hour::text, 2, '0') || ':00 WIB';
            end if;

            select coalesce(sum(oi.quantity), 0)::integer,
                   coalesce(sum(case when o.payment_status = 'paid' then oi.quantity else 0 end), 0)::integer,
                   coalesce(sum(case when o.payment_status <> 'paid' then oi.quantity else 0 end), 0)::integer
              into v_used, v_paid, v_reserved
              from public.order_items oi
              join public.orders o on o.id = oi.order_id
             where oi.menu_item_id = mi.id
               and o.order_mode = 'pre_order'
               and o.pickup_date = v_d
               and o.status <> 'cancelled'
               and not (
                   lower(coalesce(o.payment_method, '')) = 'qris'
                   and o.payment_status in ('unpaid', 'rejected')
                   and coalesce(o.expires_at, o.payment_expires_at) is not null
                   and coalesce(o.expires_at, o.payment_expires_at) <= now()
               );

            if v_effective_quota is not null then
                v_remaining := greatest(0, v_effective_quota - v_used);
            else
                v_remaining := null;
            end if;

            if v_remaining is not null and v_remaining <= 0 and not v_closed then
                v_closed := true;
                v_reason := 'Kuota PO habis';
            end if;

            v_result := v_result || jsonb_build_object(
                v_d::text,
                jsonb_build_object(
                    'used', v_used,
                    'paid_qty', v_paid,
                    'reserved_qty', v_reserved,
                    'quota', v_effective_quota,
                    'remaining', v_remaining,
                    'closed', v_closed,
                    'close_reason', v_reason
                )
            );
        end loop;
    end if;

    return jsonb_build_object(
        'stock', mi.stock,
        'daily_stock_capacity', mi.daily_stock_capacity,
        'cutoff_hour', mi.po_cutoff_hour,
        'daily_quota', v_effective_quota,
        'require_qris', mi.po_require_qris,
        'allow_weekend', mi.po_allow_weekend,
        'po_start_date', mi.po_start_date,
        'po_end_date', mi.po_end_date,
        'pickup_sessions', mi.pickup_sessions,
        'dates', v_result
    );
end;
$function$;

-- 9. Upgrade get_seller_inventory_summary() & get_catalog_inventory_summary()
--    - Same-day metrics reflect TODAY's WIB ready-stock bucket (auto-reset via effective_daily_stock).
--    - PO metrics reflect the nearest open PO date independently of today's ready stock.
--    - `both` items whose Ready Stock today is 0 stay purchasable (`PO`) if PO quota remains.
CREATE OR REPLACE FUNCTION public.get_seller_inventory_summary()
RETURNS TABLE (
    menu_item_id uuid,
    total_stock integer,
    available_stock integer,
    reserved_stock integer,
    sold_stock integer,
    po_quota integer,
    po_sold_qty integer,
    po_reserved_qty integer,
    po_remaining integer,
    po_next_date date,
    po_start_date date,
    po_end_date date,
    inventory_status text
)
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    wib_now timestamp := now() at time zone 'Asia/Jakarta';
    wib_date date := (now() at time zone 'Asia/Jakarta')::date;
begin
    if uid is null then
        return;
    end if;

    return query
    with my_items as (
        select mi.*,
               public.effective_daily_stock(
                   mi.stock, mi.daily_stock_capacity, mi.stock_last_reset_wib, mi.order_schedule, wib_date
               ) as eff_avail,
               coalesce(mi.po_daily_quota, mi.daily_stock_capacity) as eff_po_quota
          from public.menu_items mi
          join public.stalls s on s.id = mi.stall_id
         where s.owner_id = uid
    ),
    order_agg as (
        select
            oi.menu_item_id,
            coalesce(sum(
                case
                    when o.order_mode = 'same_day'
                     and o.pickup_date = wib_date
                     and o.payment_status <> 'paid'
                     and coalesce(o.stock_deducted, false) = true
                     and not (
                         lower(coalesce(o.payment_method, '')) = 'qris'
                         and o.payment_status in ('unpaid', 'rejected')
                         and coalesce(o.expires_at, o.payment_expires_at) is not null
                         and coalesce(o.expires_at, o.payment_expires_at) <= now()
                     )
                    then oi.quantity else 0
                end
            ), 0)::integer as reserved_qty,
            coalesce(sum(
                case
                    when o.order_mode = 'same_day'
                     and o.pickup_date = wib_date
                     and o.payment_status = 'paid'
                    then oi.quantity else 0
                end
            ), 0)::integer as sold_qty
        from public.order_items oi
        join public.orders o on o.id = oi.order_id
        join my_items mi on mi.id = oi.menu_item_id
       where o.status <> 'cancelled'
       group by oi.menu_item_id
    ),
    po_next as (
        select
            mi.id as menu_item_id,
            next_slot.d as next_po_date,
            next_slot.used_on_date,
            next_slot.paid_on_date,
            next_slot.reserved_on_date
        from my_items mi
        left join lateral (
            select
                slot_eval.d,
                slot_eval.used_on_date,
                slot_eval.paid_on_date,
                slot_eval.reserved_on_date
            from (
                select
                    cand.d,
                    coalesce((
                        select sum(oi2.quantity)::integer
                          from public.order_items oi2
                          join public.orders o2 on o2.id = oi2.order_id
                         where oi2.menu_item_id = mi.id
                           and o2.order_mode = 'pre_order'
                           and o2.pickup_date = cand.d
                           and o2.status <> 'cancelled'
                           and not (
                               lower(coalesce(o2.payment_method, '')) = 'qris'
                               and o2.payment_status in ('unpaid', 'rejected')
                               and coalesce(o2.expires_at, o2.payment_expires_at) is not null
                               and coalesce(o2.expires_at, o2.payment_expires_at) <= now()
                           )
                    ), 0) as used_on_date,
                    coalesce((
                        select sum(oi2.quantity)::integer
                          from public.order_items oi2
                          join public.orders o2 on o2.id = oi2.order_id
                         where oi2.menu_item_id = mi.id
                           and o2.order_mode = 'pre_order'
                           and o2.pickup_date = cand.d
                           and o2.status <> 'cancelled'
                           and o2.payment_status = 'paid'
                    ), 0) as paid_on_date,
                    coalesce((
                        select sum(oi2.quantity)::integer
                          from public.order_items oi2
                          join public.orders o2 on o2.id = oi2.order_id
                         where oi2.menu_item_id = mi.id
                           and o2.order_mode = 'pre_order'
                           and o2.pickup_date = cand.d
                           and o2.status <> 'cancelled'
                           and o2.payment_status <> 'paid'
                           and not (
                               lower(coalesce(o2.payment_method, '')) = 'qris'
                               and o2.payment_status in ('unpaid', 'rejected')
                               and coalesce(o2.expires_at, o2.payment_expires_at) is not null
                               and coalesce(o2.expires_at, o2.payment_expires_at) <= now()
                           )
                    ), 0) as reserved_on_date
                from (
                    select d
                      from (
                          select public.try_parse_iso_date(tok) as d
                            from unnest(
                                case
                                    when trim(coalesce(mi.po_dates, '')) <> '' then string_to_array(mi.po_dates, ',')
                                    else (select array_agg((wib_date + gs)::text) from generate_series(1, 14) gs)
                                end
                            ) as tok
                      ) parsed_dates
                     where d is not null
                       and d between (wib_date + 1) and (wib_date + 30)
                       and (mi.po_allow_weekend or extract(isodow from d) not in (6, 7))
                       and wib_now < ((d - 1)::timestamp + make_interval(hours => mi.po_cutoff_hour))
                ) cand
            ) slot_eval
            order by (mi.eff_po_quota is not null and slot_eval.used_on_date >= mi.eff_po_quota) asc,
                     slot_eval.d asc
            limit 1
        ) next_slot on mi.order_schedule in ('next_day', 'both')
    ),
    computed as (
        select
            mi.*,
            greatest(0, coalesce(mi.eff_avail, 0))::integer as avail_today,
            coalesce(oa.reserved_qty, 0)::integer as res_today,
            coalesce(oa.sold_qty, 0)::integer as sold_today,
            pn.next_po_date,
            coalesce(pn.paid_on_date, 0)::integer as pn_paid,
            coalesce(pn.reserved_on_date, 0)::integer as pn_reserved,
            case
                when mi.order_schedule = 'same_day' then null
                when mi.po_start_date is not null and wib_date < mi.po_start_date then 0
                when mi.po_end_date is not null and wib_date > mi.po_end_date then 0
                when pn.next_po_date is null then 0
                when mi.eff_po_quota is not null then greatest(0, mi.eff_po_quota - coalesce(pn.used_on_date, 0))
                else null
            end::integer as calc_po_rem
        from my_items mi
        left join order_agg oa on oa.menu_item_id = mi.id
        left join po_next pn on pn.menu_item_id = mi.id
    )
    select
        c.id as menu_item_id,
        case
            when c.order_schedule = 'next_day' then 0
            else (c.avail_today + c.res_today + c.sold_today)
        end::integer as total_stock,
        c.avail_today as available_stock,
        c.res_today as reserved_stock,
        c.sold_today as sold_stock,
        case when c.order_schedule = 'same_day' then null else c.eff_po_quota end::integer as po_quota,
        c.pn_paid as po_sold_qty,
        c.pn_reserved as po_reserved_qty,
        c.calc_po_rem as po_remaining,
        c.next_po_date as po_next_date,
        c.po_start_date,
        c.po_end_date,
        case
            when not c.is_available then 'NONAKTIF'
            when c.order_schedule = 'same_day' then
                case when c.eff_avail is not null and c.avail_today <= 0 then 'HABIS' else 'TERSEDIA' end
            when c.order_schedule = 'next_day' then
                case when c.next_po_date is null or (c.calc_po_rem is not null and c.calc_po_rem <= 0) then 'KUOTA_PO_HABIS' else 'PO' end
            else
                case
                    when c.eff_avail is not null and c.avail_today <= 0 then
                        case when c.next_po_date is not null and (c.calc_po_rem is null or c.calc_po_rem > 0) then 'PO' else 'HABIS' end
                    else 'TERSEDIA'
                end
        end::text as inventory_status
    from computed c;
end;
$function$;

CREATE OR REPLACE FUNCTION public.get_catalog_inventory_summary()
RETURNS TABLE (
    menu_item_id uuid,
    total_stock integer,
    available_stock integer,
    reserved_stock integer,
    sold_stock integer,
    po_quota integer,
    po_sold_qty integer,
    po_reserved_qty integer,
    po_remaining integer,
    po_next_date date,
    po_start_date date,
    po_end_date date,
    inventory_status text
)
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    wib_now timestamp := now() at time zone 'Asia/Jakarta';
    wib_date date := (now() at time zone 'Asia/Jakarta')::date;
begin
    return query
    with visible_items as (
        select mi.*,
               public.effective_daily_stock(
                   mi.stock, mi.daily_stock_capacity, mi.stock_last_reset_wib, mi.order_schedule, wib_date
               ) as eff_avail,
               coalesce(mi.po_daily_quota, mi.daily_stock_capacity) as eff_po_quota
          from public.menu_items mi
          join public.stalls s on s.id = mi.stall_id
         where mi.is_available = true
           and coalesce(s.is_open, true) = true
    ),
    order_agg as (
        select
            oi.menu_item_id,
            coalesce(sum(
                case
                    when o.order_mode = 'same_day'
                     and o.pickup_date = wib_date
                     and o.payment_status <> 'paid'
                     and coalesce(o.stock_deducted, false) = true
                     and not (
                         lower(coalesce(o.payment_method, '')) = 'qris'
                         and o.payment_status in ('unpaid', 'rejected')
                         and coalesce(o.expires_at, o.payment_expires_at) is not null
                         and coalesce(o.expires_at, o.payment_expires_at) <= now()
                     )
                    then oi.quantity else 0
                end
            ), 0)::integer as reserved_qty,
            coalesce(sum(
                case
                    when o.order_mode = 'same_day'
                     and o.pickup_date = wib_date
                     and o.payment_status = 'paid'
                    then oi.quantity else 0
                end
            ), 0)::integer as sold_qty
        from public.order_items oi
        join public.orders o on o.id = oi.order_id
        join visible_items vi on vi.id = oi.menu_item_id
       where o.status <> 'cancelled'
       group by oi.menu_item_id
    ),
    po_next as (
        select
            vi.id as menu_item_id,
            next_slot.d as next_po_date,
            next_slot.used_on_date,
            next_slot.paid_on_date,
            next_slot.reserved_on_date
        from visible_items vi
        left join lateral (
            select
                slot_eval.d,
                slot_eval.used_on_date,
                slot_eval.paid_on_date,
                slot_eval.reserved_on_date
            from (
                select
                    cand.d,
                    coalesce((
                        select sum(oi2.quantity)::integer
                          from public.order_items oi2
                          join public.orders o2 on o2.id = oi2.order_id
                         where oi2.menu_item_id = vi.id
                           and o2.order_mode = 'pre_order'
                           and o2.pickup_date = cand.d
                           and o2.status <> 'cancelled'
                           and not (
                               lower(coalesce(o2.payment_method, '')) = 'qris'
                               and o2.payment_status in ('unpaid', 'rejected')
                               and coalesce(o2.expires_at, o2.payment_expires_at) is not null
                               and coalesce(o2.expires_at, o2.payment_expires_at) <= now()
                           )
                    ), 0) as used_on_date,
                    coalesce((
                        select sum(oi2.quantity)::integer
                          from public.order_items oi2
                          join public.orders o2 on o2.id = oi2.order_id
                         where oi2.menu_item_id = vi.id
                           and o2.order_mode = 'pre_order'
                           and o2.pickup_date = cand.d
                           and o2.status <> 'cancelled'
                           and o2.payment_status = 'paid'
                    ), 0) as paid_on_date,
                    coalesce((
                        select sum(oi2.quantity)::integer
                          from public.order_items oi2
                          join public.orders o2 on o2.id = oi2.order_id
                         where oi2.menu_item_id = vi.id
                           and o2.order_mode = 'pre_order'
                           and o2.pickup_date = cand.d
                           and o2.status <> 'cancelled'
                           and o2.payment_status <> 'paid'
                           and not (
                               lower(coalesce(o2.payment_method, '')) = 'qris'
                               and o2.payment_status in ('unpaid', 'rejected')
                               and coalesce(o2.expires_at, o2.payment_expires_at) is not null
                               and coalesce(o2.expires_at, o2.payment_expires_at) <= now()
                           )
                    ), 0) as reserved_on_date
                from (
                    select d
                      from (
                          select public.try_parse_iso_date(tok) as d
                            from unnest(
                                case
                                    when trim(coalesce(vi.po_dates, '')) <> '' then string_to_array(vi.po_dates, ',')
                                    else (select array_agg((wib_date + gs)::text) from generate_series(1, 14) gs)
                                end
                            ) as tok
                      ) parsed_dates
                     where d is not null
                       and d between (wib_date + 1) and (wib_date + 30)
                       and (vi.po_allow_weekend or extract(isodow from d) not in (6, 7))
                       and wib_now < ((d - 1)::timestamp + make_interval(hours => vi.po_cutoff_hour))
                ) cand
            ) slot_eval
            order by (vi.eff_po_quota is not null and slot_eval.used_on_date >= vi.eff_po_quota) asc,
                     slot_eval.d asc
            limit 1
        ) next_slot on vi.order_schedule in ('next_day', 'both')
    ),
    computed as (
        select
            vi.*,
            greatest(0, coalesce(vi.eff_avail, 0))::integer as avail_today,
            coalesce(oa.reserved_qty, 0)::integer as res_today,
            coalesce(oa.sold_qty, 0)::integer as sold_today,
            pn.next_po_date,
            coalesce(pn.paid_on_date, 0)::integer as pn_paid,
            coalesce(pn.reserved_on_date, 0)::integer as pn_reserved,
            case
                when vi.order_schedule = 'same_day' then null
                when vi.po_start_date is not null and wib_date < vi.po_start_date then 0
                when vi.po_end_date is not null and wib_date > vi.po_end_date then 0
                when pn.next_po_date is null then 0
                when vi.eff_po_quota is not null then greatest(0, vi.eff_po_quota - coalesce(pn.used_on_date, 0))
                else null
            end::integer as calc_po_rem
        from visible_items vi
        left join order_agg oa on oa.menu_item_id = vi.id
        left join po_next pn on pn.menu_item_id = vi.id
    )
    select
        c.id as menu_item_id,
        case
            when c.order_schedule = 'next_day' then 0
            else (c.avail_today + c.res_today + c.sold_today)
        end::integer as total_stock,
        c.avail_today as available_stock,
        c.res_today as reserved_stock,
        c.sold_today as sold_stock,
        case when c.order_schedule = 'same_day' then null else c.eff_po_quota end::integer as po_quota,
        c.pn_paid as po_sold_qty,
        c.pn_reserved as po_reserved_qty,
        c.calc_po_rem as po_remaining,
        c.next_po_date as po_next_date,
        c.po_start_date,
        c.po_end_date,
        case
            when c.order_schedule = 'same_day' then
                case when c.eff_avail is not null and c.avail_today <= 0 then 'HABIS' else 'TERSEDIA' end
            when c.order_schedule = 'next_day' then
                case when c.next_po_date is null or (c.calc_po_rem is not null and c.calc_po_rem <= 0) then 'KUOTA_PO_HABIS' else 'PO' end
            else
                case
                    when c.eff_avail is not null and c.avail_today <= 0 then
                        case when c.next_po_date is not null and (c.calc_po_rem is null or c.calc_po_rem > 0) then 'PO' else 'HABIS' end
                    else 'TERSEDIA'
                end
        end::text as inventory_status
    from computed c;
end;
$function$;

-- 10. Upgrade get_public_store_profile() so effective_daily_stock & daily_stock_capacity stay consistent on store view
CREATE OR REPLACE FUNCTION public.get_public_store_profile(p_stall_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
STABLE SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    v_stall jsonb;
    v_products jsonb := '[]'::jsonb;
    v_recent_ratings jsonb := '[]'::jsonb;
    v_wib_date date := (now() at time zone 'Asia/Jakarta')::date;
begin
    if uid is null then
        raise exception 'Masuk terlebih dahulu untuk melihat profil toko.';
    end if;
    if p_stall_id is null then
        raise exception 'Toko tidak ditemukan.';
    end if;

    select jsonb_build_object(
        'id', s.id,
        'name', s.name,
        'bio', public.clean_public_stall_bio(s.public_bio, s.description),
        'store_category', coalesce(nullif(trim(s.store_category), ''), 'Makanan & Minuman'),
        'location', case when trim(coalesce(s.location, '')) in ('', 'Kantin') then '' else trim(s.location) end,
        'is_open', s.is_open,
        'is_verified', s.is_verified,
        'verified_at', s.verified_at,
        'completed_orders_count', s.completed_orders_count,
        'logo_url', s.logo_url,
        'banner_url', s.banner_url,
        'has_qris', true,
        'owner_id', s.owner_id,
        'seller_name', public.clean_public_person_name(p.display_name),
        'created_at', s.created_at,
        'avg_rating', coalesce(rs.avg_overall, 0)::double precision,
        'avg_rating_store', coalesce(rs.avg_store, 0)::double precision,
        'avg_rating_duration', coalesce(rs.avg_duration, 0)::double precision,
        'avg_rating_taste', coalesce(rs.avg_taste, 0)::double precision,
        'rating_count', coalesce(rs.rating_count, 0)::integer
    )
      into v_stall
      from public.stalls s
      left join public.profiles p on p.id = s.owner_id
      left join lateral (
          select round(avg(r.rating_overall)::numeric, 2) as avg_overall,
                 round(avg(r.rating_store)::numeric, 2) as avg_store,
                 round(avg(r.rating_duration)::numeric, 2) as avg_duration,
                 round(avg(r.rating_taste)::numeric, 2) as avg_taste,
                 count(*)::integer as rating_count
            from public.order_ratings r
           where r.stall_id = s.id
      ) rs on true
     where s.id = p_stall_id
       and (
           s.owner_id = uid
           or public.is_developer()
           or coalesce(p.account_status, 'active') <> 'suspended'
       );

    if v_stall is null then
        raise exception 'Toko tidak ditemukan atau sedang tidak aktif.';
    end if;

    select coalesce(
        jsonb_agg(
            jsonb_build_object(
                'id', mi.id,
                'name', mi.name,
                'description', mi.description,
                'category', mi.category,
                'price_idr', mi.price_idr,
                'image_url', mi.image_url,
                'image_urls', coalesce(mi.image_urls, '[]'::jsonb),
                'is_available', mi.is_available,
                'stock', public.effective_daily_stock(mi.stock, mi.daily_stock_capacity, mi.stock_last_reset_wib, mi.order_schedule, v_wib_date),
                'daily_stock_capacity', mi.daily_stock_capacity,
                'stall_id', mi.stall_id,
                'ingredients', mi.ingredients,
                'order_schedule', mi.order_schedule,
                'pickup_sessions', mi.pickup_sessions,
                'po_dates', mi.po_dates,
                'po_cutoff_hour', mi.po_cutoff_hour,
                'po_daily_quota', mi.po_daily_quota,
                'po_require_qris', mi.po_require_qris,
                'po_allow_weekend', mi.po_allow_weekend,
                'variant_sections', coalesce(mi.variant_sections, '[]'::jsonb)
            )
            order by mi.is_available desc,
                     (mi.order_schedule = 'next_day' or public.effective_daily_stock(mi.stock, mi.daily_stock_capacity, mi.stock_last_reset_wib, mi.order_schedule, v_wib_date) is null or public.effective_daily_stock(mi.stock, mi.daily_stock_capacity, mi.stock_last_reset_wib, mi.order_schedule, v_wib_date) > 0) desc,
                     mi.created_at desc
        ),
        '[]'::jsonb
    )
      into v_products
      from public.menu_items mi
     where mi.stall_id = p_stall_id
       and mi.is_available = true
       and mi.name <> ''
       and mi.price_idr > 0;

    select coalesce(
        jsonb_agg(
            jsonb_build_object(
                'id', r.id,
                'buyer_name', coalesce(nullif(public.clean_public_person_name(bp.display_name), ''), 'Pembeli'),
                'rating_store', r.rating_store,
                'rating_duration', r.rating_duration,
                'rating_taste', r.rating_taste,
                'rating_overall', r.rating_overall::double precision,
                'comment', r.comment,
                'created_at', r.created_at
            )
            order by r.created_at desc
        ),
        '[]'::jsonb
    )
      into v_recent_ratings
      from (
          select *
            from public.order_ratings
           where stall_id = p_stall_id
           order by created_at desc
           limit 8
      ) r
      left join public.profiles bp on bp.id = r.buyer_id;

    return jsonb_build_object(
        'stall', v_stall,
        'products', v_products,
        'recent_ratings', v_recent_ratings
    );
end;
$function$;
