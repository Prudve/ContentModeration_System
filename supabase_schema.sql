-- ==============================================================================
-- ConMod Content Moderation & Messaging Platform - Comprehensive Supabase Schema
-- ==============================================================================
-- Run this script in the Supabase SQL Editor:
-- https://supabase.com/dashboard/project/kdowpcwwcbnikpzsptrg/sql/new
--
-- This script:
--   1. Recreates 'profiles' table supporting both Supabase Auth & Local Demo accounts
--   2. Pre-seeds demo accounts ('alice', 'bob', 'mod_alex', 'mod_sam', 'admin')
--   3. Creates 'messages' table with open anon/authenticated access
--   4. Pre-seeds welcome messages
--   5. Creates 'moderation_reviews' table
--   6. Configures 'chat-images' storage bucket with public upload & read access
-- ==============================================================================

-- 1. PROFILES TABLE (supports text IDs for local accounts and UUIDs for Supabase OAuth)
drop table if exists public.profiles cascade;

create table public.profiles (
    id text primary key,
    username text unique not null,
    email text,
    display_name text,
    role text not null default 'USER' check (role in ('USER', 'MODERATOR', 'ADMIN')),
    avatar_url text,
    avatar_color text default '#5865F2',
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

alter table public.profiles enable row level security;

-- Policies allowing both anonymous API key and authenticated users to read and sync profiles
drop policy if exists "Allow read profiles" on public.profiles;
create policy "Allow read profiles" on public.profiles for select to anon, authenticated using (true);

drop policy if exists "Allow insert profiles" on public.profiles;
create policy "Allow insert profiles" on public.profiles for insert to anon, authenticated with check (true);

drop policy if exists "Allow update profiles" on public.profiles;
create policy "Allow update profiles" on public.profiles for update to anon, authenticated using (true) with check (true);

-- Pre-seed demo accounts into Supabase profiles
insert into public.profiles (id, username, display_name, role, avatar_color)
values
  ('acc-alice', 'alice', 'Alice', 'USER', '#EB459E'),
  ('acc-bob', 'bob', 'Bob', 'USER', '#FEE75C'),
  ('acc-mod_alex', 'mod_alex', 'Alex_Mod', 'MODERATOR', '#57F287'),
  ('acc-mod_sam', 'mod_sam', 'Sam_Mod', 'MODERATOR', '#9B59B6'),
  ('acc-admin', 'admin', 'Admin', 'ADMIN', '#ED4245')
on conflict (id) do update set
  role = excluded.role,
  display_name = excluded.display_name,
  avatar_color = excluded.avatar_color;

-- 2. MESSAGES TABLE (Persisting all channel messages)
create table if not exists public.messages (
    id text primary key,
    channel_id text not null,
    author_id text not null,
    author_name text not null,
    author_role text not null default 'USER',
    avatar_color text default '#5865F2',
    text text not null,
    attachment_filename text,
    attachment_url text,
    attachment_type text,
    attachment_size bigint,
    delivery_state text not null default 'DELIVERED',
    created_at timestamptz not null default now()
);

alter table public.messages enable row level security;

-- Policies allowing both anon API key and authenticated users to read and insert messages
drop policy if exists "Anyone authenticated can view delivered messages" on public.messages;
drop policy if exists "Authenticated users can post messages" on public.messages;
drop policy if exists "Staff can update message states" on public.messages;
drop policy if exists "Allow read messages" on public.messages;
drop policy if exists "Allow insert messages" on public.messages;
drop policy if exists "Allow update messages" on public.messages;

create policy "Allow read messages" on public.messages for select to anon, authenticated using (true);
create policy "Allow insert messages" on public.messages for insert to anon, authenticated with check (true);
create policy "Allow update messages" on public.messages for update to anon, authenticated using (true) with check (true);

-- Pre-seed initial messages into Supabase
insert into public.messages (id, channel_id, author_id, author_name, author_role, avatar_color, text, delivery_state)
values
  ('msg-init-1', 'ch-general', 'acc-admin', 'Admin', 'ADMIN', '#ED4245', 'Welcome to ConMod! Messages in this channel are evaluated in real-time by the neural moderation gateway and saved to Supabase.', 'DELIVERED'),
  ('msg-init-2', 'ch-general', 'acc-mod_alex', 'Alex_Mod', 'MODERATOR', '#57F287', 'Moderation platform active. All text and image attachments are monitored.', 'DELIVERED')
on conflict (id) do nothing;

-- 3. MODERATION REVIEWS TABLE (Staff review queue & decisions)
create table if not exists public.moderation_reviews (
    id text primary key,
    message_id text not null,
    author_name text not null,
    content_text text,
    status text not null default 'PENDING',
    verdict text not null,
    toxic_score numeric,
    threat_score numeric,
    insult_score numeric,
    hate_score numeric,
    reasons text,
    assigned_moderator text,
    resolution text,
    created_at timestamptz not null default now(),
    resolved_at timestamptz
);

alter table public.moderation_reviews enable row level security;

drop policy if exists "Only staff can view and manage moderation reviews" on public.moderation_reviews;
drop policy if exists "Allow all on moderation_reviews" on public.moderation_reviews;
create policy "Allow all on moderation_reviews" on public.moderation_reviews for all to anon, authenticated using (true) with check (true);

-- 4. Trigger to auto-create profile when a user signs up via Supabase Auth / Google OAuth
create or replace function public.handle_new_user()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  raw_role text;
  chosen_username text;
begin
  raw_role := coalesce(new.raw_app_meta_data->>'role', 'USER');
  if raw_role not in ('USER', 'MODERATOR', 'ADMIN') then
    raw_role := 'USER';
  end if;

  chosen_username := coalesce(
    new.raw_user_meta_data->>'username',
    split_part(new.email, '@', 1),
    'user_' || substr(new.id::text, 1, 8)
  );

  insert into public.profiles (id, username, display_name, role, avatar_url)
  values (
    new.id::text,
    chosen_username,
    coalesce(new.raw_user_meta_data->>'full_name', chosen_username),
    raw_role,
    coalesce(new.raw_user_meta_data->>'avatar_url', null)
  )
  on conflict (id) do update set
    avatar_url = excluded.avatar_url,
    updated_at = now();

  return new;
end;
$$;

drop trigger if exists on_auth_user_created on auth.users;
create trigger on_auth_user_created
  after insert on auth.users
  for each row execute function public.handle_new_user();

-- 5. STORAGE BUCKET: chat-images
insert into storage.buckets (id, name, public)
values ('chat-images', 'chat-images', true)
on conflict (id) do update set public = true;

drop policy if exists "Public read access for chat images" on storage.objects;
drop policy if exists "Authenticated users can upload chat images" on storage.objects;
drop policy if exists "Users can update own uploads" on storage.objects;
drop policy if exists "Allow read chat images" on storage.objects;
drop policy if exists "Allow insert chat images" on storage.objects;
drop policy if exists "Allow update chat images" on storage.objects;

create policy "Allow read chat images" on storage.objects for select to public using (bucket_id = 'chat-images');
create policy "Allow insert chat images" on storage.objects for insert to anon, authenticated with check (bucket_id = 'chat-images');
create policy "Allow update chat images" on storage.objects for update to anon, authenticated using (bucket_id = 'chat-images');
