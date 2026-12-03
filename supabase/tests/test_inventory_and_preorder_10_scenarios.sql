-- ============================================================================
-- Mandatory 10-Scenario Real-Time Inventory & Pre-Order DB Test Suite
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
    v_item_main uuid;
    v_item_race uuid;
    v_item_po_quota uuid;
    v_item_shared uuid;
    v_res jsonb;
    v_ord_id uuid;
    v_ord_id2 uuid;
    v_stock integer;
    v_inv record;
    v_po_avail jsonb;
    v_err text;
    v_caught boolean;
BEGIN
    -- Pick an existing active verified stall & 2 active non-owner buyers for realistic FK testing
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

    -- Pick next open weekday (at least 2 days ahead to avoid H-1 cutoff)
    v_po_date := v_wib_date + 2;
    WHILE extract(isodow from v_po_date) IN (6, 7) LOOP
        v_po_date := v_po_date + 1;
    END LOOP;

    -- Helper: create test menu items as service_role
    PERFORM set_config('request.jwt.claim.role', 'service_role', true);
    PERFORM set_config('request.jwt.claim.sub', '', true);

    INSERT INTO public.menu_items (stall_id, name, category, price_idr, is_available, stock, order_schedule, po_dates, po_cutoff_hour)
    VALUES (v_stall_id, '__TEST_INV_MAIN__', 'Food', 10000, true, 80, 'both', v_po_date::text, 23)
    RETURNING id INTO v_item_main;

    INSERT INTO public.menu_items (stall_id, name, category, price_idr, is_available, stock, order_schedule, po_dates, po_cutoff_hour)
    VALUES (v_stall_id, '__TEST_INV_RACE__', 'Food', 10000, true, 10, 'both', v_po_date::text, 23)
    RETURNING id INTO v_item_race;

    INSERT INTO public.menu_items (stall_id, name, category, price_idr, is_available, stock, order_schedule, po_dates, po_cutoff_hour, po_daily_quota)
    VALUES (v_stall_id, '__TEST_INV_PO_QUOTA__', 'Food', 10000, true, 50, 'next_day', v_po_date::text, 23, 20)
    RETURNING id INTO v_item_po_quota;

    INSERT INTO public.menu_items (stall_id, name, category, price_idr, is_available, stock, order_schedule, po_dates, po_cutoff_hour)
    VALUES (v_stall_id, '__TEST_INV_SHARED__', 'Food', 10000, true, 20, 'both', v_po_date::text, 23)
    RETURNING id INTO v_item_shared;

    -- =========================================================================
    -- SCENARIO 1: Stok 80, Buyer A PO 40 & bayar lunas -> stok 40, total 80, sold 40, reserved 0
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM set_config('request.jwt.claim.sub', v_buyer1::text, true);

    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_main, 'quantity', 40)),
        'qris',
        'pre_order',
        'Istirahat 1',
        v_po_date::text
    );
    v_ord_id := (v_res ->> 'id')::uuid;

    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_main;
    IF v_stock <> 40 THEN
        RAISE EXCEPTION 'Scenario 1 FAIL (reserve): expected stock=40, got %', v_stock;
    END IF;

    -- Check seller inventory while unpaid (reserved=40, sold=0, available=40, total=80)
    PERFORM set_config('request.jwt.claim.sub', v_seller_id::text, true);
    SELECT * INTO v_inv FROM public.get_seller_inventory_summary() WHERE menu_item_id = v_item_main;
    IF v_inv.total_stock <> 80 OR v_inv.available_stock <> 40 OR v_inv.reserved_stock <> 40 OR v_inv.sold_stock <> 0 THEN
        RAISE EXCEPTION 'Scenario 1 FAIL (reserved inv): got total=%, avail=%, res=%, sold=%',
            v_inv.total_stock, v_inv.available_stock, v_inv.reserved_stock, v_inv.sold_stock;
    END IF;

    -- Simulate Midtrans payment settlement
    PERFORM set_config('request.jwt.claim.role', 'service_role', true);
    PERFORM set_config('request.jwt.claim.sub', '', true);
    INSERT INTO public.payment_transactions (order_id, provider, environment, gateway_order_id, payment_channel, gross_amount, fee_idr, net_seller_amount, status)
    VALUES (v_ord_id, 'midtrans', 'sandbox', 'TEST-GW-1-' || v_ord_id::text, 'snap', 401000, 1000, 400000, 'pending');

    v_res := public.finalize_gateway_payment('TEST-GW-1-' || v_ord_id::text, 'TX-1', '{"transaction_status":"settlement"}'::jsonb);
    IF coalesce((v_res ->> 'ok')::boolean, false) <> true THEN
        RAISE EXCEPTION 'Scenario 1 FAIL (finalize): %', v_res;
    END IF;

    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_main;
    IF v_stock <> 40 THEN
        RAISE EXCEPTION 'Scenario 1 FAIL (post-paid): expected stock=40, got %', v_stock;
    END IF;

    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM set_config('request.jwt.claim.sub', v_seller_id::text, true);
    SELECT * INTO v_inv FROM public.get_seller_inventory_summary() WHERE menu_item_id = v_item_main;
    IF v_inv.total_stock <> 80 OR v_inv.available_stock <> 40 OR v_inv.reserved_stock <> 0 OR v_inv.sold_stock <> 40 THEN
        RAISE EXCEPTION 'Scenario 1 FAIL (paid inv): got total=%, avail=%, res=%, sold=%',
            v_inv.total_stock, v_inv.available_stock, v_inv.reserved_stock, v_inv.sold_stock;
    END IF;

    -- =========================================================================
    -- SCENARIO 2: Stok 40, Buyer B PO 50 -> DITOLAK
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM set_config('request.jwt.claim.sub', v_buyer2::text, true);
    v_caught := false;
    BEGIN
        PERFORM public.place_order_v3(
            jsonb_build_array(jsonb_build_object('menu_item_id', v_item_main, 'quantity', 50)),
            'qris',
            'pre_order',
            'Istirahat 1',
            v_po_date::text
        );
    EXCEPTION WHEN OTHERS THEN
        v_caught := true;
        v_err := SQLERRM;
    END;
    IF NOT v_caught OR v_err NOT ILIKE '%Stok%tidak mencukupi%' THEN
        RAISE EXCEPTION 'Scenario 2 FAIL: expected insufficient stock rejection, caught=%, err=%', v_caught, v_err;
    END IF;

    -- =========================================================================
    -- SCENARIO 3: Stok 10, Buyer A beli 7 & Buyer B beli 5 -> hanya transaksi valid berhasil (sisa 3)
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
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
    -- SCENARIO 4: Pembayaran 'deny' sebelum deadline mengizinkan retry; 'expire' melepas reservasi (3 -> 10)
    -- =========================================================================
    v_ord_id2 := (v_res ->> 'id')::uuid;
    PERFORM set_config('request.jwt.claim.role', 'service_role', true);
    PERFORM set_config('request.jwt.claim.sub', '', true);
    INSERT INTO public.payment_transactions (order_id, provider, environment, gateway_order_id, payment_channel, gross_amount, fee_idr, net_seller_amount, status, expires_at)
    VALUES (v_ord_id2, 'midtrans', 'sandbox', 'TEST-GW-4-' || v_ord_id2::text, 'snap', 71000, 1000, 70000, 'pending', now() + interval '23 hours');

    v_res := public.expire_gateway_payment('TEST-GW-4-' || v_ord_id2::text, 'deny', '{"transaction_status":"deny"}'::jsonb);
    IF coalesce((v_res ->> 'can_retry')::boolean, false) <> true THEN
        RAISE EXCEPTION 'Scenario 4 FAIL (deny retry): expected can_retry=true before deadline, got %', v_res;
    END IF;

    v_res := public.expire_gateway_payment('TEST-GW-4-' || v_ord_id2::text, 'expire', '{"transaction_status":"expire"}'::jsonb);
    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_race;
    IF v_stock <> 10 THEN
        RAISE EXCEPTION 'Scenario 4 FAIL (expire): expected stock restored to 10 after expiry, got %', v_stock;
    END IF;

    -- =========================================================================
    -- SCENARIO 5: Webhook pembayaran dikirim 2x -> stok hanya berkurang sekali
    -- =========================================================================
    v_res := public.finalize_gateway_payment('TEST-GW-1-' || v_ord_id::text, 'TX-1', '{"transaction_status":"settlement"}'::jsonb);
    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_main;
    IF coalesce((v_res ->> 'idempotent')::boolean, false) <> true OR v_stock <> 40 THEN
        RAISE EXCEPTION 'Scenario 5 FAIL: expected idempotent=true and stock=40, res=%, stock=%', v_res, v_stock;
    END IF;

    -- =========================================================================
    -- SCENARIO 6 & 7: Stok mencapai 0 -> HABIS otomatis; Seller tambah stok -> HABIS hilang
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM set_config('request.jwt.claim.sub', v_buyer2::text, true);
    PERFORM public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_main, 'quantity', 40)),
        'cash',
        'same_day',
        'Istirahat 1',
        NULL
    );

    SELECT * INTO v_inv FROM public.get_catalog_inventory_summary() WHERE menu_item_id = v_item_main;
    IF v_inv.available_stock <> 0 OR v_inv.inventory_status <> 'HABIS' THEN
        RAISE EXCEPTION 'Scenario 6 FAIL: expected available=0 & status=HABIS, got avail=%, status=%', v_inv.available_stock, v_inv.inventory_status;
    END IF;

    -- Seller restocks to 25 -> HABIS disappears automatically
    PERFORM set_config('request.jwt.claim.sub', v_seller_id::text, true);
    UPDATE public.menu_items SET stock = 25 WHERE id = v_item_main;

    SELECT * INTO v_inv FROM public.get_catalog_inventory_summary() WHERE menu_item_id = v_item_main;
    IF v_inv.available_stock <> 25 OR v_inv.inventory_status <> 'TERSEDIA' THEN
        RAISE EXCEPTION 'Scenario 7 FAIL: expected available=25 & status=TERSEDIA after restock, got avail=%, status=%', v_inv.available_stock, v_inv.inventory_status;
    END IF;

    -- =========================================================================
    -- SCENARIO 8: Paid order transitions pending -> confirmed -> preparing -> ready -> completed -> stock unchanged
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM set_config('request.jwt.claim.sub', v_buyer1::text, true);
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_race, 'quantity', 4)),
        'cash',
        'same_day',
        'Istirahat 1',
        NULL
    );
    v_ord_id2 := (v_res ->> 'id')::uuid;
    -- Stock is now 6 (10 - 4)
    PERFORM set_config('request.jwt.claim.sub', v_seller_id::text, true);
    UPDATE public.orders SET payment_status = 'paid' WHERE id = v_ord_id2;
    UPDATE public.orders SET status = 'confirmed' WHERE id = v_ord_id2;
    UPDATE public.orders SET status = 'preparing' WHERE id = v_ord_id2;
    UPDATE public.orders SET status = 'ready' WHERE id = v_ord_id2;
    UPDATE public.orders SET status = 'completed' WHERE id = v_ord_id2;

    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_race;
    IF v_stock <> 6 THEN
        RAISE EXCEPTION 'Scenario 8 FAIL: expected stock=6 unchanged across transitions, got %', v_stock;
    END IF;

    -- =========================================================================
    -- SCENARIO 9: PO mencapai kuota maksimum (20/20) -> PO otomatis ditutup (KUOTA_PO_HABIS) & tolak order baru
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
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
       OR coalesce((v_po_avail -> 'dates' -> v_po_date::text ->> 'closed')::boolean, false) <> true THEN
        RAISE EXCEPTION 'Scenario 9 FAIL (slot): expected remaining=0 & closed=true, got %', v_po_avail -> 'dates' -> v_po_date::text;
    END IF;

    SELECT * INTO v_inv FROM public.get_catalog_inventory_summary() WHERE menu_item_id = v_item_po_quota;
    IF v_inv.inventory_status <> 'KUOTA_PO_HABIS' OR v_inv.po_remaining <> 0 THEN
        RAISE EXCEPTION 'Scenario 9 FAIL (catalog): expected KUOTA_PO_HABIS & po_remaining=0, got status=%, rem=%', v_inv.inventory_status, v_inv.po_remaining;
    END IF;

    PERFORM set_config('request.jwt.claim.sub', v_buyer2::text, true);
    v_caught := false;
    BEGIN
        PERFORM public.place_order_v3(
            jsonb_build_array(jsonb_build_object('menu_item_id', v_item_po_quota, 'quantity', 1)),
            'qris',
            'pre_order',
            'Istirahat 1',
            v_po_date::text
        );
    EXCEPTION WHEN OTHERS THEN
        v_caught := true;
    END;
    IF NOT v_caught THEN
        RAISE EXCEPTION 'Scenario 9 FAIL: expected PO order rejected when quota full';
    END IF;

    -- =========================================================================
    -- SCENARIO 10: Regular (same_day) & PO share same physical inventory (20 -> regular 12 -> PO 10 rejected -> PO 8 ok -> HABIS)
    -- =========================================================================
    PERFORM set_config('request.jwt.claim.sub', v_buyer1::text, true);
    PERFORM public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_shared, 'quantity', 12)),
        'cash',
        'same_day',
        'Istirahat 1',
        NULL
    );

    PERFORM set_config('request.jwt.claim.sub', v_buyer2::text, true);
    v_caught := false;
    BEGIN
        PERFORM public.place_order_v3(
            jsonb_build_array(jsonb_build_object('menu_item_id', v_item_shared, 'quantity', 10)),
            'qris',
            'pre_order',
            'Istirahat 1',
            v_po_date::text
        );
    EXCEPTION WHEN OTHERS THEN
        v_caught := true;
    END;
    IF NOT v_caught THEN
        RAISE EXCEPTION 'Scenario 10 FAIL: PO 10 should be rejected when shared stock remaining is 8';
    END IF;

    PERFORM public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_shared, 'quantity', 8)),
        'qris',
        'pre_order',
        'Istirahat 1',
        v_po_date::text
    );

    SELECT * INTO v_inv FROM public.get_catalog_inventory_summary() WHERE menu_item_id = v_item_shared;
    IF v_inv.available_stock <> 0 OR v_inv.inventory_status <> 'HABIS' THEN
        RAISE EXCEPTION 'Scenario 10 FAIL: expected shared stock=0 & HABIS, got avail=%, status=%', v_inv.available_stock, v_inv.inventory_status;
    END IF;

    RAISE NOTICE 'ALL_10_INVENTORY_AND_PREORDER_DB_SCENARIOS_PASSED';
END;
$$;

ROLLBACK;
