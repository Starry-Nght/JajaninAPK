-- ============================================================================
-- Migration: 202612030003_v3_fix_guard_order_mutation_wib_date.sql
-- Purpose:
--   1. Replace nonexistent `public.wib_today()` reference in `guard_order_mutation()`
--      with `(now() at time zone 'Asia/Jakarta')::date` so seller status updates
--      (`confirmed`, `preparing`, `ready`, `completed`) work reliably.
--   2. Allow sellers to confirm a paid Pre-Order early while locking preparation
--      (`preparing`, `processing`, `ready`, `completed`) until `pickup_date`.
--   3. Prevent seller tampering with `stock_deducted` outside cancellation.
-- ============================================================================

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
