-- ============================================================================
-- Verification Test Suite: Order Cancellation, Midtrans Rules, Auto-Cancel, Safety
-- Runs inside BEGIN ... ROLLBACK so zero test rows remain in production.
-- ============================================================================
BEGIN;

DO $$
DECLARE
    v_seller_id uuid := gen_random_uuid();
    v_buyer_id uuid := gen_random_uuid();
    v_other_buyer_id uuid := gen_random_uuid();
    v_stall_id uuid := gen_random_uuid();
    v_item_id uuid := gen_random_uuid();
    v_order_paid uuid;
    v_order_cancel_unpaid uuid;
    v_order_autocancel uuid;
    v_order_before_deadline uuid;
    v_order_deny uuid;
    v_order_late_pay uuid;
    v_res jsonb;
    v_stock integer;
    v_order_status text;
    v_pay_status text;
    v_needs_refund boolean;
    v_stock_deducted boolean;
    v_expires_at timestamptz;
    v_chat_thank_count integer;
    v_ledger_status text;
    v_blocked boolean := false;
    v_err text;
    v_gw1 text := 'JJN-TEST-' || substr(replace(gen_random_uuid()::text, '-', ''), 1, 10);
    v_gw_late text := 'JJN-LATE-' || substr(replace(gen_random_uuid()::text, '-', ''), 1, 10);
    v_gw_deny text := 'JJN-DENY-' || substr(replace(gen_random_uuid()::text, '-', ''), 1, 10);
    v_gw_dup text := 'JJN-DUP-' || substr(replace(gen_random_uuid()::text, '-', ''), 1, 10);
BEGIN
    -- Setup auth users & profiles & stall & product (stock = 50)
    INSERT INTO auth.users (id, email, aud, role, created_at, updated_at)
    VALUES
        (v_seller_id, 'test-seller-' || v_seller_id || '@test.local', 'authenticated', 'authenticated', now(), now()),
        (v_buyer_id, 'test-buyer-' || v_buyer_id || '@test.local', 'authenticated', 'authenticated', now(), now()),
        (v_other_buyer_id, 'test-other-' || v_other_buyer_id || '@test.local', 'authenticated', 'authenticated', now(), now());

    INSERT INTO public.profiles (id, email, display_name, role, is_seller_verified, account_status)
    VALUES
        (v_seller_id, 'test-seller-' || v_seller_id || '@test.local', 'Seller Test', 'seller', true, 'active'),
        (v_buyer_id, 'test-buyer-' || v_buyer_id || '@test.local', 'Buyer Test', 'buyer', false, 'active'),
        (v_other_buyer_id, 'test-other-' || v_other_buyer_id || '@test.local', 'Other Test', 'buyer', false, 'active')
    ON CONFLICT (id) DO UPDATE SET role = excluded.role, is_seller_verified = excluded.is_seller_verified, account_status = 'active';

    INSERT INTO public.stalls (id, owner_id, name, location, is_open)
    VALUES (v_stall_id, v_seller_id, 'Warung Cancel Test', 'Kantin Uji', true);

    INSERT INTO public.menu_items (id, stall_id, name, price_idr, category, stock, is_available, order_schedule)
    VALUES (v_item_id, v_stall_id, 'Risoles Test Cancel', 5000, 'Food', 50, true, 'both');

    -- Helper context: act as buyer 1
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_buyer_id::text, 'role', 'authenticated')::text, true);
    PERFORM set_config('request.jwt.claim.sub', v_buyer_id::text, true);
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);

    -- ------------------------------------------------------------------------
    -- TEST 1: QRIS expires_at (~5 minutes) + NO "Terima kasih" chat when unpaid
    -- ------------------------------------------------------------------------
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_id, 'quantity', 5)),
        'qris',
        'same_day',
        'Istirahat 1',
        NULL
    );
    v_order_paid := (v_res ->> 'id')::uuid;

    SELECT expires_at INTO v_expires_at FROM public.orders WHERE id = v_order_paid;
    IF v_expires_at IS NULL OR v_expires_at < now() + interval '4 minutes' OR v_expires_at > now() + interval '6 minutes' THEN
        RAISE EXCEPTION 'FAIL Test 1a: expected QRIS expires_at ~5m, got %', v_expires_at;
    END IF;

    SELECT count(*) INTO v_chat_thank_count
      FROM public.chat_messages m
      JOIN public.conversations c ON c.id = m.conversation_id
     WHERE c.buyer_id = v_buyer_id AND c.seller_id = v_seller_id
       AND m.body ILIKE '%terima kasih atas pembelian%';
    IF v_chat_thank_count <> 0 THEN
        RAISE EXCEPTION 'FAIL Test 1b: thank-you message should NOT be sent on unpaid order';
    END IF;

    -- ------------------------------------------------------------------------
    -- TEST 2: Pay just before deadline + Duplicate Webhooks idempotency + Reject Cancel on Paid Order
    -- ------------------------------------------------------------------------
    -- Act as service role for payment transaction & webhook & test deadline setup
    PERFORM set_config('request.jwt.claim.role', 'service_role', true);
    PERFORM set_config('request.jwt.claims', jsonb_build_object('role', 'service_role')::text, true);

    -- Set deadline 5 seconds from now (just before deadline)
    UPDATE public.orders
       SET expires_at = now() + interval '5 seconds',
           payment_expires_at = now() + interval '5 seconds'
     WHERE id = v_order_paid;
    INSERT INTO public.payment_transactions (
        order_id, provider, environment, gateway_order_id, gross_amount, fee_idr, net_seller_amount, status, expires_at
    ) VALUES (
        v_order_paid, 'midtrans', 'sandbox', v_gw1, 26000, 1000, 25000, 'pending', now() + interval '5 seconds'
    );

    -- First settlement webhook
    v_res := public.finalize_gateway_payment(v_gw1, 'TX-PAID-1', '{"transaction_status":"settlement"}'::jsonb);
    IF (v_res ->> 'ok')::boolean IS NOT TRUE OR (v_res ->> 'payment_status') <> 'paid' THEN
        RAISE EXCEPTION 'FAIL Test 2a: payment before deadline failed: %', v_res;
    END IF;

    -- Duplicate webhook must be idempotent and not process twice
    v_res := public.finalize_gateway_payment(v_gw1, 'TX-PAID-1', '{"transaction_status":"settlement"}'::jsonb);
    IF (v_res ->> 'idempotent')::boolean IS NOT TRUE OR (v_res ->> 'already_paid')::boolean IS NOT TRUE THEN
        RAISE EXCEPTION 'FAIL Test 2b: duplicate webhook was not idempotent: %', v_res;
    END IF;

    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_id;
    IF v_stock <> 45 THEN
        RAISE EXCEPTION 'FAIL Test 2c: expected stock 45 after single settlement of 5, got %', v_stock;
    END IF;

    -- Try cancelling the PAID order as buyer -> MUST BE REJECTED
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_buyer_id::text, 'role', 'authenticated')::text, true);
    PERFORM set_config('request.jwt.claim.sub', v_buyer_id::text, true);
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);

    v_blocked := false;
    BEGIN
        PERFORM public.buyer_cancel_order(v_order_paid);
    EXCEPTION WHEN OTHERS THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL Test 2d: cancelling a PAID order was NOT rejected by buyer_cancel_order';
    END IF;

    -- Also test direct UPDATE on orders for PAID order -> MUST BE REJECTED by guard_order_mutation
    v_blocked := false;
    BEGIN
        UPDATE public.orders SET status = 'cancelled' WHERE id = v_order_paid;
    EXCEPTION WHEN OTHERS THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL Test 2e: direct UPDATE cancel on PAID order was NOT rejected by trigger';
    END IF;

    -- ------------------------------------------------------------------------
    -- TEST 3: Ownership check (other buyer CANNOT cancel buyer 1's unpaid order)
    -- ------------------------------------------------------------------------
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_id, 'quantity', 4)),
        'qris',
        'same_day',
        'Istirahat 1',
        NULL
    );
    v_order_cancel_unpaid := (v_res ->> 'id')::uuid;

    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_other_buyer_id::text, 'role', 'authenticated')::text, true);
    PERFORM set_config('request.jwt.claim.sub', v_other_buyer_id::text, true);
    v_blocked := false;
    BEGIN
        PERFORM public.buyer_cancel_order(v_order_cancel_unpaid);
    EXCEPTION WHEN OTHERS THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL Test 3a: non-owner could cancel someone else order';
    END IF;

    -- Owner cancels unpaid order -> stock restored ONCE, idempotent on retry
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_buyer_id::text, 'role', 'authenticated')::text, true);
    PERFORM set_config('request.jwt.claim.sub', v_buyer_id::text, true);

    v_res := public.buyer_cancel_order(v_order_cancel_unpaid);
    IF (v_res ->> 'status') <> 'cancelled' OR (v_res ->> 'stock_restored')::boolean IS NOT TRUE THEN
        RAISE EXCEPTION 'FAIL Test 3b: owner cancel failed: %', v_res;
    END IF;
    v_res := public.buyer_cancel_order(v_order_cancel_unpaid);
    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_id;
    IF v_stock <> 45 THEN
        RAISE EXCEPTION 'FAIL Test 3c: stock expected 45 after cancel + idempotent retry, got %', v_stock;
    END IF;

    -- ------------------------------------------------------------------------
    -- TEST 4: Auto-cancel after deadline + stock released ONLY ONCE
    -- ------------------------------------------------------------------------
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_id, 'quantity', 6)),
        'qris',
        'same_day',
        'Istirahat 2',
        NULL
    );
    v_order_autocancel := (v_res ->> 'id')::uuid;

    PERFORM set_config('request.jwt.claim.role', 'service_role', true);
    PERFORM set_config('request.jwt.claims', jsonb_build_object('role', 'service_role')::text, true);

    UPDATE public.orders
       SET expires_at = now() - interval '2 minutes',
           payment_expires_at = now() - interval '2 minutes'
     WHERE id = v_order_autocancel;

    v_res := public.expire_order_atomic(v_order_autocancel);
    IF (v_res ->> 'status') <> 'cancelled' OR (v_res ->> 'stock_restored')::boolean IS NOT TRUE THEN
        RAISE EXCEPTION 'FAIL Test 4a: auto-cancel failed: %', v_res;
    END IF;
    -- Calling expire_order_atomic a second time MUST NOT restore stock twice
    v_res := public.expire_order_atomic(v_order_autocancel);
    SELECT stock, status INTO v_stock, v_order_status FROM public.menu_items mi, public.orders o WHERE mi.id = v_item_id AND o.id = v_order_autocancel;
    IF v_stock <> 45 OR v_order_status <> 'cancelled' THEN
        RAISE EXCEPTION 'FAIL Test 4b: expected stock=45 & cancelled, got stock=% status=%', v_stock, v_order_status;
    END IF;

    -- ------------------------------------------------------------------------
    -- TEST 5: Midtrans 'deny' before deadline allows retry (stays pending!)
    -- ------------------------------------------------------------------------
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_buyer_id::text, 'role', 'authenticated')::text, true);
    PERFORM set_config('request.jwt.claim.sub', v_buyer_id::text, true);
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);

    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item_id, 'quantity', 3)),
        'qris',
        'same_day',
        'Istirahat 1',
        NULL
    );
    v_order_deny := (v_res ->> 'id')::uuid;

    PERFORM set_config('request.jwt.claim.role', 'service_role', true);
    PERFORM set_config('request.jwt.claims', jsonb_build_object('role', 'service_role')::text, true);
    INSERT INTO public.payment_transactions (
        order_id, provider, environment, gateway_order_id, gross_amount, fee_idr, net_seller_amount, status, expires_at
    ) VALUES (
        v_order_deny, 'midtrans', 'sandbox', v_gw_deny, 16000, 1000, 15000, 'pending', now() + interval '23 hours'
    );

    v_res := public.expire_gateway_payment(v_gw_deny, 'deny', '{"transaction_status":"deny"}'::jsonb);
    SELECT status, payment_status, stock_deducted INTO v_order_status, v_pay_status, v_stock_deducted FROM public.orders WHERE id = v_order_deny;
    IF (v_res ->> 'can_retry')::boolean IS NOT TRUE OR v_order_status <> 'pending' OR v_pay_status <> 'rejected' OR NOT v_stock_deducted THEN
        RAISE EXCEPTION 'FAIL Test 5: deny before deadline should keep order pending & allow retry: res=% st=% pay=%', v_res, v_order_status, v_pay_status;
    END IF;

    -- ------------------------------------------------------------------------
    -- TEST 6: Payment arriving for CANCELLED order -> flag needs_refund=true, NO delivery, NO stock deduction
    -- ------------------------------------------------------------------------
    INSERT INTO public.payment_transactions (
        order_id, provider, environment, gateway_order_id, gross_amount, fee_idr, net_seller_amount, status, expires_at
    ) VALUES (
        v_order_autocancel, 'midtrans', 'sandbox', v_gw_late, 31000, 1000, 30000, 'expired', now() - interval '1 minute'
    );
    v_res := public.finalize_gateway_payment(v_gw_late, 'TX-LATE-1', '{"transaction_status":"settlement"}'::jsonb);
    SELECT status, payment_status, needs_refund, stock_deducted INTO v_order_status, v_pay_status, v_needs_refund, v_stock_deducted
      FROM public.orders WHERE id = v_order_autocancel;
    SELECT status INTO v_ledger_status FROM public.seller_ledger WHERE order_id = v_order_autocancel;
    SELECT stock INTO v_stock FROM public.menu_items WHERE id = v_item_id;

    IF v_order_status <> 'cancelled' OR v_needs_refund IS NOT TRUE OR v_stock_deducted IS TRUE OR v_ledger_status <> 'reversed' THEN
        RAISE EXCEPTION 'FAIL Test 6: late payment on cancelled order failed: status=% needs_refund=% deducted=% ledger=%',
            v_order_status, v_needs_refund, v_stock_deducted, v_ledger_status;
    END IF;
    -- Stock before Test 5 was 45 - 3 = 42; Test 6 must NOT deduct 6!
    IF v_stock <> 42 THEN
        RAISE EXCEPTION 'FAIL Test 6b: expected stock 42 (not deducted for cancelled order), got %', v_stock;
    END IF;

    RAISE NOTICE 'ALL 6 SQL VERIFICATION SCENARIOS PASSED PERFECTLY! Final stock=%', v_stock;
END;
$$;

ROLLBACK;
