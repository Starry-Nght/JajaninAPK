-- ============================================================================
-- Migration: 202612050001_v3_payment_expiry_5_minutes.sql
-- Purpose:
--   1. Add configurable `public.get_payment_expiry_minutes()` (default: 5 min,
--      range 1..1440 via `edge_config('payment_expiry_minutes')`).
--   2. Set `expires_at` and `payment_expires_at` to `now() + 5 minutes` for
--      Midtrans (`qris`) orders in both `place_order_v3()` and
--      `guard_order_mutation()` (`INSERT`), while keeping `cash` orders on
--      `get_order_expiry_hours()` (default 24h) and `payment_expires_at = null`.
-- ============================================================================

CREATE OR REPLACE FUNCTION public.get_payment_expiry_minutes()
RETURNS integer
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    v_raw text;
    v_mins integer;
begin
    v_raw := public.edge_config('payment_expiry_minutes');
    if v_raw ~ '^[0-9]+$' then
        v_mins := v_raw::integer;
        if v_mins >= 1 and v_mins <= 1440 then
            return v_mins;
        end if;
    end if;
    return 5;
exception when others then
    return 5;
end;
$function$;

REVOKE ALL ON FUNCTION public.get_payment_expiry_minutes() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_payment_expiry_minutes() TO authenticated, service_role;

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
    v_pay_expires_at timestamptz := null;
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
                   o.payment_status in ('unpaid', 'rejected')
                   and coalesce(o.expires_at, o.payment_expires_at) is not null
                   and coalesce(o.expires_at, o.payment_expires_at) <= now()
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
        expires_at, payment_expires_at, stock_deducted
    )
    values (
        v_order_id, uid, v_stall_id, 'pending', total::integer, method, 'unpaid',
        new_pickup_code, v_mode, v_pickup_date, v_session,
        v_expires_at, v_pay_expires_at, v_any_stock_deducted
    );

    perform set_config('app.place_order_rpc', '', true);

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

    -- Attach order card to conversation WITHOUT sending a premature "thank you for your purchase"
    -- message while the order is still unpaid; thank-you message is sent only upon paid confirmation.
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
        'expires_at', v_expires_at,
        'payment_expires_at', v_pay_expires_at,
        'stock_deducted', v_any_stock_deducted
    );
end;
$function$;
