-- Jajanin v3.1: Comprehensive QA, Security & Business-Logic Hardening Migration
-- Additive and idempotent (CREATE OR REPLACE / DROP POLICY IF EXISTS / REVOKE / GRANT).
-- Does not alter existing table/column/RPC contracts.

-- ============================================================================
-- 1. Fix Vault helper public.edge_config(): read decrypted_secret (not encrypted secret)
-- ============================================================================
CREATE OR REPLACE FUNCTION public.edge_config(p_key text)
RETURNS text
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    v text;
begin
    select trim(both from decrypted_secret)
      into v
      from vault.decrypted_secrets
     where name = p_key
     order by created_at desc
     limit 1;
    return coalesce(v, '');
end;
$function$;

REVOKE EXECUTE ON FUNCTION public.edge_config(text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.edge_config(text) TO service_role;

-- ============================================================================
-- 2. Helper: SECURITY DEFINER suspension lookup (avoids profiles RLS recursion/empty-subquery)
-- ============================================================================
CREATE OR REPLACE FUNCTION public.is_user_suspended(p_user_id uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path TO ''
AS $function$
    select exists (
        select 1
          from public.profiles p
         where p.id = p_user_id
           and p.account_status = 'suspended'
    );
$function$;

REVOKE ALL ON FUNCTION public.is_user_suspended(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.is_user_suspended(uuid) TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.try_parse_iso_date(p_raw text)
RETURNS date
LANGUAGE plpgsql
IMMUTABLE
SET search_path TO ''
AS $function$
declare
    v_clean text := trim(coalesce(p_raw, ''));
begin
    if v_clean !~ '^\d{4}-\d{2}-\d{2}$' then
        return null;
    end if;
    return v_clean::date;
exception when others then
    return null;
end;
$function$;

-- ============================================================================
-- 3. Lock down direct table privileges & RLS policies (Orders, Order Items,
--    Payment Transactions raw_notification, Order Ratings, Seller Reports,
--    Profiles, Stalls, Menu Items, Storage, Internal Tables)
-- ============================================================================

-- 3a. Orders & Order Items: all creations go through place_order_v3; never hard-deleted by clients
DROP POLICY IF EXISTS "Orders insert policy" ON public.orders;
DROP POLICY IF EXISTS "Orders delete policy" ON public.orders;
DROP POLICY IF EXISTS "Order items insert policy" ON public.order_items;
DROP POLICY IF EXISTS "Order items delete policy" ON public.order_items;

REVOKE INSERT, DELETE ON public.orders FROM anon, authenticated;
REVOKE UPDATE (payment_proof_url) ON public.orders FROM anon, authenticated;
REVOKE INSERT, UPDATE, DELETE ON public.order_items FROM anon, authenticated;
REVOKE ALL ON public.orders, public.order_items FROM anon;

-- 3b. Payment Transactions: hide raw_notification (which may contain gateway secrets/signatures) from clients
REVOKE SELECT ON public.payment_transactions FROM anon, authenticated;
GRANT SELECT (
    id, order_id, provider, environment, gateway_order_id, gateway_transaction_id,
    payment_channel, gross_amount, fee_idr, net_seller_amount, status,
    qr_url, qr_string, redirect_url, expires_at, paid_at, created_at, updated_at
) ON public.payment_transactions TO authenticated;

-- 3c. Order Ratings & Seller Reports: writes ONLY through SECURITY DEFINER RPCs
DROP POLICY IF EXISTS "Order ratings insert own" ON public.order_ratings;
DROP POLICY IF EXISTS "Order ratings update own" ON public.order_ratings;
REVOKE INSERT, UPDATE, DELETE ON public.order_ratings FROM anon, authenticated;
REVOKE ALL ON public.order_ratings FROM anon;
GRANT SELECT ON public.order_ratings TO authenticated;

DROP POLICY IF EXISTS "Seller reports insert own" ON public.seller_reports;
REVOKE INSERT, DELETE ON public.seller_reports FROM anon, authenticated;
REVOKE ALL ON public.seller_reports FROM anon;

-- 3d. Profiles: no direct client INSERT/DELETE; scope seller SELECT to own profile + own stall's buyers
DROP POLICY IF EXISTS "Profiles insert policy" ON public.profiles;
REVOKE INSERT, DELETE ON public.profiles FROM anon, authenticated;
REVOKE ALL ON public.profiles FROM anon;

DROP POLICY IF EXISTS "Profiles select policy" ON public.profiles;
CREATE POLICY "Profiles select policy"
    ON public.profiles
    FOR SELECT
    TO authenticated
    USING (
        id = (SELECT auth.uid())
        OR (SELECT public.is_developer())
        OR EXISTS (
            SELECT 1
              FROM public.orders o
              JOIN public.stalls s ON s.id = o.stall_id
             WHERE o.user_id = profiles.id
               AND s.owner_id = (SELECT auth.uid())
        )
    );

-- 3e. Stalls: require verified non-suspended seller for INSERT/UPDATE; developer-only DELETE;
--     hide suspended sellers via SECURITY DEFINER is_user_suspended()
DROP POLICY IF EXISTS "Stalls select policy" ON public.stalls;
CREATE POLICY "Stalls select policy"
    ON public.stalls
    FOR SELECT
    TO anon, authenticated
    USING (
        owner_id = (SELECT auth.uid())
        OR (SELECT public.is_developer())
        OR NOT public.is_user_suspended(owner_id)
    );

DROP POLICY IF EXISTS "Stalls insert policy" ON public.stalls;
CREATE POLICY "Stalls insert policy"
    ON public.stalls
    FOR INSERT
    TO authenticated
    WITH CHECK (
        owner_id = (SELECT auth.uid())
        AND (SELECT public.is_seller())
        AND NOT (SELECT public.i_am_suspended())
    );

DROP POLICY IF EXISTS "Stalls update policy" ON public.stalls;
CREATE POLICY "Stalls update policy"
    ON public.stalls
    FOR UPDATE
    TO authenticated
    USING (
        (owner_id = (SELECT auth.uid()) AND (SELECT public.is_seller()) AND NOT (SELECT public.i_am_suspended()))
        OR (SELECT public.is_developer())
    )
    WITH CHECK (
        (owner_id = (SELECT auth.uid()) AND (SELECT public.is_seller()) AND NOT (SELECT public.i_am_suspended()))
        OR (SELECT public.is_developer())
    );

DROP POLICY IF EXISTS "Stalls delete policy" ON public.stalls;
CREATE POLICY "Stalls delete policy"
    ON public.stalls
    FOR DELETE
    TO authenticated
    USING ((SELECT public.is_developer()));

-- 3f. Menu Items: hide suspended sellers' products from buyers/anon; require verified seller for writes
DROP POLICY IF EXISTS "Menu items select policy" ON public.menu_items;
CREATE POLICY "Menu items select policy"
    ON public.menu_items
    FOR SELECT
    TO anon, authenticated
    USING (
        (SELECT public.is_developer())
        OR EXISTS (
            SELECT 1
              FROM public.stalls s
             WHERE s.id = menu_items.stall_id
               AND (
                   s.owner_id = (SELECT auth.uid())
                   OR (menu_items.is_available AND NOT public.is_user_suspended(s.owner_id))
               )
        )
    );

-- 3g. Storage buckets: prevent cross-seller overwrite/delete via legacy is_admin()
DROP POLICY IF EXISTS "Sellers manage product images" ON storage.objects;
CREATE POLICY "Sellers manage product images"
    ON storage.objects
    FOR ALL
    TO authenticated
    USING (
        bucket_id = 'product-images'
        AND (owner = (SELECT auth.uid()) OR (SELECT public.is_developer()))
    )
    WITH CHECK (
        bucket_id = 'product-images'
        AND (owner = (SELECT auth.uid()) OR (SELECT public.is_developer()))
    );

DROP POLICY IF EXISTS "Sellers manage qris" ON storage.objects;
CREATE POLICY "Sellers manage qris"
    ON storage.objects
    FOR ALL
    TO authenticated
    USING (
        bucket_id = 'qris'
        AND (owner = (SELECT auth.uid()) OR (SELECT public.is_developer()))
    )
    WITH CHECK (
        bucket_id = 'qris'
        AND (owner = (SELECT auth.uid()) OR (SELECT public.is_developer()))
    );

-- 3h. Revoke excessive table-level grants on internal / RPC-only tables (guarded by table existence)
DO $$
BEGIN
    IF to_regclass('public.seller_email_otps') IS NOT NULL THEN
        EXECUTE 'REVOKE ALL ON public.seller_email_otps FROM anon, authenticated';
    END IF;
    IF to_regclass('public.push_notification_deliveries') IS NOT NULL THEN
        EXECUTE 'REVOKE ALL ON public.push_notification_deliveries FROM anon, authenticated';
    END IF;
    IF to_regclass('public.conversations') IS NOT NULL THEN
        EXECUTE 'REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON public.conversations FROM anon, authenticated';
    END IF;
    IF to_regclass('public.chat_messages') IS NOT NULL THEN
        EXECUTE 'REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON public.chat_messages FROM anon, authenticated';
    END IF;
    IF to_regclass('public.password_reset_audit_logs') IS NOT NULL THEN
        EXECUTE 'REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON public.password_reset_audit_logs FROM anon, authenticated';
    END IF;
    IF to_regclass('public.students') IS NOT NULL THEN
        EXECUTE 'REVOKE ALL ON public.students FROM anon';
    END IF;
    IF to_regclass('public.seller_invites') IS NOT NULL THEN
        EXECUTE 'REVOKE ALL ON public.seller_invites FROM anon';
    END IF;
    IF to_regclass('public.profile_phones') IS NOT NULL THEN
        EXECUTE 'REVOKE ALL ON public.profile_phones FROM anon';
    END IF;
    IF to_regclass('public.admin_devices') IS NOT NULL THEN
        EXECUTE 'REVOKE ALL ON public.admin_devices FROM anon';
    END IF;
    IF to_regclass('public.developer_warnings') IS NOT NULL THEN
        EXECUTE 'REVOKE ALL ON public.developer_warnings FROM anon';
    END IF;
    IF to_regclass('public.developer_announcements') IS NOT NULL THEN
        EXECUTE 'REVOKE ALL ON public.developer_announcements FROM anon';
    END IF;
END $$;

-- 3i. Lock down SECURITY DEFINER RPC EXECUTE grants from PUBLIC/anon
REVOKE ALL ON FUNCTION public.update_my_avatar(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.update_my_avatar(text) TO authenticated;
REVOKE ALL ON FUNCTION public.submit_order_rating(uuid, integer, integer, integer, text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.submit_order_rating(uuid, integer, integer, integer, text) TO authenticated;
REVOKE ALL ON FUNCTION public.submit_seller_report(uuid, uuid, text, text, text, text, text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.submit_seller_report(uuid, uuid, text, text, text, text, text) TO authenticated;
REVOKE ALL ON FUNCTION public.developer_update_seller_report(uuid, text, text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.developer_update_seller_report(uuid, text, text) TO authenticated;

-- 3j. Ensure variant_sections is always a JSON array
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conname = 'menu_items_variant_sections_is_array'
           AND conrelid = 'public.menu_items'::regclass
    ) THEN
        UPDATE public.menu_items
           SET variant_sections = '[]'::jsonb
         WHERE variant_sections IS NULL
            OR jsonb_typeof(variant_sections) <> 'array';
        ALTER TABLE public.menu_items
            ADD CONSTRAINT menu_items_variant_sections_is_array
            CHECK (jsonb_typeof(variant_sections) = 'array');
    END IF;
END $$;

-- ============================================================================
-- 4. Harden Profile, Stall & Menu Triggers
-- ============================================================================
CREATE OR REPLACE FUNCTION public.protect_profile_role()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
begin
    if public.is_system_or_service_context() then
        return new;
    end if;

    if TG_OP = 'INSERT' then
        new.role := 'buyer';
        new.account_status := 'active';
        new.warning_count := 0;
        new.quota_reset_at := null;
        if to_jsonb(new) ? 'is_seller_verified' then
            new.is_seller_verified := false;
        end if;
        return new;
    end if;

    if new.role is distinct from old.role then
        if old.role = 'buyer' and new.role = 'seller'
            and coalesce(current_setting('app.seller_promote', true), '') = 'on'
            and exists (
                select 1 from public.seller_invites
                 where target_user_id = new.id and status = 'accepted'
            ) then
            null;
        else
            raise exception 'role tidak dapat diubah dari aplikasi';
        end if;
    end if;

    if (new.account_status is distinct from old.account_status
        or new.warning_count is distinct from old.warning_count
        or new.quota_reset_at is distinct from old.quota_reset_at) then
        if not public.is_developer() then
            raise exception 'Hanya developer yang dapat mengubah status atau kuota akun.';
        end if;
    end if;

    if (to_jsonb(new) ->> 'is_seller_verified') is distinct from (to_jsonb(old) ->> 'is_seller_verified')
       and not public.is_developer()
       and coalesce(current_setting('app.seller_promote', true), '') <> 'on' then
        raise exception 'Status verifikasi penjual hanya dikelola oleh sistem.';
    end if;

    return new;
end;
$function$;

DROP TRIGGER IF EXISTS profiles_protect_role ON public.profiles;
CREATE TRIGGER profiles_protect_role
    BEFORE INSERT OR UPDATE ON public.profiles
    FOR EACH ROW EXECUTE FUNCTION public.protect_profile_role();

CREATE OR REPLACE FUNCTION public.guard_stall_mutation()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
begin
    if public.is_system_or_service_context() then
        if TG_OP = 'DELETE' then
            return old;
        end if;
        return new;
    end if;

    if not public.is_developer() and public.i_am_suspended() then
        raise exception 'Akun ditangguhkan. Hubungi developer Jajanin.';
    end if;

    if TG_OP = 'DELETE' then
        if not public.is_developer() then
            raise exception 'Warung tidak dapat dihapus langsung dari aplikasi.';
        end if;
        return old;
    end if;

    if TG_OP = 'INSERT' then
        if not public.is_seller() then
            raise exception 'Aktifkan Mode Penjual terlebih dahulu sebelum membuka warung.';
        end if;
        if coalesce(current_setting('app.stall_verification_sync', true), '') <> 'on' then
            if coalesce(new.completed_orders_count, 0) <> 0
               or coalesce(new.is_verified, false) = true
               or new.verified_at is not null
               or coalesce(new.verification_revoked, false) = true then
                raise exception 'Status verifikasi toko dikelola otomatis oleh server dan tidak dapat diubah manual.';
            end if;
        end if;
        new.completed_orders_count := 0;
        new.is_verified := false;
        new.verified_at := null;
        new.verification_revoked := false;
        new.verification_revoked_by := null;
        new.verification_revoked_at := null;
        new.verification_revoked_reason := null;
    elsif TG_OP = 'UPDATE' then
        if coalesce(current_setting('app.stall_verification_sync', true), '') <> 'on' then
            if new.completed_orders_count is distinct from old.completed_orders_count
               or new.is_verified is distinct from old.is_verified
               or new.verified_at is distinct from old.verified_at
               or new.verification_revoked is distinct from old.verification_revoked
               or new.verification_revoked_by is distinct from old.verification_revoked_by
               or new.verification_revoked_at is distinct from old.verification_revoked_at
               or new.verification_revoked_reason is distinct from old.verification_revoked_reason then
                raise exception 'Status verifikasi toko dikelola otomatis oleh server dan tidak dapat diubah manual.';
            end if;
        end if;

        if public.is_developer() and coalesce(current_setting('app.stall_verification_sync', true), '') <> 'on' then
            if new.id is distinct from old.id
               or new.owner_id is distinct from old.owner_id
               or new.name is distinct from old.name
               or new.description is distinct from old.description
               or new.location is distinct from old.location
               or new.logo_url is distinct from old.logo_url
               or new.banner_url is distinct from old.banner_url
               or new.public_bio is distinct from old.public_bio
               or new.store_category is distinct from old.store_category then
                raise exception 'Developer hanya boleh mengubah visibilitas warung.';
            end if;
            return new;
        end if;

        if not public.is_seller() then
            raise exception 'Hanya penjual terverifikasi yang dapat mengubah profil warung.';
        end if;
    end if;

    new.store_category := left(trim(coalesce(new.store_category, 'Makanan & Minuman')), 60);
    if new.store_category = '' then
        new.store_category := 'Makanan & Minuman';
    end if;
    new.public_bio := left(trim(coalesce(new.public_bio, '')), 500);

    if new.logo_url is not null and trim(new.logo_url) = '' then
        new.logo_url := null;
    end if;
    if new.logo_url is not null and left(trim(new.logo_url), 8) <> 'https://' then
        raise exception 'URL logo toko harus menggunakan https://';
    end if;

    if new.banner_url is not null and trim(new.banner_url) = '' then
        new.banner_url := null;
    end if;
    if new.banner_url is not null and left(trim(new.banner_url), 8) <> 'https://' then
        raise exception 'URL sampul toko harus menggunakan https://';
    end if;

    return new;
end;
$function$;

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

        if TG_OP = 'INSERT' then
            if new.stock is null or new.stock < 1 or new.stock > 100 then
                raise exception 'Stok wajib diisi antara 1 sampai 100 sebelum menjual produk.';
            end if;
        elsif TG_OP = 'UPDATE' then
            if not (
                new.is_available = false
                and old.is_available = true
                and new.stock is not distinct from old.stock
            ) then
                if new.stock is null or new.stock < 1 or new.stock > 100 then
                    raise exception 'Stok wajib diisi antara 1 sampai 100 sebelum menjual produk.';
                end if;
            end if;
        end if;
    end if;

    return new;
end;
$function$;

DROP TRIGGER IF EXISTS menu_items_guard ON public.menu_items;
CREATE TRIGGER menu_items_guard
    BEFORE INSERT OR UPDATE OR DELETE ON public.menu_items
    FOR EACH ROW EXECUTE FUNCTION public.guard_menu_mutation();

CREATE OR REPLACE FUNCTION public.guard_menu_delete()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    n integer := 0;
    wib_date date := (now() at time zone 'Asia/Jakarta')::date;
begin
    if public.is_system_or_service_context() then
        return old;
    end if;

    select count(distinct o.id)
      into n
      from public.order_items oi
      join public.orders o on o.id = oi.order_id
     where oi.menu_item_id = old.id
       and o.status in ('pending', 'confirmed', 'preparing', 'processing', 'ready')
       and (
           (o.order_mode = 'pre_order' and o.pickup_date >= wib_date)
           or o.created_at >= (now() - interval '24 hours')
       );

    if n > 0 then
        raise exception 'Menu "%" masih ada di % pesanan aktif/Pre-Order. Selesaikan atau batalkan pesanan itu dulu.', old.name, n;
    end if;

    return old;
end;
$function$;

CREATE OR REPLACE FUNCTION public.clean_public_stall_bio(p_public_bio text, p_legacy_desc text)
RETURNS text
LANGUAGE plpgsql
IMMUTABLE
SET search_path TO ''
AS $function$
declare
    v_bio text := trim(coalesce(p_public_bio, ''));
    v_desc text := trim(coalesce(p_legacy_desc, ''));
begin
    if v_bio <> '' then
        return v_bio;
    end if;
    if v_desc = '' then
        return '';
    end if;
    v_desc := regexp_replace(v_desc, '\[Telp:[^\]]*\]', '', 'gi');
    v_desc := regexp_replace(v_desc, '(^|\|\s*)Pemilik:\s*[^|]+', '', 'gi');
    v_desc := regexp_replace(v_desc, '(^|\|\s*)HP:\s*[+0-9 -]+', '', 'gi');
    v_desc := trim(both ' |·-' from v_desc);
    return v_desc;
end;
$function$;

-- ============================================================================
-- 5. Harden place_order_v3: lock-first (no TOCTOU), bigint total, seller status check,
--    strict po_dates parsing, 5s double-tap dedup, safe order_card JSON, place_order_rpc guard
-- ============================================================================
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

    -- Pass 0: Validate JSON shape and lock all distinct menu_item_id rows deterministically FIRST (eliminates TOCTOU)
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
               coalesce(mi.variant_sections, '[]'::jsonb)
          into prod_stall_id, prod_name, prod_price, prod_available, prod_stock,
               prod_schedule, prod_po_dates,
               prod_cutoff_hour, prod_daily_quota, prod_require_qris, prod_allow_weekend,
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

    -- Pass 2: Validate aggregated qty against shared stock & PO daily quota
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
               and o.status <> 'cancelled';
            if (v_used_quota + agg_row.total_qty) > prod_daily_quota then
                raise exception 'Kuota PO % pada tanggal % tidak cukup (tersisa % porsi).',
                    prod_name, v_pickup_date::text, greatest(0, prod_daily_quota - v_used_quota);
            end if;
        end if;

        if prod_stock is not null then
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

    -- Pass 3: Atomically deduct aggregated stock once per distinct menu_item_id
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

-- ============================================================================
-- 6. Harden guard_order_mutation():
--    - Block direct INSERT outside place_order_v3
--    - Lock buyer cancel payment_status & payment_proof_url, set payment_reference, cancel pending tx
--    - Enforce strict forward-only seller status state machine, immutable payment_status='paid',
--      require paid before completed, deterministic ORDER BY stock restore
-- ============================================================================
CREATE OR REPLACE FUNCTION public.guard_order_mutation()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    wib_date date := (now() at time zone 'Asia/Jakarta')::date;
    order_seller boolean;
    v_item record;
    v_did_deduct boolean := false;
begin
    if coalesce(current_setting('app.qris_expiry_sweep', true), '') = 'on'
       and TG_OP = 'UPDATE'
       and old.status = 'pending'
       and lower(coalesce(old.payment_method, '')) = 'qris'
       and old.payment_status in ('unpaid', 'rejected')
       and old.payment_expires_at is not null
       and old.payment_expires_at <= now()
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
        if new.payment_method is not null
           and lower(new.payment_method) not in ('cash', 'qris') then
            raise exception 'Metode bayar tidak valid.';
        end if;
        if coalesce(current_setting('app.internal_stock_op', true), '') <> 'on' then
            new.stock_deducted := false;
        end if;
        if lower(coalesce(new.payment_method, '')) = 'qris' then
            new.payment_expires_at := coalesce(new.payment_expires_at, now() + interval '15 minutes');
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
            if old.order_mode = 'pre_order' then
                raise exception 'Pesanan Pre-Order tidak dapat dibatalkan oleh pembeli. Hubungi penjual lewat chat jika ada kendala.';
            end if;
            if old.payment_status in ('waiting_verification', 'paid') then
                raise exception 'Pesanan yang sudah dibayar tidak dapat dibatalkan.';
            end if;
        end if;

        if old.user_id = uid
           and old.order_mode <> 'pre_order'
           and old.status = 'pending'
           and new.status = 'cancelled'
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
           and new.verified_by is not distinct from old.verified_by
           and new.stock_deducted is not distinct from old.stock_deducted then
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
            update public.payment_transactions
               set status = 'cancelled',
                   updated_at = now()
             where order_id = new.id
               and status = 'pending';
            new.payment_reference := 'Dibatalkan oleh pembeli';
            new.stock_deducted := false;
            new.payment_expires_at := null;
            return new;
        end if;

        if new.status is distinct from old.status
            or new.total_idr is distinct from old.total_idr
            or new.payment_method is distinct from old.payment_method
            or new.payment_status is distinct from old.payment_status
            or new.payment_proof_url is distinct from old.payment_proof_url
            or new.user_id is distinct from old.user_id
            or new.stall_id is distinct from old.stall_id
            or new.pickup_code is distinct from old.pickup_code
            or new.payment_reference is distinct from old.payment_reference
            or new.paid_at is distinct from old.paid_at
            or new.verified_by is distinct from old.verified_by
            or new.stock_deducted is distinct from old.stock_deducted
            or new.payment_expires_at is distinct from old.payment_expires_at then
            raise exception 'Pembayaran Midtrans diverifikasi otomatis oleh sistem.';
        end if;
        return new;
    end if;

    -- SELLER MUTATIONS: lock immutable columns
    if new.user_id is distinct from old.user_id
       or new.stall_id is distinct from old.stall_id
       or new.total_idr is distinct from old.total_idr
       or new.payment_method is distinct from old.payment_method
       or new.pickup_code is distinct from old.pickup_code
       or new.order_mode is distinct from old.order_mode
       or new.pickup_date is distinct from old.pickup_date
       or new.pickup_session is distinct from old.pickup_session
       or new.stock_deducted is distinct from old.stock_deducted
       or new.paid_at is distinct from old.paid_at
       or new.verified_by is distinct from old.verified_by
       or new.payment_proof_url is distinct from old.payment_proof_url then
        raise exception 'Kolom inti pesanan tidak dapat diubah.';
    end if;

    -- Payment status immutability & transition guard
    if old.payment_status = 'paid' and new.payment_status is distinct from 'paid' then
        raise exception 'Status pembayaran lunas tidak dapat diturunkan.';
    end if;
    if old.payment_status = 'paid'
       and lower(coalesce(old.payment_method, '')) = 'qris'
       and new.payment_reference is distinct from old.payment_reference then
        raise exception 'Referensi pembayaran Midtrans tidak dapat diubah.';
    end if;
    if new.payment_status is distinct from old.payment_status
       and new.payment_status <> 'paid' then
        raise exception 'Perubahan status pembayaran ini tidak diizinkan.';
    end if;

    if new.status = 'cancelled' and old.status is distinct from 'cancelled' then
        if old.payment_status = 'paid' then
            raise exception 'Pesanan yang sudah lunas tidak dapat dibatalkan oleh penjual.';
        end if;
        if old.payment_status = 'waiting_verification' then
            raise exception 'Pesanan menunggu konfirmasi pembayaran dan tidak dapat dibatalkan.';
        end if;
    end if;

    if new.payment_status = 'paid' and old.payment_status is distinct from 'paid' then
        if lower(coalesce(old.payment_method, '')) = 'qris' then
            raise exception 'Pembayaran Midtrans diverifikasi otomatis oleh sistem setelah pembeli membayar.';
        end if;
        if old.status = 'cancelled' or new.status = 'cancelled' then
            raise exception 'Pesanan yang dibatalkan tidak bisa ditandai lunas.';
        end if;

        if not old.stock_deducted then
            perform set_config('app.internal_stock_op', 'on', true);
            for v_item in
                select agg.menu_item_id, agg.total_qty as quantity, mi.name, mi.stock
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
                if v_item.stock is not null then
                    if v_item.stock < v_item.quantity then
                        perform set_config('app.internal_stock_op', '', true);
                        raise exception 'Stok % tidak mencukupi (tersisa %). Perbarui stok menu atau batalkan pesanan ini.',
                            v_item.name, v_item.stock;
                    end if;
                    update public.menu_items
                       set stock = stock - v_item.quantity,
                           updated_at = now()
                     where id = v_item.menu_item_id;
                    v_did_deduct := true;
                end if;
            end loop;
            perform set_config('app.internal_stock_op', '', true);
            new.stock_deducted := v_did_deduct;
        end if;

        new.paid_at := now();
        new.verified_by := uid;
        new.payment_expires_at := null;
    end if;

    -- Strict forward-only state machine
    if new.status is distinct from old.status then
        if old.status in ('completed', 'cancelled') then
            raise exception 'Pesanan yang sudah selesai atau dibatalkan tidak dapat diubah statusnya.';
        end if;
        if not (
            (old.status = 'pending' and new.status in ('confirmed', 'cancelled'))
            or (old.status = 'confirmed' and new.status in ('preparing', 'cancelled'))
            or (old.status in ('preparing', 'processing') and new.status in ('ready', 'cancelled'))
            or (old.status = 'ready' and new.status = 'completed')
        ) then
            raise exception 'Perpindahan status dari % ke % tidak diizinkan.', old.status, new.status;
        end if;

        if lower(coalesce(old.payment_method, '')) = 'qris'
           and new.status in ('confirmed', 'preparing', 'processing', 'ready', 'completed')
           and coalesce(new.payment_status, old.payment_status) <> 'paid' then
            raise exception 'Menunggu pembayaran Midtrans lunas otomatis sebelum memproses pesanan.';
        end if;

        if new.status = 'completed'
           and coalesce(new.payment_status, old.payment_status) <> 'paid' then
            raise exception 'Tandai pesanan lunas terlebih dahulu sebelum menyelesaikan pesanan.';
        end if;

        if old.order_mode = 'pre_order'
           and new.status in ('preparing', 'processing', 'ready', 'completed')
           and old.pickup_date is not null
           and wib_date < old.pickup_date then
            raise exception 'Pesanan PO untuk % baru bisa diproses/disiapkan pada hari pengambilan.', old.pickup_date::text;
        end if;
    end if;

    if new.status = 'cancelled' and old.status is distinct from 'cancelled' then
        if old.stock_deducted
           and coalesce(current_setting('app.skip_stock_restore', true), '') <> 'on' then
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
        update public.payment_transactions
           set status = 'cancelled',
               updated_at = now()
         where order_id = new.id
           and status = 'pending';
        new.stock_deducted := false;
        new.payment_expires_at := null;
    end if;

    return new;
end;
$function$;

-- ============================================================================
-- 7. Harden cancel_seller_order_v2, expire_unpaid_qris_orders,
--    expire_gateway_payment, finalize_gateway_payment, and add reverse_gateway_payment
-- ============================================================================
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

    select id, status, stall_id, stock_deducted, payment_method, payment_status, payment_proof_url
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
               updated_at = now()
          from public.order_items oi
         where oi.order_id = p_order_id
           and oi.menu_item_id = mi.id
           and mi.stock is not null
           and (v_order.stall_id is null or mi.stall_id = v_order.stall_id);
        perform set_config('app.internal_stock_op', '', true);
    end if;

    return jsonb_build_object(
        'ok', true,
        'order_id', p_order_id,
        'stock_restored', (v_order.stock_deducted and v_restore),
        'marked_out_of_stock', coalesce(p_mark_out_of_stock, false)
    );
end;
$function$;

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
             and lower(coalesce(o2.payment_method, '')) = 'qris'
             and o2.payment_status in ('unpaid', 'rejected')
             and o2.payment_expires_at is not null
             and o2.payment_expires_at <= now()
           order by o2.payment_expires_at asc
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
           payment_reference = 'Otomatis dibatalkan (batas waktu pembayaran Midtrans habis)',
           payment_expires_at = null,
           updated_at = now()
     where o.id = any(v_ids);

    get diagnostics v_count = row_count;
    perform set_config('app.qris_expiry_sweep', '', true);
    return v_count;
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
    v_norm_status text := case lower(coalesce(p_gateway_status, 'expired'))
        when 'cancel' then 'cancelled'
        when 'cancelled' then 'cancelled'
        when 'deny' then 'failed'
        when 'failure' then 'failed'
        else 'expired'
    end;
    v_now timestamptz := now();
    v_safe_raw jsonb := case when p_raw_notification is not null then p_raw_notification - 'signature_key' else null end;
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
                   set stock = stock + v_item.total_qty
                 where id = v_item.menu_item_id
                   and stock is not null;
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

    perform set_config('app.gateway_webhook', '', true);

    return jsonb_build_object(
        'ok', true,
        'order_id', v_ord.id,
        'status', v_norm_status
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

    if v_ord.payment_status = 'paid' and v_tx.status = 'paid' then
        return jsonb_build_object(
            'ok', true,
            'already_paid', true,
            'order_id', v_ord.id,
            'payment_status', 'paid'
        );
    end if;

    perform set_config('app.gateway_webhook', 'on', true);

    v_did_deduct := coalesce(v_ord.stock_deducted, false);

    -- If the order was previously cancelled/expired, validate full fulfillability BEFORE touching stock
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
        -- Lock all referenced items deterministically and verify ALL stock & PO quotas first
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

    perform set_config('app.gateway_webhook', '', true);

    return jsonb_build_object(
        'ok', true,
        'already_paid', false,
        'order_id', v_ord.id,
        'payment_status', 'paid',
        'order_status', v_final_status,
        'late_settlement_refund_required', (v_final_status = 'cancelled'),
        'net_seller_amount', case when v_ledger_status = 'available' then v_net else 0 end
    );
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
    v_now timestamptz := now();
    v_safe_raw jsonb := case when p_raw_notification is not null then p_raw_notification - 'signature_key' else null end;
    v_reason text := left('Midtrans ' || upper(coalesce(nullif(trim(p_gateway_status), ''), 'REFUND')), 120);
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

    update public.orders
       set payment_reference = left(v_reason || ' · ' || coalesce(payment_reference, ''), 220),
           updated_at = v_now
     where id = v_ord.id;

    perform set_config('app.gateway_webhook', '', true);

    return jsonb_build_object(
        'ok', true,
        'order_id', v_ord.id,
        'reversed', true
    );
end;
$function$;

REVOKE EXECUTE ON FUNCTION public.reverse_gateway_payment(text, text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reverse_gateway_payment(text, text, jsonb) TO service_role;

-- ============================================================================
-- 8. Harden Chat, Ratings, Reports, Phone Lookup, Daily Reset, PO Slots & Report Push
-- ============================================================================
CREATE OR REPLACE FUNCTION public.get_or_create_conversation(p_order_id uuid)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    o_user uuid;
    o_verified_by uuid;
    ord record;
    v_seller uuid;
    v_stall_name text := 'Warung Jajanin';
    seller_count integer := 0;
    convo public.conversations%rowtype;
    v_already_sent boolean := false;
    v_items_summary text := '';
    v_item_count integer := 0;
    v_first_name text := '';
    v_first_pid uuid := null;
    v_first_img text := '';
    v_status_badge text := 'Menunggu';
    v_sched_label text := '';
    v_card_body text;
    v_now timestamptz := now();
begin
    if uid is null then
        raise exception 'Masuk dulu untuk membuka chat.';
    end if;
    if public.i_am_suspended() then
        raise exception 'Akun ditangguhkan.';
    end if;

    select o.id, o.user_id, o.verified_by, o.stall_id, o.pickup_code, o.status,
           o.total_idr, o.order_mode, o.pickup_date, o.pickup_session
      into ord
      from public.orders o
     where o.id = p_order_id;

    if ord.id is null then
        raise exception 'Order tidak ditemukan.';
    end if;
    o_user := ord.user_id;
    o_verified_by := ord.verified_by;

    if ord.stall_id is not null then
        select s.owner_id, coalesce(nullif(trim(s.name), ''), 'Warung Jajanin')
          into v_seller, v_stall_name
          from public.stalls s
         where s.id = ord.stall_id;
        if v_seller is not null then
            seller_count := 1;
        end if;
    end if;

    if v_seller is null then
        select s.owner_id, coalesce(nullif(trim(s.name), ''), 'Warung Jajanin')
          into v_seller, v_stall_name
          from public.order_items oi
          join public.menu_items mi on mi.id = oi.menu_item_id
          join public.stalls s on s.id = mi.stall_id
         where oi.order_id = p_order_id
           and s.owner_id is not null
         group by s.owner_id, s.name
         limit 1;

        select count(distinct s.owner_id) into seller_count
          from public.order_items oi
          join public.menu_items mi on mi.id = oi.menu_item_id
          join public.stalls s on s.id = mi.stall_id
         where oi.order_id = p_order_id
           and s.owner_id is not null;
    end if;

    if v_seller is null then
        select c.seller_id into v_seller
          from public.conversations c
         where c.order_id = p_order_id
         limit 1;
        if v_seller is not null then
            seller_count := 1;
        elsif o_verified_by is not null and o_verified_by <> o_user then
            v_seller := o_verified_by;
            seller_count := 1;
        end if;
    end if;

    if v_seller is null then
        raise exception 'Warung pesanan ini tidak lagi tersedia.';
    end if;
    if o_user = v_seller then
        raise exception 'Tidak dapat membuka percakapan dengan diri sendiri.';
    end if;
    if seller_count > 1 then
        raise exception 'Order ini melibatkan beberapa warung.';
    end if;
    if uid <> o_user and uid <> v_seller then
        raise exception 'Kamu tidak punya akses ke percakapan ini.';
    end if;

    if v_stall_name = 'Warung Jajanin' then
        select coalesce(nullif(trim(s.name), ''), 'Warung Jajanin')
          into v_stall_name
          from public.stalls s
         where s.owner_id = v_seller
         order by s.created_at asc
         limit 1;
    end if;

    perform pg_advisory_xact_lock(hashtext('chat_pair:' || o_user::text || ':' || v_seller::text)::bigint);

    update public.conversations
       set order_id = null,
           conversation_type = 'product_inquiry'
     where order_id = p_order_id
       and (buyer_id <> o_user or seller_id <> v_seller or merged_into is not null);

    insert into public.conversations (order_id, buyer_id, seller_id, conversation_type, updated_at)
    values (p_order_id, o_user, v_seller, 'order', v_now)
    on conflict (buyer_id, seller_id) where merged_into is null
    do update set
        order_id = excluded.order_id,
        conversation_type = 'order',
        updated_at = v_now
    returning * into convo;

    if uid = o_user then
        select exists (
            select 1
              from (
                  select m.message_type, m.body
                    from public.chat_messages m
                   where m.conversation_id = convo.id
                   order by m.created_at desc, m.id desc
                   limit 3
              ) recent
             where recent.message_type = 'product_card'
               and recent.body like '%' || p_order_id::text || '%'
        ) into v_already_sent;

        if not v_already_sent then
            select coalesce(string_agg(oi.quantity::text || '× ' || oi.item_name, ' · '), ''),
                   coalesce(sum(oi.quantity), 0)::integer
              into v_items_summary, v_item_count
              from public.order_items oi
             where oi.order_id = p_order_id;

            select oi.item_name, oi.menu_item_id, coalesce(m.image_url, '')
              into v_first_name, v_first_pid, v_first_img
              from public.order_items oi
              left join public.menu_items m on m.id = oi.menu_item_id
             where oi.order_id = p_order_id
             order by oi.id asc
             limit 1;

            v_status_badge := case lower(coalesce(ord.status, 'pending'))
                when 'confirmed' then 'Dikonfirmasi'
                when 'preparing' then 'Sedang Disiapkan'
                when 'processing' then 'Sedang Disiapkan'
                when 'ready' then 'Siap Diambil'
                when 'completed' then 'Selesai'
                when 'cancelled' then 'Dibatalkan'
                else 'Menunggu Konfirmasi'
            end;

            if coalesce(ord.order_mode, 'same_day') = 'pre_order' then
                v_sched_label := 'PO ' || coalesce(ord.pickup_date::text, '') || ' · ' || coalesce(ord.pickup_session, 'Istirahat 1');
            else
                v_sched_label := 'Ambil Hari Ini · ' || coalesce(ord.pickup_session, 'Istirahat 1');
            end if;

            v_card_body := jsonb_build_object(
                'order_id', p_order_id::text,
                'product_id', coalesce(v_first_pid::text, ''),
                'pickup_code', coalesce(ord.pickup_code, ''),
                'title', left(coalesce(nullif(v_items_summary, ''), nullif(v_first_name, ''), 'Pesanan #' || coalesce(ord.pickup_code, '')), 200),
                'subtitle', 'Pesanan #' || coalesce(ord.pickup_code, '') || ' · ' || greatest(v_item_count, 1)::text || ' item',
                'badge', v_status_badge,
                'schedule', left(v_sched_label, 100),
                'price_idr', coalesce(ord.total_idr, 0),
                'image_url', left(coalesce(v_first_img, ''), 500),
                'cta_label', 'Lihat Rincian Pesanan'
            )::text;

            insert into public.chat_messages (conversation_id, sender_id, body, message_type, is_read, created_at)
            values (convo.id, uid, v_card_body, 'product_card', false, v_now);

            insert into public.chat_messages (conversation_id, sender_id, body, message_type, is_read, read_at, created_at)
            values (
                convo.id,
                v_seller,
                left('Hai! Selamat datang di ' || v_stall_name || '! Kami sangat senang Anda memilih warung kami. Apa yang bisa kami bantu untuk pesanan #' || coalesce(ord.pickup_code, '') || ' hari ini? Terima kasih.', 500),
                'auto_reply',
                true,
                v_now + interval '1 millisecond',
                v_now + interval '1 millisecond'
            );

            update public.conversations
               set last_message_at = v_now + interval '1 millisecond',
                   updated_at = v_now + interval '1 millisecond'
             where id = convo.id;
        end if;
    end if;

    return public.format_conversation_json(convo.id, uid);
end;
$function$;

CREATE OR REPLACE FUNCTION public.fetch_messages(p_conversation_id uuid, p_limit integer DEFAULT 60)
RETURNS SETOF public.chat_messages
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    target_id uuid;
begin
    if uid is null then
        raise exception 'Masuk dulu untuk membaca pesan.';
    end if;
    select coalesce(c.merged_into, c.id)
      into target_id
      from public.conversations c
     where c.id = p_conversation_id
       and (c.buyer_id = uid or c.seller_id = uid);
    if target_id is null then
        raise exception 'Kamu tidak punya akses ke percakapan ini.';
    end if;
    return query
    select * from (
        select m.* from public.chat_messages m
        where m.conversation_id = target_id
        order by m.created_at desc, m.id desc
        limit greatest(1, least(coalesce(p_limit, 60), 200))
    ) s order by s.created_at asc, s.id asc;
end;
$function$;

CREATE OR REPLACE FUNCTION public.order_buyer_phone(p_order_id uuid)
RETURNS text
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    v_buyer_id uuid;
    v_phone text := null;
begin
    if uid is null then
        return null;
    end if;
    select o.user_id
      into v_buyer_id
      from public.orders o
     where o.id = p_order_id
       and (
           o.user_id = uid
           or public.is_order_for_seller(p_order_id)
           or public.is_developer()
       )
     limit 1;
    if v_buyer_id is null then
        return null;
    end if;
    if to_regclass('public.profile_phones') is not null then
        select pp.phone into v_phone from public.profile_phones pp where pp.user_id = v_buyer_id limit 1;
    end if;
    if v_phone is null and to_regclass('public.user_phones') is not null then
        select up.phone into v_phone from public.user_phones up where up.user_id = v_buyer_id limit 1;
    end if;
    return v_phone;
end;
$function$;

REVOKE ALL ON FUNCTION public.order_buyer_phone(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.order_buyer_phone(uuid) TO authenticated;

CREATE OR REPLACE FUNCTION public.submit_order_rating(
    p_order_id uuid,
    p_rating_store integer,
    p_rating_duration integer,
    p_rating_taste integer,
    p_comment text DEFAULT ''
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    v_ord public.orders%rowtype;
    v_stall_id uuid;
    v_comment text := left(trim(coalesce(p_comment, '')), 400);
    v_row public.order_ratings%rowtype;
begin
    if uid is null then
        raise exception 'Masuk terlebih dahulu untuk memberi rating.';
    end if;
    if public.i_am_suspended() then
        raise exception 'Akun ditangguhkan. Hubungi developer Jajanin.';
    end if;
    if p_order_id is null then
        raise exception 'Pesanan tidak valid.';
    end if;
    if p_rating_store is null or p_rating_store < 1 or p_rating_store > 5
       or p_rating_duration is null or p_rating_duration < 1 or p_rating_duration > 5
       or p_rating_taste is null or p_rating_taste < 1 or p_rating_taste > 5 then
        raise exception 'Rating Toko, Durasi, dan Rasa harus antara 1 sampai 5 bintang.';
    end if;

    select *
      into v_ord
      from public.orders o
     where o.id = p_order_id;

    if not found then
        raise exception 'Pesanan tidak ditemukan.';
    end if;
    if v_ord.user_id <> uid then
        raise exception 'Kamu hanya bisa memberi rating untuk pesanan milik sendiri.';
    end if;
    if lower(coalesce(v_ord.status, '')) = 'cancelled' then
        raise exception 'Pesanan yang dibatalkan tidak dapat diberi rating.';
    end if;
    if lower(coalesce(v_ord.status, '')) <> 'completed' then
        raise exception 'Rating hanya bisa diberikan setelah penjual menyelesaikan pesanan.';
    end if;
    if lower(coalesce(v_ord.payment_status, '')) <> 'paid' then
        raise exception 'Rating hanya bisa diberikan untuk pesanan yang sudah lunas.';
    end if;

    v_stall_id := v_ord.stall_id;
    if v_stall_id is null then
        select mi.stall_id
          into v_stall_id
          from public.order_items oi
          join public.menu_items mi on mi.id = oi.menu_item_id
         where oi.order_id = v_ord.id
           and mi.stall_id is not null
         limit 1;
    end if;
    if v_stall_id is null then
        raise exception 'Warung pesanan tidak ditemukan.';
    end if;

    insert into public.order_ratings (
        order_id, stall_id, buyer_id,
        rating_store, rating_duration, rating_taste, comment
    )
    values (
        v_ord.id, v_stall_id, uid,
        p_rating_store::smallint, p_rating_duration::smallint, p_rating_taste::smallint, v_comment
    )
    on conflict (order_id)
    do update set
        rating_store = excluded.rating_store,
        rating_duration = excluded.rating_duration,
        rating_taste = excluded.rating_taste,
        comment = excluded.comment,
        updated_at = now()
    returning * into v_row;

    return jsonb_build_object(
        'id', v_row.id,
        'order_id', v_row.order_id,
        'stall_id', v_row.stall_id,
        'buyer_id', v_row.buyer_id,
        'rating_store', v_row.rating_store,
        'rating_duration', v_row.rating_duration,
        'rating_taste', v_row.rating_taste,
        'rating_overall', v_row.rating_overall::double precision,
        'comment', v_row.comment,
        'created_at', v_row.created_at
    );
end;
$function$;

CREATE OR REPLACE FUNCTION public.submit_seller_report(
    p_stall_id uuid,
    p_order_id uuid DEFAULT NULL,
    p_source text DEFAULT 'store_profile',
    p_category text DEFAULT 'Pelayanan Buruk',
    p_description text DEFAULT '',
    p_evidence_url_1 text DEFAULT '',
    p_evidence_url_2 text DEFAULT ''
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    uid uuid := auth.uid();
    v_stall public.stalls%rowtype;
    v_ord public.orders%rowtype;
    v_source text := case lower(trim(coalesce(p_source, 'store_profile')))
        when 'order_history' then 'order_history'
        else 'store_profile'
    end;
    v_cat text := left(trim(coalesce(p_category, 'Pelayanan Buruk')), 60);
    v_desc text := left(trim(coalesce(p_description, '')), 1000);
    v_ev1 text := trim(coalesce(p_evidence_url_1, ''));
    v_ev2 text := trim(coalesce(p_evidence_url_2, ''));
    v_today_count integer := 0;
    v_row public.seller_reports%rowtype;
begin
    if uid is null then
        raise exception 'Masuk terlebih dahulu untuk melaporkan penjual.';
    end if;
    if public.i_am_suspended() then
        raise exception 'Akun ditangguhkan. Hubungi developer Jajanin.';
    end if;
    if p_stall_id is null then
        raise exception 'Warung yang dilaporkan tidak valid.';
    end if;
    if char_length(v_cat) < 2 then
        v_cat := 'Pelayanan Buruk';
    end if;
    if char_length(v_desc) < 10 then
        raise exception 'Jelaskan kronologi masalah minimal 10 karakter.';
    end if;
    if v_ev1 !~ '^https://' or v_ev2 !~ '^https://' then
        raise exception 'Wajib melampirkan 2 foto bukti yang valid untuk mengirim laporan.';
    end if;
    if v_ev1 = v_ev2 then
        raise exception 'Bukti foto 1 dan bukti foto 2 harus merupakan 2 foto yang berbeda.';
    end if;

    select *
      into v_stall
      from public.stalls s
     where s.id = p_stall_id;

    if not found then
        raise exception 'Warung tidak ditemukan.';
    end if;
    if v_stall.owner_id is not null and v_stall.owner_id = uid then
        raise exception 'Kamu tidak dapat melaporkan warung milik sendiri.';
    end if;

    if p_order_id is not null then
        select *
          into v_ord
          from public.orders o
         where o.id = p_order_id;
        if not found or v_ord.user_id <> uid then
            raise exception 'Pesanan tidak ditemukan atau bukan milik akun ini.';
        end if;
        if v_ord.stall_id is not null and v_ord.stall_id <> v_stall.id then
            raise exception 'Pesanan yang dipilih bukan milik warung yang dilaporkan.';
        end if;
        v_source := 'order_history';
    end if;

    select count(*)::integer
      into v_today_count
      from public.seller_reports sr
     where sr.reporter_id = uid
       and sr.created_at >= now() - interval '24 hours';
    if v_today_count >= 5 then
        raise exception 'Batas maksimal 5 laporan dalam 24 jam telah tercapai.';
    end if;

    insert into public.seller_reports (
        reporter_id, stall_id, seller_id, order_id,
        source, category, description,
        evidence_url_1, evidence_url_2, status
    )
    values (
        uid, v_stall.id, v_stall.owner_id, p_order_id,
        v_source, v_cat, v_desc,
        v_ev1, v_ev2, 'open'
    )
    returning * into v_row;

    return jsonb_build_object(
        'id', v_row.id,
        'stall_id', v_row.stall_id,
        'order_id', v_row.order_id,
        'status', v_row.status,
        'created_at', v_row.created_at
    );
end;
$function$;

CREATE OR REPLACE FUNCTION public.daily_reset_monitor()
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
declare
    wib_date date := (now() at time zone 'Asia/Jakarta')::date;
    v_completed integer := 0;
    v_cancelled integer := 0;
    v_warnings integer := 0;
    v_anns integer := 0;
    v_profiles integer := 0;
begin
    if not public.is_developer() or public.i_am_suspended() then
        raise exception 'Hanya developer aktif yang dapat mereset monitor.';
    end if;

    perform public.expire_unpaid_qris_orders();
    perform set_config('app.daily_reset_active', 'on', true);

    -- Cancel stale UNPAID orders due today or earlier (restores stock via guard_order_mutation)
    update public.orders o
       set status = 'cancelled',
           payment_reference = 'Dibatalkan otomatis saat reset harian (belum lunas)',
           updated_at = now()
     where o.status in ('pending', 'confirmed', 'preparing', 'processing', 'ready')
       and coalesce(o.payment_status, 'unpaid') <> 'paid'
       and coalesce(o.pickup_date, (o.created_at at time zone 'Asia/Jakarta')::date) <= wib_date;
    get diagnostics v_cancelled = row_count;

    -- Only complete PAID orders due today or earlier (never touch future Pre-Orders)
    update public.orders o
       set status = 'completed',
           updated_at = now()
     where o.status in ('pending', 'confirmed', 'preparing', 'processing', 'ready')
       and o.payment_status = 'paid'
       and coalesce(o.pickup_date, (o.created_at at time zone 'Asia/Jakarta')::date) <= wib_date;
    get diagnostics v_completed = row_count;

    perform set_config('app.daily_reset_active', '', true);

    delete from public.developer_warnings;
    get diagnostics v_warnings = row_count;
    delete from public.developer_announcements;
    get diagnostics v_anns = row_count;

    update public.profiles p
       set warning_count = 0,
           account_status = case when p.account_status = 'warned' then 'active' else p.account_status end,
           quota_reset_at = now()
     where p.warning_count <> 0 or p.account_status = 'warned' or p.role = 'buyer';
    get diagnostics v_profiles = row_count;

    return jsonb_build_object(
        'completed_orders', v_completed,
        'cancelled_unpaid_orders', v_cancelled,
        'cleared_warnings', v_warnings,
        'cleared_announcements', v_anns,
        'reset_profiles', v_profiles
    );
end;
$function$;

CREATE OR REPLACE FUNCTION public.notify_seller_report()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO ''
AS $function$
begin
    if tg_op = 'INSERT' then
        perform public.dispatch_push_edge_function(
            'notify-order',
            jsonb_build_object(
                'event_type', 'seller_report_created',
                'report_id', new.id
            )
        );
    elsif tg_op = 'UPDATE'
          and new.status is distinct from old.status
          and new.status in ('reviewing', 'resolved', 'dismissed') then
        perform public.dispatch_push_edge_function(
            'notify-order',
            jsonb_build_object(
                'event_type', 'seller_report_updated',
                'report_id', new.id,
                'new_status', new.status
            )
        );
    end if;
    return new;
end;
$function$;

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
    v_remaining integer;
    v_cutoff timestamp;
    v_closed boolean;
    v_reason text;
    v_result jsonb := '{}'::jsonb;
begin
    if auth.uid() is null then
        raise exception 'Masuk dulu untuk melihat ketersediaan PO.';
    end if;

    select id, order_schedule, coalesce(po_dates, '') as po_dates,
           po_cutoff_hour, po_daily_quota, po_require_qris, po_allow_weekend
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

            if not mi.po_allow_weekend and extract(isodow from v_d) in (6, 7) then
                v_closed := true;
                v_reason := 'Hari libur (Sabtu/Minggu)';
            elsif wib_now >= v_cutoff then
                v_closed := true;
                v_reason := 'Lewat batas pesan H-1 ' || lpad(mi.po_cutoff_hour::text, 2, '0') || ':00 WIB';
            end if;

            select coalesce(sum(oi.quantity), 0)::integer
              into v_used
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
                v_remaining := greatest(0, mi.po_daily_quota - v_used);
                if v_remaining <= 0 and not v_closed then
                    v_closed := true;
                    v_reason := 'Kuota penuh';
                end if;
            else
                v_remaining := null;
            end if;

            v_result := v_result || jsonb_build_object(
                v_d::text,
                jsonb_build_object(
                    'used', v_used,
                    'quota', mi.po_daily_quota,
                    'remaining', v_remaining,
                    'closed', v_closed,
                    'close_reason', v_reason
                )
            );
        end loop;
    end if;

    return jsonb_build_object(
        'cutoff_hour', mi.po_cutoff_hour,
        'daily_quota', mi.po_daily_quota,
        'require_qris', mi.po_require_qris,
        'allow_weekend', mi.po_allow_weekend,
        'dates', v_result
    );
end;
$function$;
