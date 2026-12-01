-- test_stock_overbooking.sql — acceptance tests for 202611300001_v3_fix_stock_overbooking.sql
-- Safe to run on staging/Supabase SQL Editor: runs inside a single transaction and rolls back at the end.

begin;

do $$
declare
    v_seller uuid;
    v_buyer_a uuid;
    v_buyer_b uuid;
    v_stall uuid;
    v_item_both uuid;
    v_item_next uuid;
    v_item_same uuid;
    v_po_date date;
    v_res jsonb;
    v_order_po uuid;
    v_order_sd uuid;
    v_order_qris uuid;
    v_stock_now integer;
    v_deducted boolean;
    v_offset integer;
    v_candidate date;
    v_wib_now timestamp := now() at time zone 'Asia/Jakarta';
begin
    -- Pilih hari sekolah H+1..H+3 WIB: hindari weekend, cutoff H-1 23:00,
    -- dan aturan "PO > H+3 wajib QRIS" agar skenario cash tetap valid.
    v_po_date := null;
    for v_offset in 1..3 loop
        v_candidate := (v_wib_now::date) + v_offset;
        if extract(isodow from v_candidate) in (6, 7) then
            continue;
        end if;
        if v_wib_now >= ((v_candidate - 1)::timestamp + interval '23 hours') then
            continue;
        end if;
        v_po_date := v_candidate;
        exit;
    end loop;
    if v_po_date is null then
        raise exception 'SKIP: tidak ada hari sekolah H+1..H+3 yang masih terbuka (cutoff 23:00 WIB). Jalankan ulang pada hari kerja.';
    end if;

    select s.id, s.owner_id
      into v_stall, v_seller
      from public.stalls s
      join public.profiles p on p.id = s.owner_id
     where coalesce(s.is_open, true) = true
       and p.role = 'seller'
       and coalesce(p.account_status, 'active') = 'active'
     order by s.created_at
     limit 1;
    if v_stall is null or v_seller is null then
        raise exception 'SETUP FAIL: membutuhkan minimal 1 warung aktif dengan owner ber-role seller aktif.';
    end if;

    select p.id into v_buyer_a
      from public.profiles p
     where p.id <> v_seller
       and coalesce(p.account_status, 'active') = 'active'
       and not exists (
           select 1 from public.orders o
            where o.user_id = p.id
              and o.order_mode = 'pre_order'
              and o.pickup_date = v_po_date
              and o.status <> 'cancelled'
       )
     order by p.created_at
     limit 1;
    select p.id into v_buyer_b
      from public.profiles p
     where p.id <> v_seller
       and p.id <> v_buyer_a
       and coalesce(p.account_status, 'active') = 'active'
       and not exists (
           select 1 from public.orders o
            where o.user_id = p.id
              and o.order_mode = 'pre_order'
              and o.pickup_date = v_po_date
              and o.status <> 'cancelled'
       )
     order by p.created_at
     limit 1;
    if v_buyer_a is null or v_buyer_b is null then
        raise exception 'SETUP FAIL: membutuhkan minimal 2 akun buyer aktif berbeda selain seller tanpa PO aktif pada %.', v_po_date;
    end if;

    -- Fixture setup dijalankan sebagai service_role agar tidak bergantung pada GUC internal aplikasi
    perform set_config('request.jwt.claim.sub', '', true);
    perform set_config('request.jwt.claims', '{"role":"service_role"}', true);

    insert into public.menu_items (
        stall_id, name, price_idr, category, is_available, stock,
        order_schedule, po_daily_quota, po_require_qris, po_allow_weekend, po_cutoff_hour
    )
    values (
        v_stall, '[TEST] Both Stock Pool', 5000, 'Food', true, 100,
        'both', null, false, false, 23
    )
    returning id into v_item_both;

    insert into public.menu_items (
        stall_id, name, price_idr, category, is_available, stock,
        order_schedule, po_dates, po_daily_quota, po_require_qris, po_allow_weekend, po_cutoff_hour
    )
    values (
        v_stall, '[TEST] NextDay Menu', 6000, 'Food', true, 20,
        'next_day', v_po_date::text, null, false, false, 23
    )
    returning id into v_item_next;

    insert into public.menu_items (
        stall_id, name, price_idr, category, is_available, stock,
        order_schedule
    )
    values (
        v_stall, '[TEST] SameDay Only', 4000, 'Food', true, 20,
        'same_day'
    )
    returning id into v_item_same;

    -- Scenario 1: Buyer A pre_order qty 90 (cash) on order_schedule='both', stock=100 -> SUKSES, stock=10
    perform set_config('request.jwt.claim.sub', v_buyer_a::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_a::text, 'role', 'authenticated')::text, true);

    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_both, 'quantity', 90)),
        'cash', 'pre_order', 'Istirahat 1', v_po_date::text
    );
    v_order_po := (v_res ->> 'id')::uuid;
    select stock into v_stock_now from public.menu_items where id = v_item_both;
    if v_stock_now = 10 and coalesce((v_res ->> 'stock_deducted')::boolean, false) = true then
        raise notice 'SCENARIO 1 PASS: PO 90 cash memotong stok 100 -> % (stock_deducted=true)', v_stock_now;
    else
        raise notice 'SCENARIO 1 FAIL: stock=%, res=%', v_stock_now, v_res;
    end if;

    -- Scenario 2: Buyer B same_day qty 50 -> DITOLAK "Stok ... tidak mencukupi"
    perform set_config('request.jwt.claim.sub', v_buyer_b::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_b::text, 'role', 'authenticated')::text, true);
    begin
        perform public.place_order_v3(
            jsonb_build_array(jsonb_build_object('menu_item_id', v_item_both, 'quantity', 50)),
            'cash', 'same_day', 'Istirahat 1', null
        );
        raise notice 'SCENARIO 2 FAIL: same-day qty 50 lolos walau stok sisa 10';
    exception when others then
        if sqlerrm ~ '^Stok .* tidak mencukupi' then
            raise notice 'SCENARIO 2 PASS: ditolak -> %', sqlerrm;
        else
            raise notice 'SCENARIO 2 FAIL (pesan tak terduga): %', sqlerrm;
        end if;
    end;

    -- Scenario 3: Buyer B same_day qty 10 -> SUKSES, stock=0
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_both, 'quantity', 10)),
        'cash', 'same_day', 'Istirahat 1', null
    );
    v_order_sd := (v_res ->> 'id')::uuid;
    select stock into v_stock_now from public.menu_items where id = v_item_both;
    if v_stock_now = 0 then
        raise notice 'SCENARIO 3 PASS: same-day qty 10 sukses, stok menjadi 0';
    else
        raise notice 'SCENARIO 3 FAIL: stok menjadi % (seharusnya 0)', v_stock_now;
    end if;

    -- Scenario 4: Seller mark lunas order PO 90 -> sukses tanpa potong stok lagi (stok tetap 0, bukan -90)
    perform set_config('request.jwt.claim.sub', v_seller::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_seller::text, 'role', 'authenticated')::text, true);

    update public.orders
       set payment_status = 'paid'
     where id = v_order_po;

    select stock into v_stock_now from public.menu_items where id = v_item_both;
    if v_stock_now = 0 then
        raise notice 'SCENARIO 4 PASS: mark paid PO tidak memotong stok dua kali (stok tetap 0)';
    else
        raise notice 'SCENARIO 4 FAIL: stok berubah menjadi % setelah mark paid', v_stock_now;
    end if;

    -- Scenario 5a (QRIS order + expiry restore): reset stok ke 100, Buyer A PO qty 90 via qris -> reserved 10, lalu expire -> kembali 100
    perform set_config('request.jwt.claim.sub', '', true);
    perform set_config('request.jwt.claims', '{"role":"service_role"}', true);
    update public.menu_items set stock = 100 where id = v_item_both;

    perform set_config('request.jwt.claim.sub', v_buyer_a::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_a::text, 'role', 'authenticated')::text, true);
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_both, 'quantity', 90)),
        'qris', 'pre_order', 'Istirahat 1', v_po_date::text
    );
    v_order_qris := (v_res ->> 'id')::uuid;
    select stock into v_stock_now from public.menu_items where id = v_item_both;
    select stock_deducted into v_deducted from public.orders where id = v_order_qris;
    if v_stock_now <> 10 or not v_deducted then
        raise notice 'SCENARIO 5 FAIL: QRIS PO tidak mereservasi stok saat place_order (stock=%, deducted=%)', v_stock_now, v_deducted;
    else
        perform set_config('request.jwt.claim.sub', '', true);
        perform set_config('request.jwt.claims', '{"role":"service_role"}', true);
        update public.orders set payment_expires_at = now() - interval '1 minute' where id = v_order_qris;

        perform set_config('request.jwt.claim.sub', v_buyer_a::text, true);
        perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_a::text, 'role', 'authenticated')::text, true);
        perform public.expire_unpaid_qris_orders();

        select stock into v_stock_now from public.menu_items where id = v_item_both;
        if v_stock_now = 100 then
            raise notice 'SCENARIO 5 PASS: QRIS PO mereservasi stok (100->10) lalu expire mengembalikan stok -> 100';
        else
            raise notice 'SCENARIO 5 FAIL: stok setelah QRIS expire = % (seharusnya 100)', v_stock_now;
        end if;
    end if;

    -- Scenario 5b (Seller cancel unpaid PO 90 -> stok kembali +90)
    perform set_config('request.jwt.claim.sub', v_buyer_b::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_b::text, 'role', 'authenticated')::text, true);
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_both, 'quantity', 90)),
        'cash', 'pre_order', 'Istirahat 1', v_po_date::text
    );
    v_order_qris := (v_res ->> 'id')::uuid;

    perform set_config('request.jwt.claim.sub', v_seller::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_seller::text, 'role', 'authenticated')::text, true);
    perform public.cancel_seller_order_v2(v_order_qris, 'Tes batal PO', true, false);
    select stock into v_stock_now from public.menu_items where id = v_item_both;
    if v_stock_now = 100 then
        raise notice 'SCENARIO 5b PASS: cancel PO unpaid mengembalikan stok -> 100';
    else
        raise notice 'SCENARIO 5b FAIL: stok setelah cancel PO = %', v_stock_now;
    end if;

    -- Scenario 6 (Sequential portion of race simulation: stock=15, first qty 10 succeeds, second qty 10 rejected;
    -- true parallel 2-session concurrency check is documented at the bottom of this file)
    perform set_config('request.jwt.claim.sub', '', true);
    perform set_config('request.jwt.claims', '{"role":"service_role"}', true);
    update public.menu_items set stock = 15 where id = v_item_both;

    perform set_config('request.jwt.claim.sub', v_buyer_a::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_a::text, 'role', 'authenticated')::text, true);
    perform public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_both, 'quantity', 10)),
        'cash', 'same_day', 'Istirahat 1', null
    );

    perform set_config('request.jwt.claim.sub', v_buyer_b::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_b::text, 'role', 'authenticated')::text, true);
    begin
        perform public.place_order_v3(
            jsonb_build_array(jsonb_build_object('menu_item_id', v_item_both, 'quantity', 10)),
            'cash', 'same_day', 'Istirahat 1', null
        );
        raise notice 'SCENARIO 6 FAIL: order kedua qty 10 lolos saat sisa stok 5';
    exception when others then
        select stock into v_stock_now from public.menu_items where id = v_item_both;
        if v_stock_now = 5 and sqlerrm ~ '^Stok .* tidak mencukupi' then
            raise notice 'SCENARIO 6 PASS: tepat 1 order qty 10 sukses, kedua ditolak (%). Sisa stok=5', sqlerrm;
        else
            raise notice 'SCENARIO 6 FAIL: stok=%, err=%', v_stock_now, sqlerrm;
        end if;
    end;

    -- Scenario 7: Regresi mode order ('next_day' bisa PO, 'same_day' ditolak untuk PO)
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_next, 'quantity', 2)),
        'cash', 'pre_order', 'Istirahat 1', v_po_date::text
    );
    if (v_res ->> 'id') is not null then
        raise notice 'SCENARIO 7a PASS: produk order_schedule=next_day tetap bisa PO';
    end if;
    begin
        perform public.place_order_v3(
            jsonb_build_array(jsonb_build_object('menu_item_id', v_item_same, 'quantity', 1)),
            'cash', 'pre_order', 'Istirahat 1', v_po_date::text
        );
        raise notice 'SCENARIO 7b FAIL: produk same_day lolos PO';
    exception when others then
        if sqlerrm like '%khusus ambil Hari Ini%' then
            raise notice 'SCENARIO 7b PASS: produk same_day ditolak untuk PO';
        else
            raise notice 'SCENARIO 7b FAIL (pesan salah): %', sqlerrm;
        end if;
    end;

    -- Scenario 8: Regresi po_daily_quota menolak bila kuota tanggal terlampaui
    perform set_config('request.jwt.claim.sub', '', true);
    perform set_config('request.jwt.claims', '{"role":"service_role"}', true);
    update public.menu_items set po_daily_quota = 5, stock = 100 where id = v_item_next;

    perform set_config('request.jwt.claim.sub', v_buyer_b::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_b::text, 'role', 'authenticated')::text, true);
    begin
        perform public.place_order_v3(
            jsonb_build_array(jsonb_build_object('menu_item_id', v_item_next, 'quantity', 4)),
            'cash', 'pre_order', 'Istirahat 1', v_po_date::text
        );
        raise notice 'SCENARIO 8 FAIL: po_daily_quota 5 terlampaui (2 + 4 = 6) tapi lolos';
    exception when others then
        if sqlerrm like 'Kuota PO % tidak cukup%' then
            raise notice 'SCENARIO 8 PASS: po_daily_quota menolak kelebihan kuota tanggal -> %', sqlerrm;
        else
            raise notice 'SCENARIO 8 FAIL (pesan salah): %', sqlerrm;
        end if;
    end;
end $$;

rollback;

-- =====================================================================
-- MANUAL PARALLEL CONCURRENCY VERIFICATION (SCENARIO 6):
-- 1. Siapkan 1 menu item dengan stock = 15.
-- 2. Buka DUA sesi koneksi Postgres / SQL Editor terpisah.
--    Di masing-masing sesi, set JWT `sub` buyer berbeda (A dan B) dengan role authenticated:
--      select set_config('request.jwt.claim.sub', '<BUYER_UUID>', true);
--      select set_config('request.jwt.claims', json_build_object('sub', '<BUYER_UUID>', 'role', 'authenticated')::text, true);
-- 3. Eksekusi BERSAMAAN di kedua sesi:
--      select public.place_order_v3(
--        jsonb_build_array(jsonb_build_object('menu_item_id', '<ITEM_UUID>', 'quantity', 10)),
--        'cash', 'same_day', 'Istirahat 1', null
--      );
-- 4. HASIL WAJIB: tepat 1 sesi sukses dan 1 sesi gagal ("Stok ... tidak mencukupi"),
--    dengan menu_items.stock tersisa 5.
-- =====================================================================
