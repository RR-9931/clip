-- 飞贴 · 云剪贴板
-- 贴进书斋那个 Supabase 项目（fjfcjimmubfcbtazwosw）的 SQL Editor，按 Run。
--
-- 设计：不靠登入，靠「同步密钥」。
--   手机键盘、Windows 小程序都不方便做 Supabase 登入，所以每台设备只要有同一把
--   密钥（配对码里那串）就能读写。表里只存密钥的 sha256，不存原文。
--   表本身开 RLS、不写 policy、不给 anon/authenticated 碰，只能走下面的函数。

create table if not exists public.clip_items (
  id         bigint generated always as identity primary key,
  room       text        not null,             -- sha256(同步密钥)
  content    text        not null check (length(content) between 1 and 200000),
  device     text,
  created_at timestamptz not null default now()
);
create index if not exists clip_items_room_id on public.clip_items (room, id desc);

alter table public.clip_items enable row level security;
-- 不写 policy：手机/网页直接 select 会被挡，只能用函数
grant select, insert, update, delete on public.clip_items to service_role;

-- 把密钥换成 hash；太短的密钥直接拒绝
create or replace function public.clip_room(p_key text)
returns text language plpgsql immutable as $$
begin
  if p_key is null or length(p_key) < 24 then
    raise exception '同步密钥太短（至少 24 个字）';
  end if;
  return encode(sha256(convert_to(p_key, 'UTF8')), 'hex');
end $$;

-- 上传一条。跟最新那条一模一样就不重复存，直接回旧 id。每个密钥只留最新 300 条。
create or replace function public.clip_push(p_key text, p_content text, p_device text default null)
returns bigint language plpgsql security definer set search_path = public as $$
declare
  v_room text := public.clip_room(p_key);
  v_last record;
  v_id   bigint;
begin
  if p_content is null or length(p_content) = 0 then
    raise exception '内容是空的';
  end if;
  select id, content into v_last from clip_items where room = v_room order by id desc limit 1;
  if found and v_last.content = p_content then
    return v_last.id;
  end if;
  insert into clip_items (room, content, device)
  values (v_room, p_content, left(coalesce(p_device, '?'), 40))
  returning id into v_id;
  delete from clip_items
   where room = v_room
     and id < (select min(id) from (select id from clip_items where room = v_room order by id desc limit 300) t);
  return v_id;
end $$;

-- 拿 p_since 之后的新条目（最新的在前面）。p_since = 0 → 拿最新 p_limit 条
create or replace function public.clip_pull(p_key text, p_since bigint default 0, p_limit int default 60)
returns table (id bigint, content text, device text, created_at timestamptz)
language plpgsql stable security definer set search_path = public as $$
declare v_room text := public.clip_room(p_key);
begin
  return query
    select c.id, c.content, c.device, c.created_at
      from clip_items c
     where c.room = v_room and c.id > coalesce(p_since, 0)
     order by c.id desc
     limit least(greatest(coalesce(p_limit, 60), 1), 300);
end $$;

-- 删一条；p_id = null → 全部清空
create or replace function public.clip_delete(p_key text, p_id bigint default null)
returns int language plpgsql security definer set search_path = public as $$
declare v_room text := public.clip_room(p_key); n int;
begin
  if p_id is null then
    delete from clip_items where room = v_room;
  else
    delete from clip_items where room = v_room and id = p_id;
  end if;
  get diagnostics n = row_count;
  return n;
end $$;

revoke all on function public.clip_room(text)               from public;
revoke all on function public.clip_push(text, text, text)   from public;
revoke all on function public.clip_pull(text, bigint, int)  from public;
revoke all on function public.clip_delete(text, bigint)     from public;
grant execute on function public.clip_room(text)              to anon, authenticated, service_role;
grant execute on function public.clip_push(text, text, text)  to anon, authenticated, service_role;
grant execute on function public.clip_pull(text, bigint, int) to anon, authenticated, service_role;
grant execute on function public.clip_delete(text, bigint)    to anon, authenticated, service_role;

-- 让 /rest/v1/rpc 马上认得新函数
notify pgrst, 'reload schema';
