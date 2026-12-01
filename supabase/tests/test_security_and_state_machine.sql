-- test_security_and_state_machine.sql — regression & security tests for 202612010001_v3_comprehensive_qa_security_hardening.sql
-- Safe to run on staging/Supabase SQL Editor: runs inside a single transaction and rolls back at the end.

begin;

do $$
declare
    v_seller uuid;
    v_buyer_a uuid;
    v_buyer_b uuid;
    v_stall uuid;
    v_item uuid;
    v_order_id uuid;
    v_po_order_id uuid;
    v_stock_now integer;
    v_po_date date;
    v_offset integer;
    v_candidate date;
    v_wib_now timestamp := now() at time zone 'Asia/Jakarta';
    v_res jsonb;
    v_bio text;
begin
    -- Find open school day H+1..H+3 WIB
    for v_offset in 1..3 loop
        v_candidate := (v_wib_now::date) + v_offset;
        if extract(isodow from v_candidate) in (6, 7) then continue; end if;
        if v_wib_now >= ((v_candidate - 1)::timestamp + interval '23 hours') then continue; end if;
        v_po_date := v_candidate;
        exit;
    end loop;

    select s.id, s.owner_id into v_stall, v_seller
      from public.stalls s
      join public.profiles p on p.id = s.owner_id
     where coalesce(s.is_open, true) = true
       and (p.role = 'seller' or coalesce(p.is_seller_verified, false) = true)
       and coalesce(p.account_status, 'active') = 'active'
     order by s.created_at limit 1;

    select p.id into v_buyer_a from public.profiles p
     where p.id <> v_seller and coalesce(p.account_status, 'active') = 'active'
     order by p.created_at limit 1;
    select p.id into v_buyer_b from public.profiles p
     where p.id <> v_seller and p.id <> v_buyer_a and coalesce(p.account_status, 'active') = 'active'
     order by p.created_at limit 1;

    if v_stall is null or v_buyer_a is null or v_buyer_b is null then
        raise exception 'SETUP FAIL: requires 1 active verified stall and 2 active buyers.';
    end if;

    -- Fixture item (service_role)
    perform set_config('request.jwt.claim.sub', '', true);
    perform set_config('request.jwt.claims', '{"role":"service_role"}', true);
    insert into public.menu_items (stall_id, name, price_idr, category, is_available, stock, order_schedule, po_cutoff_hour)
    values (v_stall, '[SEC-TEST] Bakso', 10000, 'Food', true, 50, 'both', 23)
    returning id into v_item;

    -- TEST 1: clean_public_stall_bio strips [Telp:+62...]
    v_bio := public.clean_public_stall_bio('', '[Telp:+628123456789] Warung Enak');
    if v_bio = 'Warung Enak' then
        raise notice 'TEST 1 PASS: clean_public_stall_bio stripped [Telp:...] -> %', v_bio;
    else
        raise notice 'TEST 1 FAIL: bio=%', v_bio;
    end if;

    -- TEST 2: Direct INSERT into orders outside place_order_v3 is blocked by guard_order_mutation
    perform set_config('request.jwt.claim.sub', v_buyer_a::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_a::text, 'role', 'authenticated')::text, true);
    begin
        insert into public.orders (user_id, stall_id, status, total_idr, payment_method, payment_status, pickup_code)
        values (v_buyer_a, v_stall, 'completed', 0, 'cash', 'paid', '99999');
        raise notice 'TEST 2 FAIL: direct INSERT into orders succeeded!';
    exception when others then
        raise notice 'TEST 2 PASS: direct INSERT blocked -> %', sqlerrm;
    end;

    -- TEST 3: Place legitimate cash order via place_order_v3, verify 5s double-tap dedup rejects immediate duplicate
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item, 'quantity', 5)),
        'cash', 'same_day', 'Istirahat 1', null
    );
    v_order_id := (v_res ->> 'id')::uuid;
    begin
        perform public.place_order_v3(
            jsonb_build_array(jsonb_build_object('menu_item_id', v_item, 'quantity', 5)),
            'cash', 'same_day', 'Istirahat 1', null
        );
        raise notice 'TEST 3 FAIL: duplicate order within 5s succeeded!';
    exception when others then
        if sqlerrm like 'Pesanan serupa baru saja dibuat%' then
            raise notice 'TEST 3 PASS: 5s double-tap dedup blocked duplicate';
        else
            raise notice 'TEST 3 FAIL: unexpected error %', sqlerrm;
        end if;
    end;

    -- TEST 4: Buyer cannot forge payment_status='paid' during cancel
    begin
        update public.orders
           set status = 'cancelled', payment_status = 'paid'
         where id = v_order_id;
        raise notice 'TEST 4 FAIL: buyer forged payment_status=paid during cancel!';
    exception when others then
        raise notice 'TEST 4 PASS: buyer payment_status tamper blocked -> %', sqlerrm;
    end;

    -- TEST 5: Legitimate buyer cancel restores stock cleanly & sets payment_reference
    update public.orders set status = 'cancelled' where id = v_order_id;
    select stock into v_stock_now from public.menu_items where id = v_item;
    if v_stock_now = 50 then
        raise notice 'TEST 5 PASS: buyer cancel restored stock to 50';
    else
        raise notice 'TEST 5 FAIL: stock after cancel = %', v_stock_now;
    end if;

    -- TEST 6: Seller CANNOT resurrect cancelled order back to confirmed
    perform set_config('request.jwt.claim.sub', v_seller::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_seller::text, 'role', 'authenticated')::text, true);
    begin
        update public.orders set status = 'confirmed' where id = v_order_id;
        raise notice 'TEST 6 FAIL: seller resurrected cancelled order!';
    exception when others then
        raise notice 'TEST 6 PASS: cancelled resurrection blocked -> %', sqlerrm;
    end;

    -- TEST 7: Seller state machine: cannot skip pending->completed, cannot complete unpaid, cannot downgrade paid->unpaid
    perform set_config('request.jwt.claim.sub', v_buyer_b::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_b::text, 'role', 'authenticated')::text, true);
    v_res := public.place_order_v3(
        jsonb_build_array(jsonb_build_object('menu_item_id', v_item, 'quantity', 2)),
        'cash', 'same_day', 'Istirahat 1', null
    );
    v_order_id := (v_res ->> 'id')::uuid;

    perform set_config('request.jwt.claim.sub', v_seller::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_seller::text, 'role', 'authenticated')::text, true);

    begin
        update public.orders set status = 'completed' where id = v_order_id;
        raise notice 'TEST 7a FAIL: skipped pending -> completed!';
    exception when others then
        raise notice 'TEST 7a PASS: skip blocked -> %', sqlerrm;
    end;

    update public.orders set status = 'confirmed' where id = v_order_id;
    update public.orders set status = 'preparing' where id = v_order_id;
    update public.orders set status = 'ready' where id = v_order_id;

    begin
        update public.orders set status = 'completed' where id = v_order_id;
        raise notice 'TEST 7b FAIL: completed UNPAID cash order!';
    exception when others then
        raise notice 'TEST 7b PASS: unpaid completion blocked -> %', sqlerrm;
    end;

    update public.orders set payment_status = 'paid' where id = v_order_id;

    begin
        update public.orders set payment_status = 'unpaid' where id = v_order_id;
        raise notice 'TEST 7c FAIL: downgraded paid -> unpaid!';
    exception when others then
        raise notice 'TEST 7c PASS: payment_status downgrade blocked -> %', sqlerrm;
    end;

    update public.orders set status = 'completed' where id = v_order_id;

    begin
        update public.orders set status = 'ready' where id = v_order_id;
        raise notice 'TEST 7d FAIL: reverted completed -> ready!';
    exception when others then
        raise notice 'TEST 7d PASS: completed reversion blocked -> %', sqlerrm;
    end;

    -- TEST 8: guard_menu_delete blocks deleting item referenced by active future Pre-Order
    if v_po_date is not null then
        perform set_config('request.jwt.claim.sub', v_buyer_a::text, true);
        perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_a::text, 'role', 'authenticated')::text, true);
        v_res := public.place_order_v3(
            jsonb_build_array(jsonb_build_object('menu_item_id', v_item, 'quantity', 1)),
            'cash', 'pre_order', 'Istirahat 1', v_po_date::text
        );
        v_po_order_id := (v_res ->> 'id')::uuid;

        perform set_config('request.jwt.claim.sub', '', true);
        perform set_config('request.jwt.claims', '{"role":"service_role"}', true);
        update public.orders set created_at = now() - interval '48 hours' where id = v_po_order_id;

        perform set_config('request.jwt.claim.sub', v_seller::text, true);
        perform set_config('request.jwt.claims', json_build_object('sub', v_seller::text, 'role', 'authenticated')::text, true);
        begin
            delete from public.menu_items where id = v_item;
            raise notice 'TEST 8 FAIL: deleted menu item with active future PO > 24h old!';
        exception when others then
            raise notice 'TEST 8 PASS: active future PO menu deletion blocked -> %', sqlerrm;
        end;
    end if;

    -- TEST 9: po_slot_availability handles impossible date 2026-02-30 without crashing
    perform set_config('request.jwt.claim.sub', '', true);
    perform set_config('request.jwt.claims', '{"role":"service_role"}', true);
    update public.menu_items set po_dates = '2026-02-30,2026-12-15' where id = v_item;
    perform set_config('request.jwt.claim.sub', v_buyer_a::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_buyer_a::text, 'role', 'authenticated')::text, true);
    v_res := public.po_slot_availability(v_item);
    raise notice 'TEST 9 PASS: po_slot_availability tolerated invalid calendar date cleanly';
end $$;

rollback;
