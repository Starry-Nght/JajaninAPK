-- ============================================================================
-- Mandatory 10-Scenario Dual-Bucket Inventory & Date-Based PO DB Test Suite
-- Safe to run on any environment: executes inside a transaction that ALWAYS
-- rolls back (zero leftover test rows).
-- ============================================================================
BEGIN;

DO $$
DECLARE
    v_stall_id uuid;
    v_seller_id uuid;
    v_buyer1 uuid;
    v_buyer2 uuid;
    v_wib_date date := (now() at time zone 'Asia/Jakarta')::date;
    v_po_date date;
    v_po_date2 date;
    v_item_main uuid;
    v_item_race uuid;
    v_item_po_quota uuid;
    v_item_dual uuid;
    v_res jsonb;
    v_ord_id uuid;
    v_ord_id2 uuid;
    v_stock integer;
    v_cap integer;
    v_inv record;
    v_po_avail jsonb;
    v_err text;
    v_caught boolean;
BEGIN
    SELECT s.id, s.owner_id
      INTO v_stall_id, v_seller_id
      FROM public.stalls s
      JOIN public.profiles sp ON sp.id = s.owner_id
     WHERE coalesce(s.is_open, true) = true
       AND coalesce(sp.account_status, 'active') = 'active'
       AND (coalesce(sp.role, '') = 'seller' OR coalesce(sp.is_seller_verified, false) = true)
     LIMIT 1;

    SELECT p.id INTO v_buyer1
      FROM public.profiles p
     WHERE p.id <> v_seller_id
       AND coalesce(p.account_status, 'active') = 'active'
       AND coalesce(p.role, 'buyer') <> 'developer'
     LIMIT 1;

    SELECT p.id INTO v_buyer2
      FROM public.profiles p
     WHERE p.id <> v_seller_id
       AND p.id <> v_buyer1
       AND coalesce(p.account_status, 'active') = 'active'
       AND coalesce(p.role, 'buyer') <> 'developer'
     LIMIT 1;

    IF v_stall_id IS NULL OR v_buyer1 IS NULL OR v_buyer2 IS NULL THEN
        RAISE EXCEPTION 'Missing seed stall/buyers for test';
    END IF;

    v_po_date := v_wib_date + 2;
    WHILE extract(isodow from v_po_date) IN (6, 7) LOOP
        v_po_date := v_po_date + 1;
    END LOOP;
    v_po_date2 := v_po_date + 1;
    WHILE extract(isodow from v_po_date2) IN (6, 7) LOOP
        v_po_date2 := v_po_date2 + 1;
    END LOOP;

    PERFORM set_config('request.jwt.claim.role', 'service_role', true);
    PERFORM set_config('request.jwt.claim.sub', '', true);

    INSERT INTO public.menu_items (stall_id, name, category, price_idr, is_available, stock, daily_stock_capacity, stock_last_reset_wib, order_schedule, po_dates, po_cutoff_hour, po_daily_quota)
    VALUES (v_stall_id, '__TEST_INV_MAIN__', 'Food', 10000, true, 80, 80, v_wib_date, 'both', v_po_date::text, 23, 80)
    RETURNING id INTO v_item_main;

    INSERT INTO public.menu_items (stall_id, name, category, price_idr, is_available, stock, daily_stock_capacity, stock_last_reset_wib, order_schedule, po_dates, po_cutoff_hour, po_daily_quota)
    VALUES (v_stall_id, '__TEST_INV_RACE__', 'Food', 10000, true, 10, 10, v_wib_date, 'both', v_po_date::text, 23, 10)
    RETURNING id INTO v_item_race;

    -- PO-only (next_day): stock=NULL, daily_stock_capacity=NULL, po_daily_quota=20
    INSERT INTO public.menu_items (stall_id, name, category, price_idr, is_available, stock, daily_stock_capacity, stock_last_reset_wib, order_schedule, po_dates, po_cutoff_hour, po_daily_quota)
    VALUES (v_stall_id, '__TEST_INV_PO_ONLY__', 'Food', 10000, true, NULL, NULL, NULL, 'next_day', v_po_date::text || ',' || v_po_date2::text, 23, 20)
    RETURNING id INTO v_item_po_quota;

    -- Dual-Bucket product: Stok Harian = 10, Kuota PO per tanggal = 15
    INSERT INTO public.menu_items (stall_id, name, category, price_idr, is_available, stock, daily_stock_capacity, stock_last_reset_wib, order_schedule, po_dates, po_cutoff_hour, po_daily_quota)
    VALUES (v_stall_id, '__TEST_INV_DUAL__', 'Food', 10000, true, 10, 10, v_wib_date, 'both', v_po_date::text || ',' || v_po_date2::text, 23, 15)
    RETURNING id INTO v_item_dual;

    -- =========================================================================
    -- SCENARIO 1: Same-Day Stok Harian 80, Buyer A beli 40 & bayar lunas -> stok 40, total 80, sold 40, reserved 0
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM set_config('request.jwt.claim.sub', v_buyer1::text, true);

    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_main, 'quantity', 40)),
        'qris',
        'same_day',
        'Istirahat 1',
        NULL
    );
    v_ord_id := (v_res ->> 'id')::uuid;

    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_main;
    IF v_stock <> 40 THEN
        RAISE EXCEPTION 'Scenario 1 FAIL (reserve): expected stock=40, got %', v_stock;
    END IF;

    PERFORM set_config('request.jwt.claim.sub', v_seller_id::text, true);
    SELECT * INTO v_inv FROM public.get_seller_inventory_summary() WHERE menu_item_id = v_item_main;
    IF v_inv.total_stock <> 80 OR v_inv.available_stock <> 40 OR v_inv.reserved_stock <> 40 OR v_inv.sold_stock <> 0 THEN
        RAISE EXCEPTION 'Scenario 1 FAIL (reserved inv): got total=%, avail=%, res=%, sold=%',
            v_inv.total_stock, v_inv.available_stock, v_inv.reserved_stock, v_inv.sold_stock;
    END IF;

    PERFORM set_config('request.jwt.claim.role', 'service_role', true);
    PERFORM set_config('request.jwt.claim.sub', '', true);
    INSERT INTO public.payment_transactions (order_id, provider, environment, gateway_order_id, payment_channel, gross_amount, fee_idr, net_seller_amount, status)
    VALUES (v_ord_id, 'midtrans', 'sandbox', 'TEST-GW-1-' || v_ord_id::text, 'snap', 401000, 1000, 400000, 'pending');

    v_res := public.finalize_gateway_payment('TEST-GW-1-' || v_ord_id::text, 'TX-1', '{"transaction_status":"settlement"}'::jsonb);
    IF coalesce((v_res ->> 'ok')::boolean, false) <> true THEN
        RAISE EXCEPTION 'Scenario 1 FAIL (finalize): %', v_res;
    END IF;

    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM set_config('request.jwt.claim.sub', v_seller_id::text, true);
    SELECT * INTO v_inv FROM public.get_seller_inventory_summary() WHERE menu_item_id = v_item_main;
    IF v_inv.total_stock <> 80 OR v_inv.available_stock <> 40 OR v_inv.reserved_stock <> 0 OR v_inv.sold_stock <> 40 THEN
        RAISE EXCEPTION 'Scenario 1 FAIL (paid inv): got total=%, avail=%, res=%, sold=%',
            v_inv.total_stock, v_inv.available_stock, v_inv.reserved_stock, v_inv.sold_stock;
    END IF;

    -- =========================================================================
    -- SCENARIO 2: Same-Day Stok 40, Buyer B pesan same_day 50 -> DITOLAK
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.sub', v_buyer2::text, true);
    v_caught := false;
    BEGIN
        PERFORM public.place_order_v3(
            jsonb_build_array(jsonb_build_object('menu_item_id', v_item_main, 'quantity', 50)),
            'qris',
            'same_day',
            'Istirahat 1',
            NULL
        );
    EXCEPTION WHEN OTHERS THEN
        v_caught := true;
        v_err := SQLERRM;
    END;
    IF NOT v_caught OR v_err NOT ILIKE '%Stok%tidak mencukupi%' THEN
        RAISE EXCEPTION 'Scenario 2 FAIL: expected insufficient stock rejection, caught=%, err=%', v_caught, v_err;
    END IF;

    -- =========================================================================
    -- SCENARIO 3: Stok Harian 10, Buyer A beli 7 & Buyer B beli 5 -> sisa 3
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.sub', v_buyer1::text, true);
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_race, 'quantity', 7)),
        'qris',
        'same_day',
        'Istirahat 1',
        NULL
    );

    PERFORM set_config('request.jwt.claim.sub', v_buyer2::text, true);
    v_caught := false;
    BEGIN
        PERFORM public.place_order_v3(
            jsonb_build_array(jsonb_build_object('menu_item_id', v_item_race, 'quantity', 5)),
            'qris',
            'same_day',
            'Istirahat 1',
            NULL
        );
    EXCEPTION WHEN OTHERS THEN
        v_caught := true;
    END;
    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_race;
    IF NOT v_caught OR v_stock <> 3 THEN
        RAISE EXCEPTION 'Scenario 3 FAIL: expected 2nd order rejected and stock=3, caught=%, stock=%', v_caught, v_stock;
    END IF;

    -- =========================================================================
    -- SCENARIO 4: Pembayaran 'deny' mengizinkan retry; 'expire' melepas reservasi (3 -> 10)
    -- =========================================================================
    v_ord_id2 := (v_res ->> 'id')::uuid;
    PERFORM set_config('request.jwt.claim.role', 'service_role', true);
    PERFORM set_config('request.jwt.claim.sub', '', true);
    INSERT INTO public.payment_transactions (order_id, provider, environment, gateway_order_id, payment_channel, gross_amount, fee_idr, net_seller_amount, status, expires_at)
    VALUES (v_ord_id2, 'midtrans', 'sandbox', 'TEST-GW-4-' || v_ord_id2::text, 'snap', 71000, 1000, 70000, 'pending', now() + interval '23 hours');

    v_res := public.expire_gateway_payment('TEST-GW-4-' || v_ord_id2::text, 'deny', '{"transaction_status":"deny"}'::jsonb);
    IF coalesce((v_res ->> 'can_retry')::boolean, false) <> true THEN
        RAISE EXCEPTION 'Scenario 4 FAIL (deny retry): %', v_res;
    END IF;

    v_res := public.expire_gateway_payment('TEST-GW-4-' || v_ord_id2::text, 'expire', '{"transaction_status":"expire"}'::jsonb);
    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_race;
    IF v_stock <> 10 THEN
        RAISE EXCEPTION 'Scenario 4 FAIL (expire): expected stock restored to 10, got %', v_stock;
    END IF;

    -- =========================================================================
    -- SCENARIO 5: Webhook settlement dikirim 2x -> idempotent & stok tidak turun dua kali
    -- =========================================================================
    v_res := public.finalize_gateway_payment('TEST-GW-1-' || v_ord_id::text, 'TX-1', '{"transaction_status":"settlement"}'::jsonb);
    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_main;
    IF coalesce((v_res ->> 'idempotent')::boolean, false) <> true OR v_stock <> 40 THEN
        RAISE EXCEPTION 'Scenario 5 FAIL: res=%, stock=%', v_res, v_stock;
    END IF;

    -- =========================================================================
    -- SCENARIO 6 & 7: Mid-day daily_stock_capacity edit adjusts today's stock minus today_used, & tomorrow auto-resets!
    -- =========================================================================
    -- v_item_main currently has daily_stock_capacity=80, used=40 today, stock=40.
    -- Seller edits daily_stock_capacity mid-day to 55 -> remaining today becomes 55 - 40 = 15
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM set_config('request.jwt.claim.sub', v_seller_id::text, true);
    UPDATE public.menu_items SET daily_stock_capacity = 55 WHERE id = v_item_main;

    SELECT stock, daily_stock_capacity INTO v_stock, v_cap FROM public.menu_items WHERE id = v_item_main;
    IF v_cap <> 55 OR v_stock <> 15 THEN
        RAISE EXCEPTION 'Scenario 6 FAIL (mid-day capacity edit): expected cap=55 & stock=15, got cap=%, stock=%', v_cap, v_stock;
    END IF;

    -- Simulate morning transition (stock_last_reset_wib was yesterday) -> effective_daily_stock & reset_daily_menu_stocks restore 55
    PERFORM set_config('request.jwt.claim.role', 'service_role', true);
    PERFORM set_config('request.jwt.claim.sub', '', true);
    PERFORM set_config('app.internal_stock_op', 'on', true);
    UPDATE public.menu_items SET stock_last_reset_wib = v_wib_date - 1 WHERE id = v_item_main;
    PERFORM set_config('app.internal_stock_op', '', true);

    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM set_config('request.jwt.claim.sub', v_buyer2::text, true);
    SELECT * INTO v_inv FROM public.get_catalog_inventory_summary() WHERE menu_item_id = v_item_main;
    IF v_inv.available_stock <> 55 THEN
        RAISE EXCEPTION 'Scenario 7 FAIL (morning reset view): expected 55, got %', v_inv.available_stock;
    END IF;

    -- =========================================================================
    -- SCENARIO 8: Paid order transitions pending -> completed -> stock unchanged
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.sub', v_buyer1::text, true);
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_race, 'quantity', 4)),
        'cash',
        'same_day',
        'Istirahat 1',
        NULL
    );
    v_ord_id2 := (v_res ->> 'id')::uuid;
    PERFORM set_config('request.jwt.claim.sub', v_seller_id::text, true);
    UPDATE public.orders SET payment_status = 'paid' WHERE id = v_ord_id2;
    UPDATE public.orders SET status = 'confirmed' WHERE id = v_ord_id2;
    UPDATE public.orders SET status = 'preparing' WHERE id = v_ord_id2;
    UPDATE public.orders SET status = 'ready' WHERE id = v_ord_id2;
    UPDATE public.orders SET status = 'completed' WHERE id = v_ord_id2;

    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_race;
    IF v_stock <> 6 THEN
        RAISE EXCEPTION 'Scenario 8 FAIL: expected stock=6, got %', v_stock;
    END IF;

    -- =========================================================================
    -- SCENARIO 9: PO Saja (next_day, stock=NULL) independent per calendar date!
    --   Booking 20/20 on v_po_date closes v_po_date, while v_po_date2 still has 20/20!
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.sub', v_buyer1::text, true);
    PERFORM public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_po_quota, 'quantity', 20)),
        'qris',
        'pre_order',
        'Istirahat 1',
        v_po_date::text
    );

    v_po_avail := public.po_slot_availability(v_item_po_quota);
    IF coalesce((v_po_avail -> 'dates' -> v_po_date::text ->> 'remaining')::integer, -1) <> 0
       OR coalesce((v_po_avail -> 'dates' -> v_po_date2::text ->> 'remaining')::integer, -1) <> 20 THEN
        RAISE EXCEPTION 'Scenario 9 FAIL (per-date quota): %', v_po_avail -> 'dates';
    END IF;

    -- =========================================================================
    -- SCENARIO 10: Dual-Bucket Option A (Stok Harian 10, Kuota PO 15)
    --   * Buying 14 PO on v_po_date succeeds AND leaves Today Ready Stock = 10 untouched
    --   * Buying all 10 Ready Stock today makes Ready Stock = 0, yet PO remains 'PO' open for v_po_date2
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.sub', v_buyer1::text, true);
    PERFORM public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_dual, 'quantity', 14)),
        'qris',
        'pre_order',
        'Istirahat 1',
        v_po_date::text
    );

    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_dual;
    IF v_stock <> 10 THEN
        RAISE EXCEPTION 'Scenario 10 FAIL (PO must not deduct today stock): expected stock=10, got %', v_stock;
    END IF;

    PERFORM set_config('request.jwt.claim.sub', v_buyer2::text, true);
    PERFORM public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_dual, 'quantity', 10)),
        'cash',
        'same_day',
        'Istirahat 1',
        NULL
    );

    SELECT * INTO v_inv FROM public.get_catalog_inventory_summary() WHERE menu_item_id = v_item_dual;
    IF v_inv.available_stock <> 0 OR v_inv.inventory_status <> 'PO' OR v_inv.po_remaining <= 0 THEN
        RAISE EXCEPTION 'Scenario 10 FAIL (both item today=0 keeps PO open): avail=%, status=%, po_rem=%',
            v_inv.available_stock, v_inv.inventory_status, v_inv.po_remaining;
    END IF;

    RAISE NOTICE 'ALL_10_DUAL_BUCKET_AND_PO_SCENARIOS_PASSED';
END;
$$;

ROLLBACK;
