-- FlipGuard owner + branches, phase 2: commands, schedules, shared face fingerprints.
-- Text and numbers only: a snapshot/clip command sends its picture to Telegram from the branch;
-- only the short result text comes back here. Face sync carries fingerprints (numbers), never a face photo.
-- Safe to run again (idempotent). Needs phase1.sql.

-- 1) Owner → branch commands
create table if not exists public.node_commands (
  id bigserial primary key,
  node_id uuid not null references public.nodes(id) on delete cascade,
  cmd text not null,                     -- snap | clip | rec_on | rec_off | siren | siren_off | status | preset | lens_flip | flash_on | flash_off | face_snap | rename
  arg text not null default '',
  status text not null default 'pending', -- pending → running → done | failed | expired
  result text,
  created_at timestamptz not null default now(),
  done_at timestamptz
);
create index if not exists node_commands_node_idx on public.node_commands(node_id, status);

-- 2) Per-branch schedule: list of {"t":"HH:MM","p":"open|closed"} (+ on/off). Kept on the branch too.
create table if not exists public.node_schedules (
  node_id uuid primary key references public.nodes(id) on delete cascade,
  plan jsonb not null default '{"on":false,"items":[]}',
  updated_at timestamptz not null default now()
);

-- 3) Named people shared by all branches of an account (fingerprints only).
create sequence if not exists public.face_people_seq;
create table if not exists public.face_people (
  account_id uuid not null references public.accounts(id) on delete cascade,
  gid uuid not null,
  name text not null default '',
  short_name text not null default '',
  alert boolean not null default false,  -- «حذّرني لما يدخل» (the black list)
  embs jsonb not null default '[]',      -- up to 24 fingerprints of 192 numbers
  deleted boolean not null default false,
  rev bigint not null default 0,         -- phone time (ms) of the change: the newest wins
  seq bigint not null default nextval('public.face_people_seq'),
  from_node uuid,
  updated_at timestamptz not null default now(),
  primary key (account_id, gid)
);
create index if not exists face_people_seq_idx on public.face_people(account_id, seq);

alter table public.node_commands  enable row level security;
alter table public.node_schedules enable row level security;
alter table public.face_people    enable row level security;

drop policy if exists own_cmds on public.node_commands;
create policy own_cmds on public.node_commands for select to authenticated
  using (node_id in (select n.id from public.nodes n join public.accounts a on a.id = n.account_id
                     where a.owner_user = auth.uid()));

drop policy if exists own_sched on public.node_schedules;
create policy own_sched on public.node_schedules for select to authenticated
  using (node_id in (select n.id from public.nodes n join public.accounts a on a.id = n.account_id
                     where a.owner_user = auth.uid()));

drop policy if exists own_faces on public.face_people;
create policy own_faces on public.face_people for select to authenticated
  using (account_id in (select id from public.accounts where owner_user = auth.uid()));

-- ===== helpers =====

create or replace function public._node_ok(p_node uuid, p_secret text) returns uuid
language sql stable security definer set search_path = public, extensions as $$
  select account_id from nodes where id = p_node and secret_hash = crypt(p_secret, secret_hash);
$$;

create or replace function public._owns_node(p_node uuid) returns boolean
language sql stable security definer set search_path = public as $$
  select exists (select 1 from nodes n join accounts a on a.id = n.account_id
                 where n.id = p_node and a.owner_user = auth.uid());
$$;

-- ===== owner =====

create or replace function public.send_command(p_node uuid, p_cmd text, p_arg text default '') returns bigint
language plpgsql security definer set search_path = public as $$
declare cid bigint;
begin
  if auth.uid() is null then raise exception 'لازم تسجل دخول'; end if;
  if not _owns_node(p_node) then raise exception 'الفرع ده مش بتاعك'; end if;
  if p_cmd not in ('snap','clip','rec_on','rec_off','siren','siren_off','status','preset','lens_flip','flash_on','flash_off','face_snap','rename','qual_fhd','qual_hd','mode_av','mode_audio','mode_video') then
    raise exception 'أمر مش معروف';
  end if;
  -- keep the table small: a week of history
  delete from node_commands where created_at < now() - interval '7 days';
  insert into node_commands(node_id, cmd, arg) values (p_node, p_cmd, left(coalesce(p_arg, ''), 40))
    returning id into cid;
  return cid;
end $$;

create or replace function public.set_schedule(p_node uuid, p_plan jsonb) returns void
language plpgsql security definer set search_path = public as $$
begin
  if auth.uid() is null then raise exception 'لازم تسجل دخول'; end if;
  if not _owns_node(p_node) then raise exception 'الفرع ده مش بتاعك'; end if;
  if jsonb_typeof(p_plan -> 'items') is distinct from 'array' or jsonb_array_length(p_plan -> 'items') > 24 then
    raise exception 'الجدول مش مظبوط';
  end if;
  insert into node_schedules(node_id, plan, updated_at) values (p_node, p_plan, now())
  on conflict (node_id) do update set plan = excluded.plan, updated_at = now();
end $$;

-- ===== branch =====

-- Every ~10 s: new commands (marked running) + the schedule when it changed since p_plan_at.
create or replace function public.node_poll(p_node uuid, p_secret text, p_plan_at timestamptz default null) returns jsonb
language plpgsql security definer set search_path = public, extensions as $$
declare cmds jsonb; sc node_schedules;
begin
  if _node_ok(p_node, p_secret) is null then raise exception 'غير مصرح'; end if;
  -- an order nobody picked up within 2 minutes is stale (a photo from an hour ago helps nobody)
  update node_commands set status = 'expired', done_at = now()
   where node_id = p_node and status = 'pending' and created_at < now() - interval '2 minutes';
  with taken as (
    update node_commands set status = 'running'
     where node_id = p_node and status = 'pending'
    returning id, cmd, arg, created_at)
  select coalesce(jsonb_agg(jsonb_build_object('id', id, 'cmd', cmd, 'arg', arg, 'at', created_at) order by id), '[]')
    into cmds from taken;
  select * into sc from node_schedules where node_id = p_node;
  return jsonb_build_object(
    'cmds', cmds,
    'plan', case when sc.node_id is not null and (p_plan_at is null or sc.updated_at > p_plan_at) then sc.plan end,
    'plan_at', sc.updated_at);
end $$;

create or replace function public.node_command_done(p_node uuid, p_secret text, p_id bigint, p_ok boolean, p_result text) returns void
language plpgsql security definer set search_path = public, extensions as $$
begin
  if _node_ok(p_node, p_secret) is null then raise exception 'غير مصرح'; end if;
  update node_commands set status = case when p_ok then 'done' else 'failed' end,
         result = left(p_result, 300), done_at = now()
   where id = p_id and node_id = p_node;
end $$;

-- Face fingerprints: push the people changed here (newest change wins), pull what others changed.
create or replace function public.node_faces_push(p_node uuid, p_secret text, p_people jsonb) returns int
language plpgsql security definer set search_path = public, extensions as $$
declare acc uuid; p jsonb; n int := 0;
begin
  acc := _node_ok(p_node, p_secret);
  if acc is null then raise exception 'غير مصرح'; end if;
  if jsonb_typeof(p_people) <> 'array' or jsonb_array_length(p_people) > 50 then raise exception 'كتير'; end if;
  for p in select * from jsonb_array_elements(p_people) loop
    if jsonb_typeof(p -> 'embs') = 'array' and jsonb_array_length(p -> 'embs') > 24 then continue; end if;
    insert into face_people as f (account_id, gid, name, short_name, alert, embs, deleted, rev, from_node, updated_at, seq)
    values (acc, (p ->> 'gid')::uuid, left(coalesce(p ->> 'name', ''), 60), left(coalesce(p ->> 'short', ''), 30),
            coalesce((p ->> 'alert')::boolean, false), coalesce(p -> 'embs', '[]'),
            coalesce((p ->> 'deleted')::boolean, false), coalesce((p ->> 'rev')::bigint, 0), p_node, now(),
            nextval('face_people_seq'))
    on conflict (account_id, gid) do update set
      name = excluded.name, short_name = excluded.short_name, alert = excluded.alert, embs = excluded.embs,
      deleted = excluded.deleted, rev = excluded.rev, from_node = excluded.from_node,
      updated_at = now(), seq = nextval('face_people_seq')
    where f.rev < excluded.rev;
    n := n + 1;
  end loop;
  return n;
end $$;

create or replace function public.node_faces_pull(p_node uuid, p_secret text, p_since bigint) returns jsonb
language plpgsql security definer set search_path = public, extensions as $$
declare acc uuid; rows jsonb;
begin
  acc := _node_ok(p_node, p_secret);
  if acc is null then raise exception 'غير مصرح'; end if;
  select coalesce(jsonb_agg(jsonb_build_object('gid', gid, 'name', name, 'short', short_name, 'alert', alert,
           'embs', embs, 'deleted', deleted, 'rev', rev, 'seq', seq, 'from', from_node) order by seq), '[]')
    into rows
    from (select * from face_people where account_id = acc and seq > coalesce(p_since, 0) order by seq limit 40) x;
  return rows;
end $$;

-- Who may call what.
revoke execute on function public._node_ok(uuid, text), public._owns_node(uuid) from public, anon, authenticated;
revoke execute on function public.send_command(uuid, text, text), public.set_schedule(uuid, jsonb) from public, anon;
grant  execute on function public.send_command(uuid, text, text), public.set_schedule(uuid, jsonb) to authenticated;
revoke execute on function public.node_poll(uuid, text, timestamptz), public.node_command_done(uuid, text, bigint, boolean, text),
  public.node_faces_push(uuid, text, jsonb), public.node_faces_pull(uuid, text, bigint) from public;
grant  execute on function public.node_poll(uuid, text, timestamptz), public.node_command_done(uuid, text, bigint, boolean, text),
  public.node_faces_push(uuid, text, jsonb), public.node_faces_pull(uuid, text, bigint) to anon, authenticated;

revoke all on public.node_commands, public.node_schedules, public.face_people from anon;
revoke all on sequence public.face_people_seq, public.node_commands_id_seq from anon;
