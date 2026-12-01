-- =============================================================================
-- Migration: 202612010002_v3_maintenance_mode.sql
-- Developer Server Shutdown / Maintenance Mode with custom caution message.
-- Additive & idempotent.
-- =============================================================================

create table if not exists public.app_maintenance (
    id integer primary key default 1 check (id = 1),
    is_active boolean not null default false,
    title text not null default 'Aplikasi Sedang Pemeliharaan',
    message text not null default 'Maaf, aplikasi sedang dalam pemeliharaan. Silakan coba lagi beberapa saat lagi.',
    updated_by uuid references auth.users(id) on delete set null,
    updated_at timestamptz not null default now()
);

insert into public.app_maintenance (id, is_active, title, message)
values (
    1,
    false,
    'Aplikasi Sedang Pemeliharaan',
    'Maaf, aplikasi sedang dalam pemeliharaan. Silakan coba lagi beberapa saat lagi.'
)
on conflict (id) do nothing;

alter table public.app_maintenance enable row level security;

revoke all on table public.app_maintenance from public, anon, authenticated;
grant select on table public.app_maintenance to anon, authenticated;

do $$
begin
    if not exists (
        select 1
        from pg_policies
        where schemaname = 'public'
          and tablename = 'app_maintenance'
          and policyname = 'App maintenance public read'
    ) then
        create policy "App maintenance public read"
        on public.app_maintenance
        for select
        to anon, authenticated
        using (true);
    end if;

    if not exists (
        select 1
        from pg_publication_tables
        where pubname = 'supabase_realtime'
          and schemaname = 'public'
          and tablename = 'app_maintenance'
    ) then
        alter publication supabase_realtime add table public.app_maintenance;
    end if;
end;
$$;

create or replace function public.is_maintenance_active()
returns boolean
language sql
stable
security definer
set search_path = public
as $function$
    select coalesce((select is_active from public.app_maintenance where id = 1), false);
$function$;

create or replace function public.get_app_maintenance()
returns jsonb
language sql
stable
security definer
set search_path = public
as $function$
    select coalesce(
        (
            select jsonb_build_object(
                'is_active', m.is_active,
                'title', m.title,
                'message', m.message,
                'updated_at', m.updated_at
            )
            from public.app_maintenance m
            where m.id = 1
        ),
        jsonb_build_object(
            'is_active', false,
            'title', 'Aplikasi Sedang Pemeliharaan',
            'message', 'Maaf, aplikasi sedang dalam pemeliharaan. Silakan coba lagi beberapa saat lagi.',
            'updated_at', now()
        )
    );
$function$;

create or replace function public.set_app_maintenance(
    p_is_active boolean,
    p_title text default null,
    p_message text default null
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $function$
declare
    v_title text;
    v_message text;
    v_row public.app_maintenance%rowtype;
begin
    if not public.is_developer() then
        raise exception 'Hanya developer yang dapat mengubah mode pemeliharaan server.'
            using errcode = '42501';
    end if;

    v_title := left(coalesce(nullif(btrim(p_title), ''), 'Aplikasi Sedang Pemeliharaan'), 80);
    v_message := left(
        coalesce(
            nullif(btrim(p_message), ''),
            'Maaf, aplikasi sedang dalam pemeliharaan. Silakan coba lagi beberapa saat lagi.'
        ),
        400
    );

    insert into public.app_maintenance (id, is_active, title, message, updated_by, updated_at)
    values (1, coalesce(p_is_active, false), v_title, v_message, auth.uid(), now())
    on conflict (id) do update
    set is_active = excluded.is_active,
        title = excluded.title,
        message = excluded.message,
        updated_by = excluded.updated_by,
        updated_at = excluded.updated_at
    returning * into v_row;

    return jsonb_build_object(
        'is_active', v_row.is_active,
        'title', v_row.title,
        'message', v_row.message,
        'updated_at', v_row.updated_at
    );
end;
$function$;

revoke all on function public.is_maintenance_active() from public;
grant execute on function public.is_maintenance_active() to anon, authenticated;

revoke all on function public.get_app_maintenance() from public;
grant execute on function public.get_app_maintenance() to anon, authenticated;

revoke all on function public.set_app_maintenance(boolean, text, text) from public;
grant execute on function public.set_app_maintenance(boolean, text, text) to authenticated;

create or replace function public.guard_maintenance_mode_on_order()
returns trigger
language plpgsql
security definer
set search_path = public
as $function$
declare
    v_msg text;
begin
    if public.is_maintenance_active() and not public.is_developer() then
        select m.message into v_msg from public.app_maintenance m where m.id = 1;
        raise exception '%', coalesce(nullif(btrim(v_msg), ''), 'Aplikasi sedang dalam pemeliharaan. Pesanan ditutup sementara.')
            using errcode = 'P0001';
    end if;
    return new;
end;
$function$;

create or replace trigger trg_orders_guard_maintenance
before insert on public.orders
for each row
execute function public.guard_maintenance_mode_on_order();
