-- 飞贴 · 第四版：传文件（PDF、Word、Excel、zip、apk…什么都可以）
-- 前提：setup.sql、setup2.sql、setup3.sql 已经跑过。可以重复跑。
--
-- 做法：文件切成每块 ≤ 2MB 先传上来（clip_put_chunk），全部到齐再「登记」成一条
--       （clip_push_file）。这样别的设备不会看到传一半的文件。
-- 限制：每个文件最大 20MB；每个同步密钥只留最新 10 个文件，没登记的碎块 1 天后自动清掉。

create table if not exists public.clip_files (
  item_id bigint primary key references public.clip_items(id) on delete cascade,
  name    text   not null,
  mime    text   not null,
  size    bigint not null,
  n       int    not null
);
alter table public.clip_files enable row level security;
grant select, insert, update, delete on public.clip_files to service_role;

create table if not exists public.clip_chunks (
  room       text   not null,
  up         text   not null,                      -- 上传编号（设备自己生成）
  seq        int    not null,
  item_id    bigint references public.clip_items(id) on delete cascade,
  data       bytea  not null check (length(data) <= 2097152),
  created_at timestamptz not null default now(),
  primary key (room, up, seq)
);
create index if not exists clip_chunks_item on public.clip_chunks (item_id, seq);
alter table public.clip_chunks enable row level security;
grant select, insert, update, delete on public.clip_chunks to service_role;

-- 清理：总共 300 条、图片 40 张、文件 10 个、孤儿碎块 1 天
create or replace function public.clip_trim(p_room text)
returns void language plpgsql security definer set search_path = public as $$
begin
  delete from clip_items
   where room = p_room
     and id < (select min(id) from (select id from clip_items where room = p_room order by id desc limit 300) t);
  delete from clip_items
   where room = p_room and kind = 'image'
     and id < (select min(id) from (select id from clip_items where room = p_room and kind = 'image' order by id desc limit 40) t);
  delete from clip_items
   where room = p_room and kind = 'file'
     and id < (select min(id) from (select id from clip_items where room = p_room and kind = 'file' order by id desc limit 10) t);
  delete from clip_chunks
   where room = p_room and item_id is null and created_at < now() - interval '1 day';
end $$;
revoke all on function public.clip_trim(text) from public;

-- 传一块（base64）
create or replace function public.clip_put_chunk(p_key text, p_up text, p_seq int, p_data text)
returns int language plpgsql security definer set search_path = public as $$
declare v_room text := public.clip_room(p_key);
begin
  if p_up is null or p_up !~ '^[A-Za-z0-9_-]{8,40}$' then raise exception '上传编号不对'; end if;
  if p_seq is null or p_seq < 0 or p_seq > 19 then raise exception '文件太大（最多 20MB）'; end if;
  if p_data is null or length(p_data) = 0 then raise exception '这一块是空的'; end if;
  insert into clip_chunks (room, up, seq, data)
  values (v_room, p_up, p_seq, decode(p_data, 'base64'))
  on conflict (room, up, seq) do update set data = excluded.data, created_at = now()
   where clip_chunks.item_id is null;
  return p_seq;
end $$;

-- 全部到齐了，登记成一条
create or replace function public.clip_push_file(p_key text, p_up text, p_name text, p_mime text, p_size bigint, p_n int, p_device text default null)
returns bigint language plpgsql security definer set search_path = public as $$
declare
  v_room text := public.clip_room(p_key);
  v_cnt  int;
  v_max  int;
  v_sum  bigint;
  v_id   bigint;
  v_name text := left(regexp_replace(coalesce(p_name, ''), '[\\/:*?"<>|\r\n\t]', '_', 'g'), 120);
begin
  if v_name = '' then v_name := 'file'; end if;
  if p_size is null or p_size <= 0 then raise exception '文件是空的'; end if;
  if p_size > 20971520 then raise exception '文件太大（最多 20MB）'; end if;
  select count(*), max(seq), coalesce(sum(length(data)), 0) into v_cnt, v_max, v_sum
    from clip_chunks where room = v_room and up = p_up and item_id is null;
  if v_cnt <> p_n or v_max <> p_n - 1 then raise exception '文件还没传完整（% / %）', v_cnt, p_n; end if;
  if v_sum <> p_size then raise exception '文件大小对不上（% / %）', v_sum, p_size; end if;

  insert into clip_items (room, content, device, kind, meta)
  values (v_room, '[文件] ' || v_name, left(coalesce(p_device, '?'), 40), 'file',
          case when p_size >= 1048576 then round(p_size / 1048576.0, 1) || ' MB'
               else greatest(1, round(p_size / 1024.0)) || ' KB' end)
  returning id into v_id;
  insert into clip_files (item_id, name, mime, size, n)
  values (v_id, v_name, left(coalesce(nullif(p_mime, ''), 'application/octet-stream'), 100), p_size, p_n);
  update clip_chunks set item_id = v_id where room = v_room and up = p_up and item_id is null;
  perform public.clip_trim(v_room);
  return v_id;
end $$;

-- 文件资料：名字、类型、大小、几块
create or replace function public.clip_file(p_key text, p_id bigint)
returns table (name text, mime text, size bigint, n int)
language plpgsql stable security definer set search_path = public as $$
declare v_room text := public.clip_room(p_key);
begin
  return query
    select f.name, f.mime, f.size, f.n from clip_files f join clip_items c on c.id = f.item_id
     where c.room = v_room and c.id = p_id;
end $$;

-- 拿一块（base64）
create or replace function public.clip_chunk(p_key text, p_id bigint, p_seq int)
returns text
language plpgsql stable security definer set search_path = public as $$
declare v_room text := public.clip_room(p_key);
        v_d bytea;
begin
  select k.data into v_d from clip_chunks k
   where k.room = v_room and k.item_id = p_id and k.seq = p_seq;
  if v_d is null then raise exception '文件已经被删掉了'; end if;
  return translate(encode(v_d, 'base64'), E'\n', '');
end $$;

revoke all on function public.clip_put_chunk(text, text, int, text)                          from public;
revoke all on function public.clip_push_file(text, text, text, text, bigint, int, text)      from public;
revoke all on function public.clip_file(text, bigint)                                        from public;
revoke all on function public.clip_chunk(text, bigint, int)                                  from public;
grant execute on function public.clip_put_chunk(text, text, int, text)                       to anon, authenticated, service_role;
grant execute on function public.clip_push_file(text, text, text, text, bigint, int, text)   to anon, authenticated, service_role;
grant execute on function public.clip_file(text, bigint)                                     to anon, authenticated, service_role;
grant execute on function public.clip_chunk(text, bigint, int)                               to anon, authenticated, service_role;

notify pgrst, 'reload schema';
