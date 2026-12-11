-- FlipGuard: each branch tells its owner its live-view link (text only; the video itself goes
-- phone → viewer directly over WebRTC, never through Supabase). Safe to run again.

alter table public.node_status add column if not exists live_url text;

create or replace function public.node_set_live(p_node uuid, p_secret text, p_url text) returns void
language plpgsql security definer set search_path = public, extensions as $$
begin
  if _node_ok(p_node, p_secret) is null then raise exception 'غير مصرح'; end if;
  if p_url is not null and p_url <> '' and p_url not like 'https://%' then raise exception 'لينك غلط'; end if;
  insert into node_status(node_id, live_url, updated_at) values (p_node, nullif(left(p_url, 400), ''), now())
  on conflict (node_id) do update set live_url = excluded.live_url;
end $$;

revoke execute on function public.node_set_live(uuid, text, text) from public;
grant  execute on function public.node_set_live(uuid, text, text) to anon, authenticated;
