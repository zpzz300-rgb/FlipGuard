-- FlipGuard owner + branches, phase 1.
-- Text and numbers only: NO photos or videos ever go to Supabase (free plan stays small).
-- Safe to run again (idempotent).

create extension if not exists pgcrypto with schema extensions;

-- 1) The owner's account (one per Supabase Auth user)
create table if not exists public.accounts (
  id uuid primary key default gen_random_uuid(),
  owner_user uuid not null unique references auth.users(id) on delete cascade,
  name text not null default 'حسابي',
  lock_hash text,                       -- branch lock password (bcrypt)
  created_at timestamptz not null default now()
);

-- 2) Branches (camera phones)
create table if not exists public.nodes (
  id uuid primary key default gen_random_uuid(),
  account_id uuid not null references public.accounts(id) on delete cascade,
  place_name text not null,             -- المحل / المخزن / البيت
  device_model text,
  secret_hash text not null,            -- bcrypt of the branch's own secret
  created_at timestamptz not null default now()
);
create index if not exists nodes_account_idx on public.nodes(account_id);

-- 3) QR pairing codes, valid 10 minutes, single use
create table if not exists public.pairing_codes (
  code text primary key,
  account_id uuid not null references public.accounts(id) on delete cascade,
  place_name text not null,
  expires_at timestamptz not null default now() + interval '10 minutes',
  used boolean not null default false
);

-- 4) Latest status per branch: ONE row each, updated by the heartbeat (does not grow)
create table if not exists public.node_status (
  node_id uuid primary key references public.nodes(id) on delete cascade,
  battery int,
  charging boolean,
  temp_c numeric,
  recording boolean,
  free_mb int,
  last_activity text,
  last_activity_at timestamptz,
  app_version text,
  updated_at timestamptz not null default now()
);

-- Row level security: the owner sees only their own account and branches.
alter table public.accounts      enable row level security;
alter table public.nodes         enable row level security;
alter table public.pairing_codes enable row level security;
alter table public.node_status   enable row level security;

drop policy if exists own_account on public.accounts;
create policy own_account on public.accounts for all to authenticated
  using (owner_user = auth.uid()) with check (owner_user = auth.uid());

drop policy if exists own_nodes on public.nodes;
create policy own_nodes on public.nodes for all to authenticated
  using (account_id in (select id from public.accounts where owner_user = auth.uid()))
  with check (account_id in (select id from public.accounts where owner_user = auth.uid()));

drop policy if exists own_codes on public.pairing_codes;
create policy own_codes on public.pairing_codes for all to authenticated
  using (account_id in (select id from public.accounts where owner_user = auth.uid()))
  with check (account_id in (select id from public.accounts where owner_user = auth.uid()));

drop policy if exists own_status on public.node_status;
create policy own_status on public.node_status for select to authenticated
  using (node_id in (select n.id from public.nodes n join public.accounts a on a.id = n.account_id
                     where a.owner_user = auth.uid()));

-- Live updates of the branch cards in the owner app.
do $$ begin
  alter publication supabase_realtime add table public.node_status;
exception when duplicate_object then null;
end $$;

-- ===== Owner functions (signed-in owner) =====

-- New QR code for a branch place; creates the account on first use.
create or replace function public.create_pairing(p_place text) returns text
language plpgsql security definer set search_path = public, extensions as $$
declare acc uuid; c text;
begin
  if auth.uid() is null then raise exception 'لازم تسجل دخول'; end if;
  select id into acc from accounts where owner_user = auth.uid();
  if acc is null then
    insert into accounts(owner_user) values (auth.uid()) returning id into acc;
  end if;
  c := upper(substr(encode(gen_random_bytes(6), 'hex'), 1, 8));
  insert into pairing_codes(code, account_id, place_name) values (c, acc, left(p_place, 40));
  return c;
end $$;

-- Sets the password that unlocks the branch phones.
create or replace function public.set_lock_password(p_pass text) returns void
language plpgsql security definer set search_path = public, extensions as $$
begin
  if auth.uid() is null then raise exception 'لازم تسجل دخول'; end if;
  if length(coalesce(p_pass, '')) < 4 then raise exception 'الباسورد قصير'; end if;
  update accounts set lock_hash = crypt(p_pass, gen_salt('bf')) where owner_user = auth.uid();
end $$;

-- ===== Branch functions (no login: the branch proves itself with its secret) =====

-- Scanned QR code → new branch. Returns the branch id and its secret (shown once, kept on the phone).
create or replace function public.pair_node(p_code text, p_model text)
returns table(node_id uuid, secret text, place text, account uuid)
language plpgsql security definer set search_path = public, extensions as $$
#variable_conflict use_column
declare pc public.pairing_codes; s text; nid uuid;
begin
  select * into pc from pairing_codes
   where code = upper(trim(p_code)) and not used and expires_at > now()
   for update;
  if pc.code is null then raise exception 'كود الربط غلط أو منتهي'; end if;
  s := encode(gen_random_bytes(24), 'hex');
  insert into nodes(account_id, place_name, device_model, secret_hash)
    values (pc.account_id, pc.place_name, left(p_model, 60), crypt(s, gen_salt('bf')))
    returning id into nid;
  update pairing_codes set used = true where code = pc.code;
  return query select nid, s, pc.place_name, pc.account_id;
end $$;

-- Heartbeat every minute: battery, charger, heat, recording, free space, last activity.
create or replace function public.node_heartbeat(
  p_node uuid, p_secret text, p_battery int, p_charging boolean, p_temp numeric,
  p_recording boolean, p_free_mb int, p_activity text, p_activity_at timestamptz, p_ver text
) returns void
language plpgsql security definer set search_path = public, extensions as $$
begin
  if not exists (select 1 from nodes where id = p_node and secret_hash = crypt(p_secret, secret_hash)) then
    raise exception 'غير مصرح';
  end if;
  insert into node_status as s (node_id, battery, charging, temp_c, recording, free_mb,
                                last_activity, last_activity_at, app_version, updated_at)
  values (p_node, p_battery, p_charging, p_temp, p_recording, p_free_mb,
          left(p_activity, 200), p_activity_at, left(p_ver, 20), now())
  on conflict (node_id) do update set
    battery = excluded.battery, charging = excluded.charging, temp_c = excluded.temp_c,
    recording = excluded.recording, free_mb = excluded.free_mb,
    last_activity = excluded.last_activity, last_activity_at = excluded.last_activity_at,
    app_version = excluded.app_version, updated_at = now();
end $$;

-- Branch lock: checks the owner's password.
create or replace function public.verify_lock(p_node uuid, p_secret text, p_pass text) returns boolean
language sql security definer set search_path = public, extensions as $$
  select exists (
    select 1 from nodes n join accounts a on a.id = n.account_id
    where n.id = p_node and n.secret_hash = crypt(p_secret, n.secret_hash)
      and a.lock_hash is not null and a.lock_hash = crypt(p_pass, a.lock_hash));
$$;

-- Who may call what.
revoke execute on function public.create_pairing(text), public.set_lock_password(text) from public, anon;
grant  execute on function public.create_pairing(text), public.set_lock_password(text) to authenticated;
revoke execute on function public.pair_node(text, text),
  public.node_heartbeat(uuid, text, int, boolean, numeric, boolean, int, text, timestamptz, text),
  public.verify_lock(uuid, text, text) from public;
grant  execute on function public.pair_node(text, text),
  public.node_heartbeat(uuid, text, int, boolean, numeric, boolean, int, text, timestamptz, text),
  public.verify_lock(uuid, text, text) to anon, authenticated;

-- Branches never touch the tables directly.
revoke all on public.accounts, public.nodes, public.pairing_codes, public.node_status from anon;
