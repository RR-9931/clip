-- 飞贴 · 第三版：云端只保留 N 天
-- 前提：setup.sql、setup2.sql 已经跑过。可以重复跑。
create or replace function public.clip_prune(p_key text, p_days int)
returns int language plpgsql security definer set search_path = public as $$
declare n int;
begin
  if p_days is null or p_days <= 0 then return 0; end if;     -- 0 = 永久保留
  delete from clip_items
   where room = public.clip_room(p_key)
     and created_at < now() - make_interval(days => least(p_days, 3650));
  get diagnostics n = row_count;
  return n;
end $$;

revoke all on function public.clip_prune(text, int) from public;
grant execute on function public.clip_prune(text, int) to anon, authenticated, service_role;

notify pgrst, 'reload schema';
