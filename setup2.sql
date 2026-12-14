-- 飞贴 · 第二版：图片 + 词库/快捷短语云同步
-- 前提：setup.sql 已经跑过。这个可以重复跑，不会坏。
-- 贴进书斋那个 Supabase 项目的 SQL Editor → Run。

-- ---------- 图片 ----------
alter table public.clip_items add column if not exists kind text not null default 'text';  -- 'text' | 'image'
alter table public.clip_items add column if not exists meta text;                          -- 图片：'1200×800 · 240KB'

create table if not exists public.clip_blobs (
  item_id bigint primary key references public.clip_items(id) on delete cascade,
  mime    text not null,
  data    text not null check (length(data) <= 9000000)   -- base64，约 6.5MB 以内
);
alter table public.clip_blobs enable row level security;
grant select, insert, update, delete on public.clip_blobs to service_role;

-- 只留最新 300 条，图片只留最新 40 张
create or replace function public.clip_trim(p_room text)
returns void language plpgsql security definer set search_path = public as $$
begin
  delete from clip_items
   where room = p_room
     and id < (select min(id) from (select id from clip_items where room = p_room order by id desc limit 300) t);
  delete from clip_items
   where room = p_room and kind = 'image'
     and id < (select min(id) from (select id from clip_items where room = p_room and kind = 'image' order by id desc limit 40) t);
end $$;
revoke all on function public.clip_trim(text) from public;

-- 文字上传（改成也用 clip_trim）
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
  select id, content, kind into v_last from clip_items where room = v_room order by id desc limit 1;
  if found and v_last.kind = 'text' and v_last.content = p_content then
    return v_last.id;
  end if;
  insert into clip_items (room, content, device)
  values (v_room, p_content, left(coalesce(p_device, '?'), 40))
  returning id into v_id;
  perform public.clip_trim(v_room);
  return v_id;
end $$;

-- 图片上传
create or replace function public.clip_push_image(p_key text, p_data text, p_mime text, p_meta text, p_device text default null)
returns bigint language plpgsql security definer set search_path = public as $$
declare
  v_room text := public.clip_room(p_key);
  v_id   bigint;
begin
  if p_mime not in ('image/jpeg', 'image/png', 'image/gif', 'image/webp') then
    raise exception '不支持的图片格式 %', p_mime;
  end if;
  if p_data is null or length(p_data) < 16 then
    raise exception '图片是空的';
  end if;
  insert into clip_items (room, content, device, kind, meta)
  values (v_room, '[图片] ' || coalesce(p_meta, ''), left(coalesce(p_device, '?'), 40), 'image', left(p_meta, 60))
  returning id into v_id;
  insert into clip_blobs (item_id, mime, data) values (v_id, p_mime, p_data);
  perform public.clip_trim(v_room);
  return v_id;
end $$;

-- 拿图片内容
create or replace function public.clip_blob(p_key text, p_id bigint)
returns table (mime text, data text)
language plpgsql stable security definer set search_path = public as $$
declare v_room text := public.clip_room(p_key);
begin
  return query
    select b.mime, b.data from clip_blobs b join clip_items c on c.id = b.item_id
     where c.room = v_room and c.id = p_id;
end $$;

-- clip_pull 多回传 kind / meta（回传栏位变了，要先 drop）
drop function if exists public.clip_pull(text, bigint, int);
create function public.clip_pull(p_key text, p_since bigint default 0, p_limit int default 60)
returns table (id bigint, content text, device text, created_at timestamptz, kind text, meta text)
language plpgsql stable security definer set search_path = public as $$
declare v_room text := public.clip_room(p_key);
begin
  return query
    select c.id, c.content, c.device, c.created_at, c.kind, c.meta
      from clip_items c
     where c.room = v_room and c.id > coalesce(p_since, 0)
     order by c.id desc
     limit least(greatest(coalesce(p_limit, 60), 1), 300);
end $$;

-- ---------- 词库 / 快捷短语 / emoji 常用（key-value） ----------
create table if not exists public.clip_kv (
  room       text not null,
  k          text not null,
  v          text not null check (length(v) <= 6000000),
  updated_at timestamptz not null default now(),
  primary key (room, k)
);
alter table public.clip_kv enable row level security;
grant select, insert, update, delete on public.clip_kv to service_role;

create or replace function public.clip_kv_get(p_key text, p_k text)
returns table (v text, updated_at timestamptz)
language plpgsql stable security definer set search_path = public as $$
begin
  return query select t.v, t.updated_at from clip_kv t where t.room = public.clip_room(p_key) and t.k = p_k;
end $$;

create or replace function public.clip_kv_put(p_key text, p_k text, p_v text)
returns timestamptz language plpgsql security definer set search_path = public as $$
declare v_t timestamptz;
begin
  if p_k !~ '^[a-z0-9_.-]{1,40}$' then raise exception 'key 不对'; end if;
  insert into clip_kv (room, k, v, updated_at) values (public.clip_room(p_key), p_k, p_v, now())
  on conflict (room, k) do update set v = excluded.v, updated_at = now()
  returning updated_at into v_t;
  return v_t;
end $$;

revoke all on function public.clip_push(text, text, text)                    from public;
revoke all on function public.clip_push_image(text, text, text, text, text)  from public;
revoke all on function public.clip_blob(text, bigint)                         from public;
revoke all on function public.clip_pull(text, bigint, int)                    from public;
revoke all on function public.clip_kv_get(text, text)                         from public;
revoke all on function public.clip_kv_put(text, text, text)                   from public;
grant execute on function public.clip_push(text, text, text)                   to anon, authenticated, service_role;
grant execute on function public.clip_push_image(text, text, text, text, text) to anon, authenticated, service_role;
grant execute on function public.clip_blob(text, bigint)                        to anon, authenticated, service_role;
grant execute on function public.clip_pull(text, bigint, int)                   to anon, authenticated, service_role;
grant execute on function public.clip_kv_get(text, text)                        to anon, authenticated, service_role;
grant execute on function public.clip_kv_put(text, text, text)                  to anon, authenticated, service_role;

notify pgrst, 'reload schema';
