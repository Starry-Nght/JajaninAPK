-- ============================================================================
-- Migration: 202612010003_v3_realtime_inventory_and_preorder.sql
-- Purpose:
--   1. Unified Real-Time Inventory Management on existing schema (single source of truth):
--      available_stock = total_stock - reserved_stock - sold_stock
--   2. Webhook idempotency log (payment_webhook_events) + atomic row-locked
--      finalize/expire/reverse payment RPCs with consistent refund stock policy.
--   3. Complete Pre-Order (PO) metadata (po_start_date, po_end_date, quota,
--      paid_qty, reserved_qty, remaining capped by shared physical stock).
--   4. Real-time DB-backed inventory RPCs for Seller Dashboard and Buyer Catalog
--      (get_seller_inventory_summary, get_catalog_inventory_summary).
--   5. Allow sellers to edit metadata of sold-out (stock = 0) items without
--      forcing fake stock, while keeping automatic HABIS behavior intact.
-- ============================================================================

-- 1. Additive Pre-Order window columns on menu_items
ALTER TABLE public.menu_items
    ADD COLUMN IF NOT EXISTS po_start_date date,
    ADD COLUMN IF NOT EXISTS po_end_date date;

-- 2. Webhook idempotency ledger (service_role only, RLS enabled)
CREATE TABLE IF NOT EXISTS public.payment_webhook_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    idempotency_key text NOT NULL UNIQUE,
    gateway_order_id text NOT NULL,
    gateway_transaction_id text,
    event_status text NOT NULL,
    order_id uuid REFERENCES public.orders(id) ON DELETE SET NULL,
    result jsonb,
    created_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE public.payment_webhook_events ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.payment_webhook_events FROM PUBLIC, anon, authenticated;
GRANT ALL ON TABLE public.payment_webhook_events TO service_role;

-- 3. Performance indexes for real-time inventory aggregation & webhook lookups
CREATE INDEX IF NOT EXISTS idx_orders_inventory_agg
    ON public.orders (status, payment_status, stock_deducted)
    WHERE status <> 'cancelled';

CREATE INDEX IF NOT EXISTS idx_order_items_menu_order
    ON public.order_items (menu_item_id, order_id)
    WHERE menu_item_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_payment_webhook_events_order
    ON public.payment_webhook_events (gateway_order_id, created_at DESC);

-- 4. Update guard_menu_mutation():
--    - Keep strict 1..100 check on INSERT and when changing stock
--    - Allow editing non-stock fields (or disabling) when stock is already 0 (auto-HABIS state)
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

        if TG_OP = 'INSERT' then
            if new.stock is null or new.stock < 1 or new.stock > 100 then
                raise exception 'Stok wajib diisi antara 1 sampai 100 sebelum menjual produk.';
            end if;
        elsif TG_OP = 'UPDATE' then
            if new.stock is distinct from old.stock then
                if new.stock is null or new.stock < 0 or new.stock > 100 then
                    raise exception 'Stok wajib diisi antara 0 sampai 100.';
                end if;
            elsif new.is_available = true and old.is_available = false then
                if new.stock is null or new.stock < 1 or new.stock > 100 then
                    raise exception 'Stok wajib diisi antara 1 sampai 100 sebelum mengaktifkan produk.';
                end if;
            end if;
        end if;
    end if;

    return new;
end;
$function$;

-- 5. Upgrade place_order_v3():
--    - Enforces po_start_date / po_end_date window when configured
--    - Enforces shared physical stock pool (Same-Day + PO) under deterministic row lock
--    - Enforces PO daily quota excluding expired unpaid QRIS reservations
--    - Reserves stock atomically (menu_items.stock = stock - qty, orders.stock_deducted = true)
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
    prod_stall_id uuid;
    prod_schedule text;
    prod_po_dates text;
    prod_cutoff_hour smallint;
    prod_daily_quota integer;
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
    v_any_stock_deducted boolean := false;
    stall_order_num integer;
    new_pickup_code text;
    v_convo_id uuid;
    v_items_summary text := '';
    v_total_qty integer := 0;
    v_first_title text := '';
    v_first_img text := '';
    v_sched_text text := '';
    v_order_card_json text;
    v_auto_msg text;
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

    -- Pass 0: Validate JSON shape and lock all distinct menu_item_id rows deterministically FIRST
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

    -- Pass 1: Validate every cart line against locked menu_items rows and accumulate bigint total
    for it in select * from jsonb_array_elements(p_items) loop
        pid := (it ->> 'menu_item_id')::uuid;
        qty := (it ->> 'quantity')::integer;
        v_variant := left(trim(coalesce(it ->> 'variant_label', '')), 120);

        select mi.stall_id, mi.name, mi.price_idr, mi.is_available, mi.stock,
               mi.order_schedule, coalesce(mi.po_dates, ''),
               mi.po_cutoff_hour, mi.po_daily_quota, mi.po_require_qris, mi.po_allow_weekend,
               mi.po_start_date, mi.po_end_date,
               coalesce(mi.variant_sections, '[]'::jsonb)
          into prod_stall_id, prod_name, prod_price, prod_available, prod_stock,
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

    -- Pass 2: Validate aggregated qty against BOTH shared physical stock AND PO daily quota
    for agg_row in
        select (el ->> 'menu_item_id')::uuid as menu_item_id,
               sum((el ->> 'quantity')::integer)::integer as total_qty
          from jsonb_array_elements(p_items) as el
         group by (el ->> 'menu_item_id')::uuid
         order by (el ->> 'menu_item_id')::uuid
    loop
        select mi.name, mi.stock, mi.po_daily_quota
          into prod_name, prod_stock, prod_daily_quota
          from public.menu_items mi
         where mi.id = agg_row.menu_item_id;

        if v_mode = 'pre_order' and prod_daily_quota is not null then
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
                   and o.payment_expires_at is not null
                   and o.payment_expires_at <= now()
               );
            if (v_used_quota + agg_row.total_qty) > prod_daily_quota then
                if v_used_quota >= prod_daily_quota then
                    raise exception 'Kuota PO % pada tanggal % sudah habis.', prod_name, v_pickup_date::text;
                else
                    raise exception 'Kuota PO % pada tanggal % tidak cukup (tersisa % porsi).',
                        prod_name, v_pickup_date::text, greatest(0, prod_daily_quota - v_used_quota);
                end if;
            end if;
        end if;

        if prod_stock is not null then
            if prod_stock <= 0 then
                raise exception 'Stok % sudah habis (0).', prod_name;
            end if;
            if prod_stock < agg_row.total_qty then
                raise exception 'Stok % tidak mencukupi (tersisa %).', prod_name, prod_stock;
            end if;
            v_any_stock_deducted := true;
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

    -- Prevent accidental double-tap duplicate orders within 5 seconds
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
        v_expires_at := now() + interval '15 minutes';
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
        payment_expires_at, stock_deducted
    )
    values (
        v_order_id, uid, v_stall_id, 'pending', total::integer, method, 'unpaid',
        new_pickup_code, v_mode, v_pickup_date, v_session,
        v_expires_at, v_any_stock_deducted
    );

    perform set_config('app.place_order_rpc', '', true);

    -- Pass 3: Atomically reserve/deduct aggregated stock once per distinct menu_item_id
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

    perform set_config('app.internal_stock_op', '', true);

    -- Pass 4: Insert individual order_items rows from still-locked menu_items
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

            insert into public.conversations (order_id, buyer_id, seller_id, conversation_type, updated_at, last_message_at)
            values (v_order_id, uid, v_stall_owner, 'order', v_chat_ts + interval '1 millisecond', v_chat_ts + interval '1 millisecond')
            on conflict (buyer_id, seller_id) where merged_into is null
            do update set
                order_id = excluded.order_id,
                conversation_type = 'order',
                updated_at = v_chat_ts + interval '1 millisecond',
                last_message_at = v_chat_ts + interval '1 millisecond'
            returning id into v_convo_id;

            select coalesce(string_agg(oi.quantity::text || '× ' || oi.item_name, ', '), ''),
                   coalesce(sum(oi.quantity), 0)::integer
              into v_items_summary, v_total_qty
              from public.order_items oi
             where oi.order_id = v_order_id;

            select oi.item_name, coalesce(m.image_url, '')
              into v_first_title, v_first_img
              from public.order_items oi
              left join public.menu_items m on m.id = oi.menu_item_id
             where oi.order_id = v_order_id
             order by oi.id asc
             limit 1;

            if v_mode = 'pre_order' then
                v_sched_text := 'Pre-Order ' || v_pickup_date::text || ' · ' || v_session;
            else
                v_sched_text := 'Ambil Hari Ini · ' || v_session;
            end if;

            v_order_card_json := jsonb_build_object(
                'order_id', v_order_id::text,
                'pickup_code', new_pickup_code,
                'title', left(coalesce(nullif(v_first_title, ''), 'Pesanan #' || new_pickup_code), 140),
                'items_summary', left(coalesce(v_items_summary, ''), 400),
                'item_count', greatest(v_total_qty, 1),
                'total_idr', total::integer,
                'status', 'pending',
                'schedule', left(v_sched_text, 100),
                'order_time', to_char(wib_now, 'DD-MM-YYYY HH24:MI'),
                'image_url', left(coalesce(v_first_img, ''), 500)
            )::text;

            insert into public.chat_messages (conversation_id, sender_id, body, message_type, is_read, created_at)
            values (v_convo_id, uid, v_order_card_json, 'order_card', false, v_chat_ts);

            v_auto_msg := 'Terima kasih atas pembelian Anda di ' || v_stall_name
                || '. Nomor pesanan: #' || new_pickup_code
                || ' (' || left(coalesce(v_items_summary, 'Pesanan warung'), 180) || '). '
                || case when method = 'qris'
                    then 'Silakan selesaikan pembayaran melalui Midtrans agar pesanan segera kami siapkan sesuai jadwal (' || v_sched_text || ').'
                    else 'Kami akan menyiapkan pesanan Anda sesegera mungkin sesuai jadwal (' || v_sched_text || '). Silakan periksa kembali informasi pengambilan pesanan.'
                   end;

            insert into public.chat_messages (conversation_id, sender_id, body, message_type, is_read, created_at)
            values (v_convo_id, v_stall_owner, left(v_auto_msg, 500), 'auto_reply', false, v_chat_ts + interval '1 millisecond');
        exception when others then
            raise warning 'auto_chat on place_order_v3 failed for order %: %', v_order_id, sqlerrm;
        end;
    end if;

    return jsonb_build_object(
        'id', v_order_id,
        'pickup_code', new_pickup_code,
        'total_idr', total::integer,
        'payment_method', method,
        'payment_status', 'unpaid',
        'status', 'pending',
        'order_mode', v_mode,
        'pickup_date', v_pickup_date::text,
        'pickup_session', v_session,
        'payment_expires_at', v_expires_at,
        'stock_deducted', v_any_stock_deducted
    );
end;
$function$;

-- 6. Upgrade finalize_gateway_payment() with payment_webhook_events idempotency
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
    v_can_fulfill boolean := true;
    v_unfulfillable_reason text := '';
    v_used_quota integer := 0;
    v_fee integer := 0;
    v_net integer := 0;
    v_ref text;
    v_now timestamptz := now();
    v_wib_date date := (now() at time zone 'Asia/Jakarta')::date;
    v_safe_raw jsonb := case when p_raw_notification is not null then p_raw_notification - 'signature_key' else null end;
    v_final_status text;
    v_ledger_status text := 'available';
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

    -- Idempotency check: repeated webhook or already settled transaction never deducts stock again
    if (v_ord.payment_status = 'paid' and v_tx.status = 'paid')
       or exists (select 1 from public.payment_webhook_events e where e.idempotency_key = v_idem_key) then
        return jsonb_build_object(
            'ok', true,
            'already_paid', true,
            'idempotent', true,
            'order_id', v_ord.id,
            'payment_status', v_ord.payment_status
        );
    end if;

    perform set_config('app.gateway_webhook', 'on', true);

    v_did_deduct := coalesce(v_ord.stock_deducted, false);

    if v_ord.status = 'cancelled' then
        if v_ord.pickup_date is not null and v_ord.pickup_date < v_wib_date then
            v_can_fulfill := false;
            v_unfulfillable_reason := 'tanggal pengambilan sudah lewat';
        elsif exists (select 1 from public.order_items oi where oi.order_id = v_ord.id and oi.menu_item_id is null) then
            v_can_fulfill := false;
            v_unfulfillable_reason := 'menu sudah dihapus';
        end if;
    end if;

    if v_can_fulfill and not v_did_deduct then
        for v_item in
            select agg.menu_item_id, agg.total_qty as quantity, mi.name, mi.stock, mi.is_available, mi.po_daily_quota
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
            if v_ord.status = 'cancelled' and not v_item.is_available then
                v_can_fulfill := false;
                v_unfulfillable_reason := v_item.name || ' tidak tersedia';
                exit;
            end if;
            if v_item.stock is not null and v_item.stock < v_item.quantity then
                v_can_fulfill := false;
                v_unfulfillable_reason := 'stok ' || v_item.name || ' tersisa ' || v_item.stock;
                exit;
            end if;
            if v_ord.status = 'cancelled' and v_ord.order_mode = 'pre_order' and v_item.po_daily_quota is not null then
                perform pg_advisory_xact_lock(hashtext('po_quota:' || v_item.menu_item_id::text || ':' || v_ord.pickup_date::text)::bigint);
                select coalesce(sum(oi.quantity), 0)::integer
                  into v_used_quota
                  from public.order_items oi
                  join public.orders o on o.id = oi.order_id
                 where oi.menu_item_id = v_item.menu_item_id
                   and o.order_mode = 'pre_order'
                   and o.pickup_date = v_ord.pickup_date
                   and o.status <> 'cancelled';
                if (v_used_quota + v_item.quantity) > v_item.po_daily_quota then
                    v_can_fulfill := false;
                    v_unfulfillable_reason := 'kuota PO ' || v_item.name || ' sudah penuh';
                    exit;
                end if;
            end if;
        end loop;

        if v_can_fulfill then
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

    v_fee := coalesce(v_tx.fee_idr, least(1000, v_ord.total_idr));
    v_net := greatest(0, v_ord.total_idr - v_fee);
    v_ref := 'Midtrans ' || upper(coalesce(v_tx.environment, 'sandbox')) || ' #' || coalesce(nullif(trim(p_gateway_tx_id), ''), p_gateway_order_id);

    if v_ord.status = 'cancelled' and not v_can_fulfill then
        v_final_status := 'cancelled';
        v_ledger_status := 'reversed';
        v_ref := left('LATE SETTLEMENT (perlu refund: ' || v_unfulfillable_reason || ') · ' || v_ref, 220);
    elsif v_ord.status = 'cancelled' then
        v_final_status := 'pending';
    else
        v_final_status := v_ord.status;
    end if;

    update public.orders
       set payment_status = 'paid',
           status = v_final_status,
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

        if v_final_status <> 'cancelled' then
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
        'late_settlement_refund_required', (v_final_status = 'cancelled'),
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

-- 7. Upgrade expire_gateway_payment() with idempotency tracking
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
    v_norm_status text := case lower(coalesce(p_gateway_status, 'expired'))
        when 'cancel' then 'cancelled'
        when 'cancelled' then 'cancelled'
        when 'deny' then 'failed'
        when 'failure' then 'failed'
        else 'expired'
    end;
    v_now timestamptz := now();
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
        return jsonb_build_object('ok', true, 'idempotent', true, 'order_id', v_ord.id, 'status', v_tx.status);
    end if;

    perform set_config('app.gateway_webhook', 'on', true);

    update public.payment_transactions
       set status = v_norm_status,
           raw_notification = coalesce(v_safe_raw, raw_notification),
           updated_at = v_now
     where id = v_tx.id;

    if v_ord.status = 'pending' then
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

-- 8. Upgrade reverse_gateway_payment() with consistent refund stock restoration policy + idempotency
--    Policy:
--      - Full refund / chargeback while order is still pending/confirmed (not yet prepared/completed):
--        cancel order, restore reserved/sold stock atomically, set stock_deducted = false, reverse seller_ledger.
--      - Partial refund/chargeback or order already preparing/ready/completed (food prepared/handed over):
--        do NOT re-add already-prepared stock; record audit note and reverse seller_ledger on full reversal.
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
    v_safe_raw jsonb := case when p_raw_notification is not null then p_raw_notification - 'signature_key' else null end;
    v_norm_status text := lower(coalesce(nullif(trim(p_gateway_status), ''), 'refund'));
    v_is_full_reversal boolean := v_norm_status in ('refund', 'chargeback');
    v_idem_key text := 'reverse:' || trim(coalesce(p_gateway_order_id, '')) || ':' || v_norm_status;
    v_reason text := left('Midtrans ' || upper(v_norm_status), 120);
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
        if coalesce(v_ord.stock_deducted, false) then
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

REVOKE ALL ON FUNCTION public.reverse_gateway_payment(text, text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reverse_gateway_payment(text, text, jsonb) TO service_role;

-- 9. Upgrade po_slot_availability() to combine PO daily quota + shared physical stock + PO start/end window + paid/reserved breakdown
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
    v_quota_rem integer;
    v_remaining integer;
    v_cutoff timestamp;
    v_closed boolean;
    v_reason text;
    v_result jsonb := '{}'::jsonb;
begin
    if auth.uid() is null then
        raise exception 'Masuk dulu untuk melihat ketersediaan PO.';
    end if;

    select id, order_schedule, stock, is_available,
           coalesce(po_dates, '') as po_dates,
           po_cutoff_hour, po_daily_quota, po_require_qris, po_allow_weekend,
           po_start_date, po_end_date, pickup_sessions
      into mi
      from public.menu_items
     where id = p_menu_item_id;

    if not found then
        return jsonb_build_object('dates', '{}'::jsonb);
    end if;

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
            elsif mi.stock is not null and mi.stock <= 0 then
                v_closed := true;
                v_reason := 'Stok habis';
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
                   and o.payment_expires_at is not null
                   and o.payment_expires_at <= now()
               );

            if mi.po_daily_quota is not null then
                v_quota_rem := greatest(0, mi.po_daily_quota - v_used);
            else
                v_quota_rem := null;
            end if;

            -- Effective remaining PO capacity is bounded by BOTH PO daily quota AND shared physical stock
            v_remaining := case
                when mi.stock is null then v_quota_rem
                when v_quota_rem is null then greatest(0, mi.stock)
                else least(v_quota_rem, greatest(0, mi.stock))
            end;

            if v_remaining is not null and v_remaining <= 0 and not v_closed then
                v_closed := true;
                v_reason := case
                    when v_quota_rem is not null and v_quota_rem <= 0 then 'Kuota PO habis'
                    else 'Stok habis'
                end;
            end if;

            v_result := v_result || jsonb_build_object(
                v_d::text,
                jsonb_build_object(
                    'used', v_used,
                    'paid_qty', v_paid,
                    'reserved_qty', v_reserved,
                    'quota', mi.po_daily_quota,
                    'remaining', v_remaining,
                    'closed', v_closed,
                    'close_reason', v_reason
                )
            );
        end loop;
    end if;

    return jsonb_build_object(
        'stock', mi.stock,
        'cutoff_hour', mi.po_cutoff_hour,
        'daily_quota', mi.po_daily_quota,
        'require_qris', mi.po_require_qris,
        'allow_weekend', mi.po_allow_weekend,
        'po_start_date', mi.po_start_date,
        'po_end_date', mi.po_end_date,
        'pickup_sessions', mi.pickup_sessions,
        'dates', v_result
    );
end;
$function$;

-- 10. Real-Time Seller Inventory Summary RPC (DB single source of truth)
--     Formula invariant: available_stock = total_stock - reserved_stock - sold_stock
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
        select mi.*
          from public.menu_items mi
          join public.stalls s on s.id = mi.stall_id
         where s.owner_id = uid
    ),
    order_agg as (
        select
            oi.menu_item_id,
            coalesce(sum(
                case
                    when o.payment_status <> 'paid'
                     and coalesce(o.stock_deducted, false) = true
                     and not (
                         lower(coalesce(o.payment_method, '')) = 'qris'
                         and o.payment_status in ('unpaid', 'rejected')
                         and o.payment_expires_at is not null
                         and o.payment_expires_at <= now()
                     )
                    then oi.quantity else 0
                end
            ), 0)::integer as reserved_qty,
            coalesce(sum(
                case
                    when o.payment_status = 'paid'
                    then oi.quantity else 0
                end
            ), 0)::integer as sold_qty,
            coalesce(sum(
                case
                    when o.order_mode = 'pre_order'
                     and o.pickup_date >= wib_date
                     and o.payment_status = 'paid'
                    then oi.quantity else 0
                end
            ), 0)::integer as po_paid_upcoming,
            coalesce(sum(
                case
                    when o.order_mode = 'pre_order'
                     and o.pickup_date >= wib_date
                     and o.payment_status <> 'paid'
                     and not (
                         lower(coalesce(o.payment_method, '')) = 'qris'
                         and o.payment_status in ('unpaid', 'rejected')
                         and o.payment_expires_at is not null
                         and o.payment_expires_at <= now()
                     )
                    then oi.quantity else 0
                end
            ), 0)::integer as po_reserved_upcoming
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
            next_slot.used_on_date
        from my_items mi
        left join lateral (
            select
                slot_eval.d,
                slot_eval.used_on_date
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
                               and o2.payment_expires_at is not null
                               and o2.payment_expires_at <= now()
                           )
                    ), 0) as used_on_date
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
            order by (mi.po_daily_quota is not null and slot_eval.used_on_date >= mi.po_daily_quota) asc,
                     slot_eval.d asc
            limit 1
        ) next_slot on mi.order_schedule in ('next_day', 'both')
    )
    select
        mi.id as menu_item_id,
        (greatest(0, coalesce(mi.stock, 0)) + coalesce(oa.reserved_qty, 0) + coalesce(oa.sold_qty, 0))::integer as total_stock,
        greatest(0, coalesce(mi.stock, 0))::integer as available_stock,
        coalesce(oa.reserved_qty, 0)::integer as reserved_stock,
        coalesce(oa.sold_qty, 0)::integer as sold_stock,
        mi.po_daily_quota as po_quota,
        coalesce(oa.po_paid_upcoming, 0)::integer as po_sold_qty,
        coalesce(oa.po_reserved_upcoming, 0)::integer as po_reserved_qty,
        case
            when mi.order_schedule = 'same_day' then null
            when mi.stock is not null and mi.stock <= 0 then 0
            when mi.po_start_date is not null and wib_date < mi.po_start_date then 0
            when mi.po_end_date is not null and wib_date > mi.po_end_date then 0
            when pn.next_po_date is null and mi.order_schedule = 'next_day' then 0
            when mi.po_daily_quota is not null then
                least(
                    greatest(0, mi.po_daily_quota - coalesce(pn.used_on_date, 0)),
                    case when mi.stock is null then mi.po_daily_quota else greatest(0, mi.stock) end
                )
            when mi.stock is not null then greatest(0, mi.stock)
            else null
        end::integer as po_remaining,
        pn.next_po_date as po_next_date,
        mi.po_start_date,
        mi.po_end_date,
        case
            when not mi.is_available then 'NONAKTIF'
            when mi.stock is not null and mi.stock <= 0 then 'HABIS'
            when mi.order_schedule = 'next_day' and (
                (mi.po_start_date is not null and wib_date < mi.po_start_date)
                or (mi.po_end_date is not null and wib_date > mi.po_end_date)
                or pn.next_po_date is null
                or (mi.po_daily_quota is not null and coalesce(pn.used_on_date, 0) >= mi.po_daily_quota)
            ) then 'KUOTA_PO_HABIS'
            when mi.order_schedule = 'next_day' then 'PO'
            else 'TERSEDIA'
        end::text as inventory_status
    from my_items mi
    left join order_agg oa on oa.menu_item_id = mi.id
    left join po_next pn on pn.menu_item_id = mi.id;
end;
$function$;

REVOKE ALL ON FUNCTION public.get_seller_inventory_summary() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_seller_inventory_summary() TO authenticated;

-- 11. Public Buyer Catalog Inventory Snapshot RPC (aggregate counts only, zero PII)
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
        select mi.*
          from public.menu_items mi
         where mi.is_available = true
           and mi.name <> ''
           and mi.price_idr > 0
    ),
    order_agg as (
        select
            oi.menu_item_id,
            coalesce(sum(
                case
                    when o.payment_status <> 'paid'
                     and coalesce(o.stock_deducted, false) = true
                     and not (
                         lower(coalesce(o.payment_method, '')) = 'qris'
                         and o.payment_status in ('unpaid', 'rejected')
                         and o.payment_expires_at is not null
                         and o.payment_expires_at <= now()
                     )
                    then oi.quantity else 0
                end
            ), 0)::integer as reserved_qty,
            coalesce(sum(
                case
                    when o.payment_status = 'paid'
                    then oi.quantity else 0
                end
            ), 0)::integer as sold_qty,
            coalesce(sum(
                case
                    when o.order_mode = 'pre_order'
                     and o.pickup_date >= wib_date
                     and o.payment_status = 'paid'
                    then oi.quantity else 0
                end
            ), 0)::integer as po_paid_upcoming,
            coalesce(sum(
                case
                    when o.order_mode = 'pre_order'
                     and o.pickup_date >= wib_date
                     and o.payment_status <> 'paid'
                     and not (
                         lower(coalesce(o.payment_method, '')) = 'qris'
                         and o.payment_status in ('unpaid', 'rejected')
                         and o.payment_expires_at is not null
                         and o.payment_expires_at <= now()
                     )
                    then oi.quantity else 0
                end
            ), 0)::integer as po_reserved_upcoming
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
            next_slot.used_on_date
        from visible_items vi
        left join lateral (
            select
                slot_eval.d,
                slot_eval.used_on_date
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
                               and o2.payment_expires_at is not null
                               and o2.payment_expires_at <= now()
                           )
                    ), 0) as used_on_date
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
            order by (vi.po_daily_quota is not null and slot_eval.used_on_date >= vi.po_daily_quota) asc,
                     slot_eval.d asc
            limit 1
        ) next_slot on vi.order_schedule in ('next_day', 'both')
    )
    select
        vi.id as menu_item_id,
        (greatest(0, coalesce(vi.stock, 0)) + coalesce(oa.reserved_qty, 0) + coalesce(oa.sold_qty, 0))::integer as total_stock,
        greatest(0, coalesce(vi.stock, 0))::integer as available_stock,
        coalesce(oa.reserved_qty, 0)::integer as reserved_stock,
        coalesce(oa.sold_qty, 0)::integer as sold_stock,
        vi.po_daily_quota as po_quota,
        coalesce(oa.po_paid_upcoming, 0)::integer as po_sold_qty,
        coalesce(oa.po_reserved_upcoming, 0)::integer as po_reserved_qty,
        case
            when vi.order_schedule = 'same_day' then null
            when vi.stock is not null and vi.stock <= 0 then 0
            when vi.po_start_date is not null and wib_date < vi.po_start_date then 0
            when vi.po_end_date is not null and wib_date > vi.po_end_date then 0
            when pn.next_po_date is null and vi.order_schedule = 'next_day' then 0
            when vi.po_daily_quota is not null then
                least(
                    greatest(0, vi.po_daily_quota - coalesce(pn.used_on_date, 0)),
                    case when vi.stock is null then vi.po_daily_quota else greatest(0, vi.stock) end
                )
            when vi.stock is not null then greatest(0, vi.stock)
            else null
        end::integer as po_remaining,
        pn.next_po_date as po_next_date,
        vi.po_start_date,
        vi.po_end_date,
        case
            when vi.stock is not null and vi.stock <= 0 then 'HABIS'
            when vi.order_schedule = 'next_day' and (
                (vi.po_start_date is not null and wib_date < vi.po_start_date)
                or (vi.po_end_date is not null and wib_date > vi.po_end_date)
                or pn.next_po_date is null
                or (vi.po_daily_quota is not null and coalesce(pn.used_on_date, 0) >= vi.po_daily_quota)
            ) then 'KUOTA_PO_HABIS'
            when vi.order_schedule = 'next_day' then 'PO'
            else 'TERSEDIA'
        end::text as inventory_status
    from visible_items vi
    left join order_agg oa on oa.menu_item_id = vi.id
    left join po_next pn on pn.menu_item_id = vi.id;
end;
$function$;

REVOKE ALL ON FUNCTION public.get_catalog_inventory_summary() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_catalog_inventory_summary() TO anon, authenticated;
