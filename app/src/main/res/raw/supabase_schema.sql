-- =============================================================================
-- BLADE SHORT-VIDEO SOCIAL MEDIA APP — SUPABASE POSTGRESQL SCHEMA
-- Run this script in your Supabase Project -> SQL Editor
-- =============================================================================

create extension if not exists "pgcrypto";

-- 1. USERS (Profiles linked to auth.users)
create table if not exists public.users (
  id uuid primary key references auth.users(id) on delete cascade,
  username text unique not null,
  display_name text not null default '',
  email text,
  phone text,
  bio text not null default '',
  avatar_url text not null default '',
  cover_url text not null default '',
  is_verified boolean not null default false,
  verification_status text not null default 'pending' check (verification_status in ('none', 'pending', 'verified', 'rejected')),
  is_blocked boolean not null default false,
  is_private boolean not null default false,
  role text not null default 'user' check (role in ('user', 'creator', 'admin')),
  followers_count integer not null default 0,
  following_count integer not null default 0,
  total_likes integer not null default 0,
  coins_balance integer not null default 100,
  earnings_usd numeric(10, 2) not null default 0.00,
  created_at timestamptz not null default now(),
  avatar_r2_object_key text not null default '',
  avatar_original_filename text not null default '',
  avatar_mime_type text not null default '',
  avatar_file_size_bytes bigint not null default 0,
  avatar_uploaded_at timestamptz
);

alter table public.users add column if not exists is_blocked boolean not null default false;
alter table public.users add column if not exists verification_status text not null default 'pending';
alter table public.users add column if not exists avatar_r2_object_key text not null default '';
alter table public.users add column if not exists avatar_original_filename text not null default '';
alter table public.users add column if not exists avatar_mime_type text not null default '';
alter table public.users add column if not exists avatar_file_size_bytes bigint not null default 0;
alter table public.users add column if not exists avatar_uploaded_at timestamptz;
update public.users
set verification_status = case when is_verified then 'verified' else 'pending' end
where verification_status is null or verification_status = 'none';
create unique index if not exists idx_users_email_lower on public.users (lower(email)) where email is not null;
create unique index if not exists idx_users_phone on public.users (phone) where phone is not null;

-- 2. SOUNDS
create table if not exists public.sounds (
  id uuid primary key default gen_random_uuid(),
  title text not null,
  artist text not null,
  audio_url text not null default '',
  cover_url text not null default '',
  duration_seconds integer not null default 15,
  usage_count integer not null default 0,
  created_at timestamptz not null default now()
);

-- 3. VIDEOS
create table if not exists public.videos (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references public.users(id) on delete cascade,
  video_url text not null,
  thumbnail_url text not null default '',
  title text not null default '',
  caption text not null default '',
  hashtags text[] not null default '{}',
  category text not null default 'All',
  location text not null default '',
  privacy text not null default 'public' check (privacy in ('public', 'friends', 'private')),
  sound_id uuid references public.sounds(id) on delete set null,
  sound_title text not null default 'Original Sound',
  filter_name text not null default 'Normal',
  overlay_text text not null default '',
  trim_start_ms bigint not null default 0,
  trim_end_ms bigint not null default 0,
  duration_ms bigint not null default 0,
  views_count integer not null default 0,
  likes_count integer not null default 0,
  comments_count integer not null default 0,
  shares_count integer not null default 0,
  saves_count integer not null default 0,
  is_sponsored boolean not null default false,
  sponsor_label text not null default '',
  moderation_status text not null default 'approved' check (moderation_status in ('pending', 'processing', 'approved', 'rejected', 'review_required', 'failed')),
  moderation_notes text not null default '',
  created_at timestamptz not null default now(),
  r2_object_key text not null default '',
  storage_provider text not null default 'supabase',
  original_filename text not null default '',
  mime_type text not null default '',
  file_size_bytes bigint not null default 0,
  uploaded_at timestamptz default now(),
  thumbnail_r2_object_key text not null default '',
  thumbnail_mime_type text not null default '',
  thumbnail_file_size_bytes bigint not null default 0
);

alter table public.videos add column if not exists title text not null default '';
alter table public.videos add column if not exists moderation_status text not null default 'approved';
alter table public.videos add column if not exists moderation_notes text not null default '';
alter table public.videos add column if not exists r2_object_key text not null default '';
alter table public.videos add column if not exists storage_provider text not null default 'supabase';
alter table public.videos add column if not exists original_filename text not null default '';
alter table public.videos add column if not exists mime_type text not null default '';
alter table public.videos add column if not exists file_size_bytes bigint not null default 0;
alter table public.videos add column if not exists uploaded_at timestamptz default now();
alter table public.videos add column if not exists thumbnail_r2_object_key text not null default '';
alter table public.videos add column if not exists thumbnail_mime_type text not null default '';
alter table public.videos add column if not exists thumbnail_file_size_bytes bigint not null default 0;
alter table public.videos drop constraint if exists videos_moderation_status_check;
update public.videos
set moderation_status = 'review_required',
    privacy = 'private'
where moderation_status = 'pending_review';
alter table public.videos
  add constraint videos_moderation_status_check
  check (moderation_status in ('pending', 'processing', 'approved', 'rejected', 'review_required', 'failed'));
alter table public.videos alter column moderation_status set default 'approved';
create index if not exists idx_videos_moderation_status on public.videos(moderation_status);
create index if not exists idx_videos_r2_object_key on public.videos(r2_object_key) where r2_object_key <> '';
create index if not exists idx_videos_thumbnail_r2_object_key on public.videos(thumbnail_r2_object_key) where thumbnail_r2_object_key <> '';

-- 3b. MODERATION JOBS
create table if not exists public.moderation_jobs (
  id uuid primary key default gen_random_uuid(),
  video_id uuid not null references public.videos(id) on delete cascade,
  user_id uuid not null references public.users(id) on delete cascade,
  status text not null default 'pending' check (status in ('pending', 'processing', 'approved', 'rejected', 'review_required', 'failed')),
  provider text not null default '',
  frames_scanned integer not null default 0,
  max_explicit_score double precision not null default 0,
  confidence double precision not null default 0,
  requested_privacy text not null default 'public' check (requested_privacy in ('public', 'friends', 'private')),
  staging_video_path text not null default '',
  staging_thumbnail_path text not null default '',
  result_notes text not null default '',
  error_message text not null default '',
  started_at timestamptz,
  completed_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);
create index if not exists idx_moderation_jobs_video_id on public.moderation_jobs(video_id);
create index if not exists idx_moderation_jobs_user_created on public.moderation_jobs(user_id, created_at desc);

-- 4. COMMENTS
create table if not exists public.comments (
  id uuid primary key default gen_random_uuid(),
  video_id uuid not null references public.videos(id) on delete cascade,
  user_id uuid not null references public.users(id) on delete cascade,
  parent_id uuid references public.comments(id) on delete cascade,
  content text not null,
  likes_count integer not null default 0,
  created_at timestamptz not null default now()
);

-- 5. LIKES
create table if not exists public.likes (
  id uuid primary key default gen_random_uuid(),
  video_id uuid not null references public.videos(id) on delete cascade,
  user_id uuid not null references public.users(id) on delete cascade,
  created_at timestamptz not null default now(),
  unique(video_id, user_id)
);

-- 6. SAVED VIDEOS
create table if not exists public.saved_videos (
  id uuid primary key default gen_random_uuid(),
  video_id uuid not null references public.videos(id) on delete cascade,
  user_id uuid not null references public.users(id) on delete cascade,
  created_at timestamptz not null default now(),
  unique(video_id, user_id)
);

-- 7. FOLLOWERS
create table if not exists public.followers (
  id uuid primary key default gen_random_uuid(),
  follower_id uuid not null references public.users(id) on delete cascade,
  following_id uuid not null references public.users(id) on delete cascade,
  created_at timestamptz not null default now(),
  unique(follower_id, following_id)
);

-- 8. HASHTAGS
create table if not exists public.hashtags (
  id uuid primary key default gen_random_uuid(),
  tag text unique not null,
  videos_count integer not null default 0,
  views_count bigint not null default 0,
  is_trending boolean not null default true,
  created_at timestamptz not null default now()
);

-- 9. NOTIFICATIONS
create table if not exists public.notifications (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references public.users(id) on delete cascade,
  actor_id uuid references public.users(id) on delete set null,
  type text not null check (type in ('like', 'comment', 'share', 'follow', 'mention', 'message', 'live', 'gift')),
  title text not null,
  body text not null,
  video_id uuid references public.videos(id) on delete cascade,
  is_read boolean not null default false,
  created_at timestamptz not null default now()
);
alter table public.notifications drop constraint if exists notifications_type_check;
alter table public.notifications add constraint notifications_type_check
  check (type in ('like', 'comment', 'share', 'follow', 'mention', 'message', 'live', 'gift'));

-- 10. CONVERSATIONS & MESSAGES
create table if not exists public.conversations (
  id uuid primary key default gen_random_uuid(),
  participant_one uuid not null references public.users(id) on delete cascade,
  participant_two uuid not null references public.users(id) on delete cascade,
  last_message text not null default '',
  updated_at timestamptz not null default now(),
  unique(participant_one, participant_two)
);

create table if not exists public.messages (
  id uuid primary key default gen_random_uuid(),
  conversation_id uuid not null references public.conversations(id) on delete cascade,
  sender_id uuid not null references public.users(id) on delete cascade,
  client_id text not null default '',
  message_type text not null default 'text' check (message_type in ('text', 'image', 'voice')),
  content text not null default '',
  media_url text not null default '',
  media_duration_ms integer not null default 0,
  status text not null default 'sent' check (status in ('sending', 'sent', 'delivered', 'read')),
  is_read boolean not null default false,
  delivered_at timestamptz,
  read_at timestamptz,
  created_at timestamptz not null default now(),
  media_r2_object_key text not null default '',
  media_original_filename text not null default '',
  media_mime_type text not null default '',
  media_file_size_bytes bigint not null default 0,
  media_uploaded_at timestamptz,
  storage_provider text not null default 'supabase'
);

alter table public.messages add column if not exists client_id text not null default '';
alter table public.messages add column if not exists message_type text not null default 'text';
alter table public.messages add column if not exists media_url text not null default '';
alter table public.messages add column if not exists media_duration_ms integer not null default 0;
alter table public.messages add column if not exists status text not null default 'sent';
alter table public.messages add column if not exists delivered_at timestamptz;
alter table public.messages add column if not exists read_at timestamptz;
alter table public.messages add column if not exists media_r2_object_key text not null default '';
alter table public.messages add column if not exists media_original_filename text not null default '';
alter table public.messages add column if not exists media_mime_type text not null default '';
alter table public.messages add column if not exists media_file_size_bytes bigint not null default 0;
alter table public.messages add column if not exists media_uploaded_at timestamptz;
alter table public.messages add column if not exists storage_provider text not null default 'supabase';
update public.messages set status = 'read', read_at = coalesce(read_at, created_at), delivered_at = coalesce(delivered_at, created_at) where is_read = true and status <> 'read';
create unique index if not exists idx_messages_conv_client_id on public.messages(conversation_id, client_id) where client_id <> '';
create index if not exists idx_messages_media_r2_object_key on public.messages(media_r2_object_key) where media_r2_object_key <> '';

-- 11. LIVE STREAMS
create table if not exists public.live_streams (
  id uuid primary key default gen_random_uuid(),
  host_id uuid not null references public.users(id) on delete cascade,
  title text not null,
  stream_url text not null default '',
  viewers_count integer not null default 0,
  is_live boolean not null default true,
  started_at timestamptz not null default now()
);

-- 12. GIFTS & TRANSACTIONS
create table if not exists public.gifts (
  id uuid primary key default gen_random_uuid(),
  name text not null,
  icon_name text not null default 'diamond',
  coin_cost integer not null
);

create table if not exists public.transactions (
  id uuid primary key default gen_random_uuid(),
  sender_id uuid not null references public.users(id) on delete cascade,
  receiver_id uuid references public.users(id) on delete set null,
  video_id uuid references public.videos(id) on delete set null,
  type text not null check (type in ('gift', 'reward_ad', 'coin_purchase', 'creator_payout')),
  coins_amount integer not null,
  amount_usd numeric(10, 2) not null default 0.00,
  description text not null default '',
  created_at timestamptz not null default now()
);

-- 13. ADVERTISEMENTS
create table if not exists public.advertisements (
  id uuid primary key default gen_random_uuid(),
  title text not null,
  sponsor_name text not null,
  media_url text not null default '',
  cta_url text not null default '',
  placement text not null default 'feed' check (placement in ('feed', 'banner', 'rewarded')),
  is_active boolean not null default true,
  impressions integer not null default 0,
  created_at timestamptz not null default now()
);

-- 14. REPORTS & BLOCKED USERS
create table if not exists public.reports (
  id uuid primary key default gen_random_uuid(),
  reporter_id uuid not null references public.users(id) on delete cascade,
  video_id uuid references public.videos(id) on delete cascade,
  reported_user_id uuid references public.users(id) on delete cascade,
  reason text not null,
  status text not null default 'pending' check (status in ('pending', 'reviewed', 'dismissed')),
  created_at timestamptz not null default now()
);

create table if not exists public.blocked_users (
  id uuid primary key default gen_random_uuid(),
  blocker_id uuid not null references public.users(id) on delete cascade,
  blocked_id uuid not null references public.users(id) on delete cascade,
  created_at timestamptz not null default now(),
  unique(blocker_id, blocked_id)
);

-- 15. APPLICATION SETTINGS
create table if not exists public.app_settings (
  key text primary key,
  value text not null default '',
  updated_at timestamptz not null default now()
);

insert into public.app_settings (key, value) values
  ('allow_registrations', 'true'),
  ('allow_video_uploads', 'true'),
  ('allow_comments', 'true'),
  ('maintenance_mode', 'false'),
  ('announcement_banner', '')
on conflict (key) do nothing;

delete from public.app_settings where key in ('admin_user_id', 'admin_password');

-- =============================================================================
-- INDEXES
-- =============================================================================
create index if not exists idx_videos_created_at on public.videos(created_at desc);
drop index if exists public.idx_videos_country_india;
create index if not exists idx_videos_user_id on public.videos(user_id);
create index if not exists idx_videos_public_approved_created
  on public.videos (created_at desc, id desc)
  where privacy = 'public' and moderation_status = 'approved';
create index if not exists idx_videos_user_created
  on public.videos (user_id, created_at desc, id desc);
create index if not exists idx_likes_user_video on public.likes (user_id, video_id);
create index if not exists idx_saved_videos_user_video on public.saved_videos (user_id, video_id);
create index if not exists idx_followers_follower_following on public.followers (follower_id, following_id);
create index if not exists idx_blocked_users_blocker on public.blocked_users (blocker_id, blocked_id);
create index if not exists idx_comments_video_id on public.comments(video_id, created_at desc);
create index if not exists idx_notifications_user_id on public.notifications(user_id, created_at desc);
create index if not exists idx_messages_conversation_id on public.messages(conversation_id, created_at asc);

-- =============================================================================
-- ROW LEVEL SECURITY (RLS)
-- =============================================================================
alter table public.users enable row level security;
alter table public.sounds enable row level security;
alter table public.videos enable row level security;
alter table public.moderation_jobs enable row level security;
alter table public.comments enable row level security;
alter table public.likes enable row level security;
alter table public.saved_videos enable row level security;
alter table public.followers enable row level security;
alter table public.hashtags enable row level security;
alter table public.notifications enable row level security;
alter table public.conversations enable row level security;
alter table public.messages enable row level security;
alter table public.live_streams enable row level security;
alter table public.gifts enable row level security;
alter table public.transactions enable row level security;
alter table public.advertisements enable row level security;
alter table public.reports enable row level security;
alter table public.blocked_users enable row level security;
alter table public.app_settings enable row level security;

-- Public read & RLS policies (idempotent)
drop policy if exists "Public users readable" on public.users;
create policy "Public users readable"
  on public.users
  for select
  to anon, authenticated
  using (
    auth.uid() = id
    or coalesce(is_blocked, false) = false
  );
drop policy if exists "Users insert own profile" on public.users;
create policy "Users insert own profile"
  on public.users
  for insert
  to authenticated
  with check (auth.uid() = id);
drop policy if exists "Users update own profile" on public.users;
create policy "Users update own profile"
  on public.users
  for update
  to authenticated
  using (auth.uid() = id)
  with check (auth.uid() = id);

drop policy if exists "Sounds readable" on public.sounds;
create policy "Sounds readable" on public.sounds for select using (true);
drop policy if exists "Authenticated insert sounds" on public.sounds;
create policy "Authenticated insert sounds" on public.sounds for insert with check (auth.role() = 'authenticated');

drop policy if exists "Moderation jobs readable by owner or admin" on public.moderation_jobs;
create policy "Moderation jobs readable by owner or admin" on public.moderation_jobs for select using (
  auth.uid() = user_id
  or exists (select 1 from public.users u where u.id = auth.uid() and u.role = 'admin')
);
drop policy if exists "Users create own pending moderation jobs" on public.moderation_jobs;
create policy "Users create own pending moderation jobs" on public.moderation_jobs for insert with check (
  auth.uid() = user_id and status = 'pending'
);

drop policy if exists "Public videos readable" on public.videos;
create policy "Public videos readable" on public.videos for select using (
  auth.uid() = user_id
  or exists (select 1 from public.users u where u.id = auth.uid() and u.role = 'admin')
  or (privacy = 'public' and moderation_status = 'approved')
);

-- Clean up legacy Country System functions & columns if migrating an existing database
drop function if exists public.get_eligible_feed_videos(integer, integer, text, text, text, text, text);
drop function if exists public.update_user_location_preferences(text, text, text, text, text);
drop function if exists public.user_can_view_video_location(text, text, text, text, text);
drop function if exists public.video_matches_location_filter(text, text, text, text, text, text, text, text, text, text);
alter table public.users
  drop column if exists country,
  drop column if exists preferred_language,
  drop column if exists preferred_region,
  drop column if exists preferred_state,
  drop column if exists preferred_division;
alter table public.videos
  drop column if exists country,
  drop column if exists region,
  drop column if exists state,
  drop column if exists division,
  drop column if exists language;
drop policy if exists "Users insert own videos" on public.videos;
create policy "Users insert own videos" on public.videos for insert to authenticated with check (auth.uid() = user_id);
drop policy if exists "Users update own videos" on public.videos;
create policy "Users update own videos" on public.videos for update to authenticated using (auth.uid() = user_id) with check (auth.uid() = user_id);
drop policy if exists "Users delete own videos" on public.videos;
create policy "Users delete own videos" on public.videos for delete to authenticated using (auth.uid() = user_id);

drop policy if exists "Comments readable" on public.comments;
create policy "Comments readable" on public.comments for select using (true);
drop policy if exists "Authenticated insert comments" on public.comments;
create policy "Authenticated insert comments" on public.comments for insert with check (auth.uid() = user_id);
drop policy if exists "Users delete own comments" on public.comments;
create policy "Users delete own comments" on public.comments for delete using (auth.uid() = user_id);

drop policy if exists "Likes readable" on public.likes;
create policy "Likes readable" on public.likes for select using (true);
drop policy if exists "Users manage own likes" on public.likes;
create policy "Users manage own likes" on public.likes for all using (auth.uid() = user_id) with check (auth.uid() = user_id);

drop policy if exists "Saved readable by owner" on public.saved_videos;
create policy "Saved readable by owner" on public.saved_videos for select using (auth.uid() = user_id);
drop policy if exists "Users manage own saves" on public.saved_videos;
create policy "Users manage own saves" on public.saved_videos for all using (auth.uid() = user_id) with check (auth.uid() = user_id);

drop policy if exists "Followers readable" on public.followers;
create policy "Followers readable" on public.followers for select using (true);
drop policy if exists "Users manage own follows" on public.followers;
create policy "Users manage own follows" on public.followers for all using (auth.uid() = follower_id) with check (auth.uid() = follower_id);

drop policy if exists "Hashtags readable" on public.hashtags;
create policy "Hashtags readable" on public.hashtags for select using (true);
drop policy if exists "Authenticated upsert hashtags" on public.hashtags;
create policy "Authenticated upsert hashtags" on public.hashtags for all using (auth.role() = 'authenticated') with check (auth.role() = 'authenticated');

drop policy if exists "Notifications readable by recipient" on public.notifications;
create policy "Notifications readable by recipient" on public.notifications for select using (auth.uid() = user_id);
drop policy if exists "Authenticated create notifications" on public.notifications;
create policy "Authenticated create notifications" on public.notifications for insert with check (auth.role() = 'authenticated');
drop policy if exists "Recipient updates notifications" on public.notifications;
create policy "Recipient updates notifications" on public.notifications for update using (auth.uid() = user_id);

drop policy if exists "Conversations readable by participants" on public.conversations;
create policy "Conversations readable by participants" on public.conversations for select using (auth.uid() = participant_one or auth.uid() = participant_two);
drop policy if exists "Conversations insert by participants" on public.conversations;
create policy "Conversations insert by participants" on public.conversations for insert with check (auth.uid() = participant_one or auth.uid() = participant_two);
drop policy if exists "Conversations update by participants" on public.conversations;
create policy "Conversations update by participants" on public.conversations for update using (auth.uid() = participant_one or auth.uid() = participant_two);

drop policy if exists "Messages readable by conversation participants" on public.messages;
create policy "Messages readable by conversation participants" on public.messages for select using (
  exists (select 1 from public.conversations c where c.id = conversation_id and (c.participant_one = auth.uid() or c.participant_two = auth.uid()))
);
drop policy if exists "Messages insert by sender" on public.messages;
create policy "Messages insert by sender" on public.messages for insert with check (
  auth.uid() = sender_id and
  exists (select 1 from public.conversations c where c.id = conversation_id and (c.participant_one = auth.uid() or c.participant_two = auth.uid()))
);
drop policy if exists "Messages update by participants" on public.messages;
create policy "Messages update by participants" on public.messages for update using (
  exists (select 1 from public.conversations c where c.id = conversation_id and (c.participant_one = auth.uid() or c.participant_two = auth.uid()))
);

drop policy if exists "Live streams readable" on public.live_streams;
create policy "Live streams readable" on public.live_streams for select using (true);
drop policy if exists "Gifts readable" on public.gifts;
create policy "Gifts readable" on public.gifts for select using (true);
drop policy if exists "Transactions readable by participant" on public.transactions;
create policy "Transactions readable by participant" on public.transactions for select using (auth.uid() = sender_id or auth.uid() = receiver_id);
drop policy if exists "Transactions insert by sender" on public.transactions;
create policy "Transactions insert by sender" on public.transactions for insert with check (auth.uid() = sender_id);
drop policy if exists "Ads readable" on public.advertisements;
create policy "Ads readable" on public.advertisements for select using (true);

drop policy if exists "Reports insert by authenticated" on public.reports;
create policy "Reports insert by authenticated" on public.reports for insert with check (auth.uid() = reporter_id);
drop policy if exists "Reports readable by reporter or admin" on public.reports;
create policy "Reports readable by reporter or admin" on public.reports for select using (
  auth.uid() = reporter_id or exists (select 1 from public.users u where u.id = auth.uid() and u.role = 'admin')
);
drop policy if exists "Reports update by admin" on public.reports;
create policy "Reports update by admin" on public.reports for update using (
  exists (select 1 from public.users u where u.id = auth.uid() and u.role = 'admin')
);

drop policy if exists "Blocked readable by blocker" on public.blocked_users;
create policy "Blocked readable by blocker" on public.blocked_users for select using (auth.uid() = blocker_id);
drop policy if exists "Blocked managed by blocker" on public.blocked_users;
create policy "Blocked managed by blocker" on public.blocked_users for all using (auth.uid() = blocker_id) with check (auth.uid() = blocker_id);

drop policy if exists "Public settings readable" on public.app_settings;
create policy "Public settings readable" on public.app_settings for select using (key not in ('admin_user_id', 'admin_password'));

-- =============================================================================
-- RPC FUNCTIONS FOR ATOMIC COUNTERS & ENGAGEMENT
-- =============================================================================
create or replace function public.increment_video_views(p_video_id uuid)
returns void language plpgsql security definer as $$
begin
  update public.videos set views_count = views_count + 1 where id = p_video_id;
end;
$$;

create or replace function public.increment_video_shares(p_video_id uuid)
returns void language plpgsql security definer as $$
begin
  update public.videos set shares_count = shares_count + 1 where id = p_video_id;
end;
$$;

create or replace function public.sync_video_comments_count(p_video_id uuid)
returns integer language plpgsql security definer set search_path = public as $$
declare
  v_count integer := 0;
begin
  if p_video_id is null then
    return 0;
  end if;
  select count(*)::integer into v_count
  from public.comments
  where video_id = p_video_id;

  update public.videos set comments_count = v_count where id = p_video_id;
  return v_count;
end;
$$;

create or replace function public.sync_video_comments_count_trigger()
returns trigger language plpgsql security definer set search_path = public as $$
declare
  v_target_id uuid;
begin
  v_target_id := coalesce(new.video_id, old.video_id);
  if v_target_id is not null then
    perform public.sync_video_comments_count(v_target_id);
  end if;
  return coalesce(new, old);
end;
$$;

drop trigger if exists trg_comments_sync_video_count on public.comments;
create trigger trg_comments_sync_video_count
  after insert or delete on public.comments
  for each row execute function public.sync_video_comments_count_trigger();

create or replace function public.toggle_video_like(p_video_id uuid)
returns boolean language plpgsql security definer as $$
declare
  v_uid uuid := auth.uid();
  v_exists boolean;
  v_owner uuid;
  v_exact_likes integer;
  v_owner_total integer;
begin
  if v_uid is null then raise exception 'Unauthorized'; end if;
  perform pg_advisory_xact_lock(hashtext(v_uid::text || ':' || p_video_id::text));
  select exists(select 1 from public.likes where video_id = p_video_id and user_id = v_uid) into v_exists;
  select user_id into v_owner from public.videos where id = p_video_id;
  if v_exists then
    delete from public.likes where video_id = p_video_id and user_id = v_uid;
    select count(*)::int into v_exact_likes from public.likes where video_id = p_video_id;
    update public.videos set likes_count = v_exact_likes where id = p_video_id;
    if v_owner is not null then
      select coalesce(sum(likes_count), 0)::int into v_owner_total from public.videos where user_id = v_owner;
      update public.users set total_likes = v_owner_total where id = v_owner;
    end if;
    return false;
  else
    insert into public.likes (video_id, user_id) values (p_video_id, v_uid)
    on conflict (video_id, user_id) do nothing;
    select count(*)::int into v_exact_likes from public.likes where video_id = p_video_id;
    update public.videos set likes_count = v_exact_likes where id = p_video_id;
    if v_owner is not null then
      select coalesce(sum(likes_count), 0)::int into v_owner_total from public.videos where user_id = v_owner;
      update public.users set total_likes = v_owner_total where id = v_owner;
      if v_owner <> v_uid then
        insert into public.notifications (user_id, actor_id, type, title, body, video_id)
        values (v_owner, v_uid, 'like', 'New Like', 'liked your Blade video', p_video_id);
      end if;
    end if;
    return true;
  end if;
end;
$$;

create or replace function public.toggle_follow_user(p_target_id uuid)
returns boolean language plpgsql security definer as $$
declare
  v_uid uuid := auth.uid();
  v_exists boolean;
begin
  if v_uid is null or v_uid = p_target_id then raise exception 'Invalid follow request'; end if;
  select exists(select 1 from public.followers where follower_id = v_uid and following_id = p_target_id) into v_exists;
  if v_exists then
    delete from public.followers where follower_id = v_uid and following_id = p_target_id;
    update public.users set following_count = greatest(0, following_count - 1) where id = v_uid;
    update public.users set followers_count = greatest(0, followers_count - 1) where id = p_target_id;
    return false;
  else
    insert into public.followers (follower_id, following_id) values (v_uid, p_target_id);
    update public.users set following_count = following_count + 1 where id = v_uid;
    update public.users set followers_count = followers_count + 1 where id = p_target_id;
    insert into public.notifications (user_id, actor_id, type, title, body)
    values (p_target_id, v_uid, 'follow', 'New Follower', 'started following you');
    return true;
  end if;
end;
$$;

create or replace function public.send_virtual_gift(p_receiver_id uuid, p_video_id uuid, p_coins integer, p_gift_name text)
returns integer language plpgsql security definer as $$
declare
  v_uid uuid := auth.uid();
  v_balance integer;
begin
  if v_uid is null then raise exception 'Unauthorized'; end if;
  select coins_balance into v_balance from public.users where id = v_uid;
  if v_balance is null or v_balance < p_coins then
    raise exception 'Insufficient Blade Coins';
  end if;
  update public.users set coins_balance = coins_balance - p_coins where id = v_uid;
  update public.users set earnings_usd = earnings_usd + round((p_coins * 0.01)::numeric, 2) where id = p_receiver_id;
  insert into public.transactions (sender_id, receiver_id, video_id, type, coins_amount, amount_usd, description)
  values (v_uid, p_receiver_id, p_video_id, 'gift', p_coins, round((p_coins * 0.01)::numeric, 2), 'Sent ' || p_gift_name);
  if p_receiver_id <> v_uid then
    insert into public.notifications (user_id, actor_id, type, title, body, video_id)
    values (p_receiver_id, v_uid, 'gift', 'Gift Received', 'sent you a ' || p_gift_name || ' (' || p_coins || ' coins)', p_video_id);
  end if;
  return v_balance - p_coins;
end;
$$;

create or replace function public.claim_reward_coins(p_coins integer, p_source text)
returns integer language plpgsql security definer as $$
declare
  v_uid uuid := auth.uid();
  v_new_balance integer;
begin
  if v_uid is null then raise exception 'Unauthorized'; end if;
  update public.users set coins_balance = coins_balance + p_coins where id = v_uid returning coins_balance into v_new_balance;
  insert into public.transactions (sender_id, type, coins_amount, description)
  values (v_uid, 'reward_ad', p_coins, p_source);
  return v_new_balance;
end;
$$;

-- =============================================================================
-- STORAGE BUCKETS
-- =============================================================================
insert into storage.buckets (id, name, public) values ('videos', 'videos', true)
  on conflict (id) do update set public = true;
insert into storage.buckets (id, name, public) values ('private-videos', 'private-videos', false)
  on conflict (id) do update set public = false;
insert into storage.buckets (id, name, public) values ('avatars', 'avatars', true) on conflict (id) do nothing;
insert into storage.buckets (id, name, public) values ('chat-media', 'chat-media', true) on conflict (id) do nothing;

drop policy if exists "Private read staging videos storage" on storage.objects;
drop policy if exists "Authenticated upload staging videos storage" on storage.objects;
drop policy if exists "Authenticated update staging videos storage" on storage.objects;
drop policy if exists "Delete staging videos storage" on storage.objects;

drop policy if exists "Public read videos storage" on storage.objects;
create policy "Public read videos storage" on storage.objects for select using (bucket_id = 'videos');
drop policy if exists "Authenticated upload videos storage" on storage.objects;
create policy "Authenticated upload videos storage" on storage.objects for insert with check (
  bucket_id = 'videos'
  and auth.role() = 'authenticated'
  and (
    auth.uid()::text = (storage.foldername(name))[1]
    or exists (select 1 from public.users u where u.id = auth.uid() and u.role = 'admin')
  )
);
drop policy if exists "Authenticated update videos storage" on storage.objects;
create policy "Authenticated update videos storage" on storage.objects for update using (
  bucket_id = 'videos'
  and auth.role() = 'authenticated'
  and (
    auth.uid()::text = (storage.foldername(name))[1]
    or exists (select 1 from public.users u where u.id = auth.uid() and u.role = 'admin')
  )
);
drop policy if exists "Delete videos storage" on storage.objects;
create policy "Delete videos storage" on storage.objects for delete using (
  bucket_id = 'videos'
  and auth.role() = 'authenticated'
  and (
    auth.uid()::text = (storage.foldername(name))[1]
    or exists (select 1 from public.users u where u.id = auth.uid() and u.role = 'admin')
  )
);

-- Owner-only RLS for private videos bucket ('private-videos')
drop policy if exists "Owner read private videos storage" on storage.objects;
create policy "Owner read private videos storage" on storage.objects for select using (
  bucket_id = 'private-videos'
  and auth.role() = 'authenticated'
  and auth.uid()::text = (storage.foldername(name))[1]
);
drop policy if exists "Owner upload private videos storage" on storage.objects;
create policy "Owner upload private videos storage" on storage.objects for insert with check (
  bucket_id = 'private-videos'
  and auth.role() = 'authenticated'
  and auth.uid()::text = (storage.foldername(name))[1]
);
drop policy if exists "Owner update private videos storage" on storage.objects;
create policy "Owner update private videos storage" on storage.objects for update using (
  bucket_id = 'private-videos'
  and auth.role() = 'authenticated'
  and auth.uid()::text = (storage.foldername(name))[1]
) with check (
  bucket_id = 'private-videos'
  and auth.role() = 'authenticated'
  and auth.uid()::text = (storage.foldername(name))[1]
);
drop policy if exists "Owner delete private videos storage" on storage.objects;
create policy "Owner delete private videos storage" on storage.objects for delete using (
  bucket_id = 'private-videos'
  and auth.role() = 'authenticated'
  and auth.uid()::text = (storage.foldername(name))[1]
);
drop policy if exists "Public read avatars storage" on storage.objects;
create policy "Public read avatars storage" on storage.objects for select using (bucket_id = 'avatars');
drop policy if exists "Authenticated upload avatars storage" on storage.objects;
create policy "Authenticated upload avatars storage" on storage.objects for insert with check (bucket_id = 'avatars' and auth.role() = 'authenticated');
drop policy if exists "Authenticated update avatars storage" on storage.objects;
create policy "Authenticated update avatars storage" on storage.objects for update using (bucket_id = 'avatars' and auth.role() = 'authenticated');
drop policy if exists "Public read chat media storage" on storage.objects;
create policy "Public read chat media storage" on storage.objects for select using (bucket_id = 'chat-media');
drop policy if exists "Authenticated upload chat media storage" on storage.objects;
create policy "Authenticated upload chat media storage" on storage.objects for insert with check (bucket_id = 'chat-media' and auth.role() = 'authenticated');
drop policy if exists "Authenticated update chat media storage" on storage.objects;
create policy "Authenticated update chat media storage" on storage.objects for update using (bucket_id = 'chat-media' and auth.role() = 'authenticated');

-- Default virtual gifts catalog (idempotent)
insert into public.gifts (name, icon_name, coin_cost)
select v.name, v.icon_name, v.coin_cost
from (values
  ('Spark', 'bolt', 10),
  ('Rose', 'favorite', 25),
  ('Bengal Tiger', 'pets', 100),
  ('Blade Crown', 'workspace_premium', 250),
  ('Prism Rocket', 'rocket_launch', 500)
) as v(name, icon_name, coin_cost)
where not exists (select 1 from public.gifts g where g.name = v.name);

-- =============================================================================
-- DISABLE EMAIL CONFIRMATION FOR INSTANT SIGN-UP (Safe auto-confirm trigger)
-- Also toggle OFF "Confirm email" in Supabase -> Authentication -> Providers -> Email
-- =============================================================================
create or replace function public.auto_confirm_new_user()
returns trigger language plpgsql security definer as $$
begin
  new.email_confirmed_at := coalesce(new.email_confirmed_at, now());
  new.phone_confirmed_at := coalesce(new.phone_confirmed_at, now());
  return new;
end;
$$;

do $$
begin
  if not exists (
    select 1 from pg_trigger where tgname = 'trg_auto_confirm_new_user'
  ) then
    create trigger trg_auto_confirm_new_user
    before insert on auth.users
    for each row execute function public.auto_confirm_new_user();
  end if;
exception when insufficient_privilege then
  null;
end $$;

-- Clean up legacy Admin Panel RPC functions
drop function if exists public.admin_verify_credentials(text, text);
drop function if exists public.admin_verify_gate_password(text);
drop function if exists public.admin_update_credentials(text, text, text, text);

create or replace function public.request_user_verification()
returns void language plpgsql security definer as $$
declare
  v_uid uuid := auth.uid();
begin
  if v_uid is null then raise exception 'Unauthorized'; end if;
  update public.users
  set verification_status = 'pending',
      is_verified = false
  where id = v_uid;
end;
$$;

drop function if exists public.admin_update_user(text, text, uuid, text, text, text, text, integer, boolean, boolean, text);
drop function if exists public.admin_update_user(text, text, uuid, text, text, text, text, integer, boolean, boolean);
drop function if exists public.admin_delete_user(text, text, uuid);
drop function if exists public.admin_create_video(text, text, uuid, text, text, text, text, text[], text, text, text, uuid, text, bigint);
drop function if exists public.admin_update_video(text, text, uuid, text, text, text, text, integer, integer, integer, integer, boolean, text);
drop function if exists public.admin_delete_video(text, text, uuid);
drop function if exists public.admin_delete_comment(text, text, uuid);
drop function if exists public.admin_resolve_report(text, text, uuid, text);
drop function if exists public.admin_delete_report(text, text, uuid);
drop function if exists public.admin_upsert_app_setting(text, text, text, text);

create or replace function public.mark_conversation_delivered(p_conversation_id uuid)
returns void language plpgsql security definer as $$
declare
  v_uid uuid := auth.uid();
begin
  if v_uid is null then return; end if;
  update public.messages
  set status = 'delivered',
      delivered_at = coalesce(delivered_at, now())
  where conversation_id = p_conversation_id
    and sender_id <> v_uid
    and status = 'sent';
end;
$$;

create or replace function public.mark_inbox_delivered()
returns void language plpgsql security definer as $$
declare
  v_uid uuid := auth.uid();
begin
  if v_uid is null then return; end if;
  update public.messages m
  set status = 'delivered',
      delivered_at = coalesce(m.delivered_at, now())
  from public.conversations c
  where m.conversation_id = c.id
    and (c.participant_one = v_uid or c.participant_two = v_uid)
    and m.sender_id <> v_uid
    and m.status = 'sent';
end;
$$;

create or replace function public.mark_conversation_read(p_conversation_id uuid)
returns void language plpgsql security definer as $$
declare
  v_uid uuid := auth.uid();
begin
  if v_uid is null then return; end if;
  update public.messages
  set is_read = true,
      status = 'read',
      delivered_at = coalesce(delivered_at, now()),
      read_at = coalesce(read_at, now())
  where conversation_id = p_conversation_id
    and sender_id <> v_uid
    and (is_read = false or status <> 'read');
end;
$$;

do $$
begin
  alter publication supabase_realtime add table public.messages;
exception when duplicate_object or undefined_object then
  null;
end $$;

do $$
begin
  alter publication supabase_realtime add table public.conversations;
exception when duplicate_object or undefined_object then
  null;
end $$;

do $$
begin
  alter publication supabase_realtime add table public.videos;
exception when duplicate_object or undefined_object then
  null;
end $$;

create or replace function public.get_unread_inbox_count()
returns integer language plpgsql stable security definer as $$
declare
  v_uid uuid := auth.uid();
  v_notif_count integer := 0;
  v_msg_count integer := 0;
begin
  if v_uid is null then return 0; end if;
  select count(*)::int into v_notif_count
  from public.notifications n
  where n.user_id = v_uid and n.is_read = false;

  select count(*)::int into v_msg_count
  from public.messages m
  join public.conversations c on c.id = m.conversation_id
  where (c.participant_one = v_uid or c.participant_two = v_uid)
    and m.sender_id <> v_uid
    and m.is_read = false;

  return coalesce(v_notif_count, 0) + coalesce(v_msg_count, 0);
end;
$$;

-- Clean up legacy upload adult-content moderation triggers & RPC functions
drop trigger if exists trg_enforce_video_moderation on public.videos;
drop function if exists public.enforce_video_moderation();
drop function if exists public.is_explicit_pornographic_text(text);
drop function if exists public.server_apply_video_moderation(uuid, text, text, text);
drop function if exists public.server_apply_video_moderation(uuid, text, text, text, text, text);

drop function if exists public.admin_set_video_moderation(text, text, uuid, text, text);

-- =============================================================================
-- PER-USER FEED ROTATION, WATCH HISTORY & RELATED-VIDEO PRIORITY ENGINE
-- =============================================================================
create table if not exists public.user_feed_state (
  user_id uuid not null references public.users(id) on delete cascade,
  feed_type text not null default 'for_you' check (feed_type in ('for_you', 'following')),
  current_rotation integer not null default 1,
  rotation_started_at timestamptz not null default now(),
  last_anchor_video_id uuid references public.videos(id) on delete set null,
  last_anchor_category text not null default '',
  related_streak integer not null default 0,
  updated_at timestamptz not null default now(),
  primary key (user_id, feed_type)
);

create table if not exists public.user_watch_history (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references public.users(id) on delete cascade,
  video_id uuid not null references public.videos(id) on delete cascade,
  feed_type text not null default 'for_you' check (feed_type in ('for_you', 'following')),
  rotation_number integer not null default 1,
  watch_duration_ms bigint not null default 0,
  video_duration_ms bigint not null default 0,
  completion_rate double precision not null default 0.0,
  watch_count integer not null default 1,
  completed boolean not null default false,
  skip_count integer not null default 0,
  repeat_count integer not null default 0,
  signal_weight integer not null default 0,
  last_watched_at timestamptz not null default now(),
  first_watched_at timestamptz not null default now(),
  unique (user_id, feed_type, rotation_number, video_id)
);

create index if not exists idx_user_watch_history_lookup
  on public.user_watch_history(user_id, feed_type, rotation_number, video_id);
create index if not exists idx_user_watch_history_recent
  on public.user_watch_history(user_id, last_watched_at desc);
create index if not exists idx_user_watch_history_user_weight
  on public.user_watch_history(user_id, last_watched_at desc, signal_weight);
create index if not exists idx_user_watch_history_video
  on public.user_watch_history(video_id);
create index if not exists idx_likes_user_created
  on public.likes(user_id, created_at desc);
create index if not exists idx_comments_user_created
  on public.comments(user_id, created_at desc);
create index if not exists idx_saved_videos_user_created
  on public.saved_videos(user_id, created_at desc);
create index if not exists idx_followers_follower_following
  on public.followers(follower_id, following_id);
create index if not exists idx_videos_user_created
  on public.videos(user_id, created_at desc)
  where moderation_status = 'approved' and privacy = 'public';
create index if not exists idx_videos_feed_eligible
  on public.videos(moderation_status, privacy, created_at desc)
  where moderation_status = 'approved' and privacy = 'public';
create index if not exists idx_videos_category_eligible
  on public.videos(lower(category), created_at desc)
  where moderation_status = 'approved' and privacy = 'public';
create index if not exists idx_videos_hashtags_gin
  on public.videos using gin(hashtags);

alter table public.user_feed_state enable row level security;
alter table public.user_watch_history enable row level security;

drop policy if exists "Users manage own feed state" on public.user_feed_state;
create policy "Users manage own feed state"
  on public.user_feed_state for all
  using (auth.uid() = user_id)
  with check (auth.uid() = user_id);

drop policy if exists "Users manage own watch history" on public.user_watch_history;
create policy "Users manage own watch history"
  on public.user_watch_history for all
  using (auth.uid() = user_id)
  with check (auth.uid() = user_id);

create or replace function public.blade_extract_video_tokens(
  p_category text,
  p_title text,
  p_caption text,
  p_hashtags text[],
  p_sound_title text default ''
)
returns text[] language sql immutable as $$
  with raw_tokens as (
    select lower(trim(ltrim(tag, '#'))) as tok
    from unnest(coalesce(p_hashtags, '{}'::text[])) as tag
    union all
    select lower(trim(coalesce(p_category, ''))) as tok
    union all
    select m[1] as tok
    from regexp_matches(
      lower(
        coalesce(p_title, '') || ' ' ||
        coalesce(p_caption, '') || ' ' ||
        case
          when lower(trim(coalesce(p_sound_title, ''))) in ('', 'original sound') then ''
          else coalesce(p_sound_title, '')
        end
      ),
      '([a-z0-9_]{3,})',
      'g'
    ) as m
  )
  select coalesce(array_agg(distinct tok), '{}'::text[])
  from raw_tokens
  where tok <> ''
    and tok not in (
      'all', 'the', 'and', 'for', 'with', 'this', 'that', 'from', 'you', 'your',
      'are', 'was', 'were', 'have', 'has', 'what', 'when', 'who', 'how', 'why',
      'watch', 'video', 'blade', 'clip', 'new', 'out', 'now', 'just', 'original', 'sound'
    );
$$;

create or replace function public.blade_are_categories_affiliated(p_cat_a text, p_cat_b text)
returns double precision language sql immutable as $$
  select case
    when coalesce(lower(trim(p_cat_a)), '') in ('', 'all')
      or coalesce(lower(trim(p_cat_b)), '') in ('', 'all') then 0.0
    when lower(trim(p_cat_a)) = lower(trim(p_cat_b)) then 1.0
    when (lower(trim(p_cat_a)), lower(trim(p_cat_b))) in (
      ('music', 'dance'), ('dance', 'music'),
      ('tech', 'gaming'), ('gaming', 'tech'),
      ('tech', 'technology'), ('technology', 'tech'),
      ('technology', 'gaming'), ('gaming', 'technology'),
      ('tech', 'education'), ('education', 'tech'),
      ('food', 'travel'), ('travel', 'food'),
      ('food', 'cooking'), ('cooking', 'food'),
      ('comedy', 'dance'), ('dance', 'comedy'),
      ('comedy', 'entertainment'), ('entertainment', 'comedy'),
      ('sports', 'cricket'), ('cricket', 'sports'),
      ('sports', 'football'), ('football', 'sports'),
      ('football', 'soccer'), ('soccer', 'football'),
      ('sports', 'soccer'), ('soccer', 'sports'),
      ('sports', 'fitness'), ('fitness', 'sports')
    ) then 0.6
    else 0.0
  end;
$$;

drop function if exists public.record_user_video_watch(uuid, text, bigint, boolean, integer);
create or replace function public.record_user_video_watch(
  p_video_id uuid,
  p_feed_type text default 'for_you',
  p_watch_duration_ms bigint default 0,
  p_completed boolean default false,
  p_signal_weight integer default 0
)
returns integer language plpgsql security definer set search_path = public as $$
declare
  v_uid uuid := auth.uid();
  v_feed text := case when lower(trim(coalesce(p_feed_type, 'for_you'))) = 'following' then 'following' else 'for_you' end;
  v_rotation integer := 1;
  v_prev_cat text := '';
  v_prev_streak integer := 0;
  v_vid_cat text := '';
  v_duration_ms bigint := 0;
  v_watch_ms bigint := greatest(coalesce(p_watch_duration_ms, 0), 0);
  v_completion_rate double precision := 0.0;
  v_is_skip integer := 0;
  v_is_repeat integer := 0;
  v_next_streak integer := 0;
  v_has_profile boolean := false;
begin
  if v_uid is null or p_video_id is null then
    return 0;
  end if;

  select exists(select 1 from public.users where id = v_uid) into v_has_profile;
  if not v_has_profile then
    return 0;
  end if;

  perform pg_advisory_xact_lock(hashtext(v_uid::text || ':' || v_feed));

  insert into public.user_feed_state (user_id, feed_type)
  values (v_uid, v_feed)
  on conflict (user_id, feed_type) do nothing;

  select current_rotation, last_anchor_category, related_streak
  into v_rotation, v_prev_cat, v_prev_streak
  from public.user_feed_state
  where user_id = v_uid and feed_type = v_feed;

  select lower(trim(coalesce(category, ''))), greatest(coalesce(duration_ms, 0), 0)
  into v_vid_cat, v_duration_ms
  from public.videos
  where id = p_video_id;

  if not found then
    return v_rotation;
  end if;

  if v_duration_ms > 0 then
    v_completion_rate := least(3.0, v_watch_ms::double precision / greatest(v_duration_ms, 3000)::double precision);
  elsif coalesce(p_completed, false) then
    v_completion_rate := 1.0;
  else
    v_completion_rate := least(1.0, v_watch_ms::double precision / 20000.0);
  end if;

  if coalesce(p_signal_weight, 0) < 0
     or (v_watch_ms > 0 and v_watch_ms < 2500 and not coalesce(p_completed, false) and coalesce(p_signal_weight, 0) <= 0) then
    v_is_skip := 1;
  end if;

  if (v_duration_ms > 0 and v_watch_ms >= (v_duration_ms * 1.45)::bigint)
     or (coalesce(p_completed, false) and v_watch_ms >= 3500) then
    v_is_repeat := 1;
  end if;

  insert into public.user_watch_history (
    user_id,
    video_id,
    feed_type,
    rotation_number,
    watch_duration_ms,
    video_duration_ms,
    completion_rate,
    watch_count,
    completed,
    skip_count,
    repeat_count,
    signal_weight,
    last_watched_at,
    first_watched_at
  ) values (
    v_uid,
    p_video_id,
    v_feed,
    v_rotation,
    v_watch_ms,
    v_duration_ms,
    v_completion_rate,
    1,
    coalesce(p_completed, false) or v_completion_rate >= 0.85,
    v_is_skip,
    v_is_repeat,
    greatest(-200, least(10000, coalesce(p_signal_weight, 0))),
    now(),
    now()
  )
  on conflict (user_id, feed_type, rotation_number, video_id) do update
  set watch_count = public.user_watch_history.watch_count + 1,
      video_duration_ms = greatest(public.user_watch_history.video_duration_ms, v_duration_ms),
      watch_duration_ms = greatest(public.user_watch_history.watch_duration_ms, v_watch_ms),
      completion_rate = greatest(public.user_watch_history.completion_rate, v_completion_rate),
      completed = public.user_watch_history.completed or coalesce(p_completed, false) or v_completion_rate >= 0.85,
      skip_count = public.user_watch_history.skip_count + v_is_skip,
      repeat_count = public.user_watch_history.repeat_count + v_is_repeat,
      signal_weight = greatest(-200, least(10000, public.user_watch_history.signal_weight + coalesce(p_signal_weight, 0))),
      last_watched_at = now();

  if v_vid_cat not in ('', 'all') and v_vid_cat = v_prev_cat then
    v_next_streak := least(20, coalesce(v_prev_streak, 0) + 1);
  elsif v_vid_cat not in ('', 'all') then
    v_next_streak := 1;
  else
    v_next_streak := 0;
  end if;

  -- Only shift topic anchor on neutral initial view or positive engagement; quick skips keep prior anchor
  if coalesce(p_signal_weight, 0) >= 0 or v_watch_ms >= 2500 then
    update public.user_feed_state
    set last_anchor_video_id = p_video_id,
        last_anchor_category = v_vid_cat,
        related_streak = v_next_streak,
        updated_at = now()
    where user_id = v_uid and feed_type = v_feed;
  end if;

  return v_rotation;
end;
$$;

drop function if exists public.clear_user_feed_history();
create or replace function public.clear_user_feed_history()
returns void language plpgsql security definer set search_path = public as $$
declare
  v_uid uuid := auth.uid();
begin
  if v_uid is null then
    return;
  end if;
  delete from public.user_watch_history where user_id = v_uid;
  update public.user_feed_state
  set current_rotation = 1,
      rotation_started_at = now(),
      last_anchor_video_id = null,
      last_anchor_category = '',
      related_streak = 0,
      updated_at = now()
  where user_id = v_uid;
end;
$$;

drop function if exists public.get_user_feed_rotation_state(text);
create or replace function public.get_user_feed_rotation_state(p_feed_type text default 'for_you')
returns table(current_rotation integer, unseen_count bigint, total_eligible bigint)
language plpgsql security definer set search_path = public as $$
declare
  v_uid uuid := auth.uid();
  v_feed text := case when lower(trim(coalesce(p_feed_type, 'for_you'))) = 'following' then 'following' else 'for_you' end;
  v_rot integer := 1;
  v_total bigint := 0;
  v_unseen bigint := 0;
begin
  if v_uid is not null then
    select coalesce(max(ufs.current_rotation), 1)
    into v_rot
    from public.user_feed_state ufs
    where ufs.user_id = v_uid and ufs.feed_type = v_feed;
  end if;

  select
    count(*)::bigint,
    count(*) filter (
      where v_uid is null or not exists (
        select 1 from public.user_watch_history h
        where h.user_id = v_uid
          and h.feed_type = v_feed
          and h.rotation_number = v_rot
          and h.video_id = v.id
      )
    )::bigint
  into v_total, v_unseen
  from public.videos v
  join public.users u on u.id = v.user_id
  where v.moderation_status = 'approved'
    and v.privacy = 'public'
    and coalesce(u.is_blocked, false) = false
    and (
      v_uid is null or not exists (
        select 1 from public.blocked_users b
        where b.blocker_id = v_uid and b.blocked_id = v.user_id
      )
    )
    and (
      v_feed = 'for_you' or (
        v_uid is not null and exists (
          select 1 from public.followers f
          where f.follower_id = v_uid and f.following_id = v.user_id
        )
      )
    );

  return query select v_rot, v_unseen, v_total;
end;
$$;

drop function if exists public.get_personalized_feed_videos(text, integer, uuid, uuid[], integer);
create or replace function public.get_personalized_feed_videos(
  p_feed_type text default 'for_you',
  p_limit integer default 20,
  p_anchor_video_id uuid default null,
  p_exclude_ids uuid[] default '{}',
  p_recent_related_count integer default 0
)
returns setof public.videos language plpgsql security definer set search_path = public as $$
declare
  v_uid uuid := auth.uid();
  v_feed text := case when lower(trim(coalesce(p_feed_type, 'for_you'))) = 'following' then 'following' else 'for_you' end;
  v_limit integer := greatest(1, least(coalesce(p_limit, 20), 60));
  v_rotation integer := 1;
  v_state_anchor uuid := null;
  v_state_streak integer := 0;
  v_anchor_id uuid := null;
  v_anchor_cat text := '';
  v_anchor_user uuid := null;
  v_anchor_sound uuid := null;
  v_anchor_tokens text[] := '{}'::text[];
  v_anchor_hashtags text[] := '{}'::text[];
  v_total_eligible bigint := 0;
  v_true_unseen bigint := 0;
  v_has_profile boolean := false;
  v_has_interest_signals boolean := false;
  v_streak_offset integer := 4;
begin
  if v_uid is not null then
    select exists(select 1 from public.users where id = v_uid) into v_has_profile;
    perform pg_advisory_xact_lock(hashtext(v_uid::text || ':' || v_feed));
    if v_has_profile then
      insert into public.user_feed_state (user_id, feed_type)
      values (v_uid, v_feed)
      on conflict (user_id, feed_type) do nothing;

      select current_rotation, last_anchor_video_id, related_streak
      into v_rotation, v_state_anchor, v_state_streak
      from public.user_feed_state
      where user_id = v_uid and feed_type = v_feed;

      select (
        exists(
          select 1 from public.user_watch_history h
          where h.user_id = v_uid
            and (h.watch_duration_ms >= 2500 or h.signal_weight <> 0 or h.completed)
        )
        or exists(select 1 from public.likes l where l.user_id = v_uid)
        or exists(select 1 from public.comments cm where cm.user_id = v_uid)
        or exists(select 1 from public.saved_videos sv where sv.user_id = v_uid)
      ) into v_has_interest_signals;
    end if;
  end if;

  -- Count eligible pool and true unseen count in current rotation (ignoring client buffer p_exclude_ids)
  select
    count(*)::bigint,
    count(*) filter (
      where v_uid is null or not exists (
        select 1 from public.user_watch_history h
        where h.user_id = v_uid
          and h.feed_type = v_feed
          and h.rotation_number = v_rotation
          and h.video_id = v.id
      )
    )::bigint
  into v_total_eligible, v_true_unseen
  from public.videos v
  join public.users u on u.id = v.user_id
  where v.moderation_status = 'approved'
    and v.privacy = 'public'
    and coalesce(u.is_blocked, false) = false
    and (
      v_uid is null or not exists (
        select 1 from public.blocked_users b
        where b.blocker_id = v_uid and b.blocked_id = v.user_id
      )
    )
    and (
      v_feed = 'for_you' or (
        v_uid is not null and exists (
          select 1 from public.followers f
          where f.follower_id = v_uid and f.following_id = v.user_id
        )
      )
    );

  if v_total_eligible = 0 then
    return;
  end if;

  -- Advance rotation ONLY when every eligible video in the current rotation pool has been watched
  if v_uid is not null and v_has_profile and v_true_unseen = 0 then
    v_rotation := v_rotation + 1;
    update public.user_feed_state
    set current_rotation = v_rotation,
        rotation_started_at = now(),
        related_streak = 0,
        updated_at = now()
    where user_id = v_uid and feed_type = v_feed;
    v_state_streak := 0;
  end if;

  -- Only use explicit session anchor when actively preparing related tail; never exclude stale anchor on initial feed load
  v_anchor_id := p_anchor_video_id;

  if v_anchor_id is not null then
    select
      lower(trim(coalesce(v.category, ''))),
      v.user_id,
      v.sound_id,
      public.blade_extract_video_tokens(v.category, v.title, v.caption, v.hashtags, v.sound_title),
      coalesce(
        (select array_agg(distinct lower(trim(ltrim(t, '#'))))
         from unnest(coalesce(v.hashtags, '{}'::text[])) as t
         where trim(ltrim(t, '#')) <> ''),
        '{}'::text[]
      )
    into v_anchor_cat, v_anchor_user, v_anchor_sound, v_anchor_tokens, v_anchor_hashtags
    from public.videos v
    where v.id = v_anchor_id;
  end if;

  v_streak_offset := greatest(0, 4 - least(4, greatest(coalesce(p_recent_related_count, 0), 0)));

  return query
  with user_interactions as (
    select
      h.video_id,
      (
        (
          (case when h.watch_duration_ms >= 20000 then 14.0
                when h.watch_duration_ms >= 8000 then 7.0
                when h.watch_duration_ms >= 3500 then 3.0
                when h.skip_count > 0 then -14.0
                else 0.0 end)
          + (least(2.0, coalesce(h.completion_rate, 0.0)) * 12.0)
          + (case when h.completed then 10.0 else 0.0 end)
          + (least(4, coalesce(h.repeat_count, 0)) * 9.0)
          + (greatest(-20.0, least(30.0, coalesce(h.signal_weight, 0)::double precision)))
          - (least(5, coalesce(h.skip_count, 0)) * 11.0)
        )
        * (1.0 / (1.0 + greatest(0.0, extract(epoch from (now() - h.last_watched_at)) / 604800.0)))
      ) as interaction_weight
    from public.user_watch_history h
    where v_uid is not null
      and h.user_id = v_uid
      and h.last_watched_at >= now() - interval '30 days'

    union all

    select
      l.video_id,
      20.0 * (1.0 / (1.0 + greatest(0.0, extract(epoch from (now() - l.created_at)) / 1209600.0))) as interaction_weight
    from public.likes l
    where v_uid is not null and l.user_id = v_uid

    union all

    select
      cm.video_id,
      16.0 * (1.0 / (1.0 + greatest(0.0, extract(epoch from (now() - cm.created_at)) / 1209600.0))) as interaction_weight
    from public.comments cm
    where v_uid is not null and cm.user_id = v_uid

    union all

    select
      sv.video_id,
      18.0 * (1.0 / (1.0 + greatest(0.0, extract(epoch from (now() - sv.created_at)) / 1209600.0))) as interaction_weight
    from public.saved_videos sv
    where v_uid is not null and sv.user_id = v_uid
  ),
  interacted_videos as (
    select
      v.id,
      v.user_id as creator_id,
      lower(trim(coalesce(v.category, ''))) as cat,
      public.blade_extract_video_tokens(v.category, v.title, v.caption, v.hashtags, v.sound_title) as tokens,
      sum(ui.interaction_weight) as weight
    from user_interactions ui
    join public.videos v on v.id = ui.video_id
    group by v.id, v.user_id, lower(trim(coalesce(v.category, ''))), v.category, v.title, v.caption, v.hashtags, v.sound_title
  ),
  user_category_scores as (
    select cat, sum(weight) as cat_score
    from interacted_videos
    where cat not in ('', 'all')
    group by cat
  ),
  user_creator_scores as (
    select creator_id, sum(weight) as creator_score
    from (
      select creator_id, weight from interacted_videos
      union all
      select f.following_id as creator_id, 28.0 as weight
      from public.followers f
      where v_uid is not null and f.follower_id = v_uid
    ) c_all
    group by creator_id
  ),
  user_token_scores as (
    select tok, sum(weight) as tok_score
    from interacted_videos iv, unnest(iv.tokens) as tok
    group by tok
  ),
  recent_cooldown as (
    select
      h.video_id,
      max(h.last_watched_at) as last_seen_at,
      sum(h.skip_count) as total_skips
    from public.user_watch_history h
    where v_uid is not null
      and h.user_id = v_uid
    group by h.video_id
  ),
  candidates as (
    select
      v.*,
      coalesce(
        (select array_agg(distinct lower(trim(ltrim(t, '#'))))
         from unnest(coalesce(v.hashtags, '{}'::text[])) as t
         where trim(ltrim(t, '#')) <> ''),
        '{}'::text[]
      ) as clean_hashtags,
      public.blade_extract_video_tokens(v.category, v.title, v.caption, v.hashtags, v.sound_title) as tokens,
      greatest(0.0, extract(epoch from (now() - v.created_at)) / 3600.0) as age_hours
    from public.videos v
    join public.users u on u.id = v.user_id
    where v.moderation_status = 'approved'
      and v.privacy = 'public'
      and coalesce(u.is_blocked, false) = false
      and (
        v_uid is null or not exists (
          select 1 from public.blocked_users b
          where b.blocker_id = v_uid and b.blocked_id = v.user_id
        )
      )
      and (
        v_feed = 'for_you' or (
          v_uid is not null and exists (
            select 1 from public.followers f
            where f.follower_id = v_uid and f.following_id = v.user_id
          )
        )
      )
      and not (v.id = any(coalesce(p_exclude_ids, '{}'::uuid[])))
      and (v_total_eligible <= 1 or p_anchor_video_id is null or v.id <> p_anchor_video_id)
      and (
        v_uid is null or not exists (
          select 1 from public.user_watch_history h
          where h.user_id = v_uid
            and h.feed_type = v_feed
            and h.rotation_number = v_rotation
            and h.video_id = v.id
        )
      )
  ),
  scored as (
    select
      c.*,
      (
        case
          when v_anchor_id is null then 0.0
          else
            (case
              when v_anchor_cat not in ('', 'all')
               and lower(trim(coalesce(c.category, ''))) = v_anchor_cat
              then 120.0
              else public.blade_are_categories_affiliated(c.category, v_anchor_cat) * 60.0
            end)
            + (
              coalesce((
                select count(*)::double precision
                from unnest(c.clean_hashtags) ht
                where ht = any(v_anchor_hashtags)
              ), 0.0) * 55.0
            )
            + (
              coalesce((
                select count(*)::double precision
                from unnest(c.tokens) tk
                where tk = any(v_anchor_tokens)
              ), 0.0) * 35.0
            )
            + (case when v_anchor_sound is not null and c.sound_id = v_anchor_sound then 30.0 else 0.0 end)
            + (case when v_anchor_user is not null and c.user_id = v_anchor_user then 18.0 else 0.0 end)
        end
      ) as related_score,
      (
        case
          when not v_has_interest_signals then 0.0
          else
            coalesce((
              select sum(
                case
                  when lower(trim(coalesce(c.category, ''))) = ucs.cat then ucs.cat_score * 2.2
                  else public.blade_are_categories_affiliated(c.category, ucs.cat) * ucs.cat_score * 1.15
                end
              )
              from user_category_scores ucs
            ), 0.0)
            + coalesce((
              select sum(uts.tok_score) * 1.4
              from unnest(c.tokens) tk
              join user_token_scores uts on uts.tok = tk
            ), 0.0)
            + coalesce((
              select ucs.creator_score * 1.5
              from user_creator_scores ucs
              where ucs.creator_id = c.user_id
            ), 0.0)
            + (
              case
                when c.age_hours <= 6.0 then 58.0
                when c.age_hours <= 24.0 then 42.0
                when c.age_hours <= 72.0 then 26.0
                else greatest(0.0, 16.0 - (c.age_hours / 48.0))
              end
            )
            + (
              ln(
                1.0 + greatest(
                  0.0,
                  (coalesce(c.likes_count, 0) * 3.0)
                  + (coalesce(c.comments_count, 0) * 4.0)
                  + (coalesce(c.saves_count, 0) * 3.0)
                  + (coalesce(c.shares_count, 0) * 5.0)
                  + (coalesce(c.views_count, 0) * 0.15)
                )
              ) * 7.5
            )
            - coalesce((
              select
                (case when rc.last_seen_at >= now() - interval '24 hours' then 120.0 else 0.0 end)
                + (least(4, rc.total_skips) * 45.0)
              from recent_cooldown rc
              where rc.video_id = c.id
            ), 0.0)
        end
      ) as personalized_score
    from candidates c
  ),
  related_waves as (
    select
      s.*,
      row_number() over (
        partition by s.user_id
        order by s.related_score desc, s.personalized_score desc, s.created_at desc, s.id desc
      ) as creator_wave
    from scored s
    where v_anchor_id is not null and s.related_score > 0.0
  ),
  ranked_related as (
    select
      rw.*,
      row_number() over (
        order by rw.creator_wave asc, rw.related_score desc, rw.personalized_score desc, rw.created_at desc, rw.id desc
      )::double precision as slot_pos
    from related_waves rw
    order by rw.creator_wave asc, rw.related_score desc, rw.personalized_score desc, rw.created_at desc, rw.id desc
    limit v_limit
  ),
  diverse_waves as (
    select
      s.*,
      row_number() over (
        partition by s.user_id
        order by
          (case when v_has_interest_signals then s.personalized_score else 0.0 end) desc,
          s.created_at desc,
          s.id desc
      ) as creator_wave
    from scored s
    where v_anchor_id is null or s.related_score <= 0.0
  ),
  ranked_diverse as (
    select
      dw.*,
      (
        case
          when v_anchor_id is null then
            row_number() over (
              order by dw.creator_wave asc, dw.personalized_score desc, dw.created_at desc, dw.id desc
            )::double precision
          else
            (v_streak_offset::double precision + ((row_number() over (order by dw.creator_wave asc, dw.created_at desc, dw.id desc) - 1)::double precision * 4.0) + 0.5)
        end
      ) as slot_pos
    from diverse_waves dw
    order by dw.creator_wave asc, dw.personalized_score desc, dw.created_at desc, dw.id desc
    limit v_limit
  ),
  interleaved as (
    select * from ranked_related
    union all
    select * from ranked_diverse
  )
  select
    i.id, i.user_id, i.video_url, i.thumbnail_url, i.title, i.caption, i.hashtags,
    i.category, i.location, i.privacy, i.sound_id, i.sound_title, i.filter_name,
    i.overlay_text, i.trim_start_ms, i.trim_end_ms, i.duration_ms,
    i.views_count, i.likes_count, i.comments_count, i.shares_count, i.saves_count,
    i.is_sponsored, i.sponsor_label, i.moderation_status, i.moderation_notes, i.created_at,
    i.r2_object_key, i.storage_provider,
    i.original_filename, i.mime_type, i.file_size_bytes, i.uploaded_at,
    i.thumbnail_r2_object_key, i.thumbnail_mime_type, i.thumbnail_file_size_bytes
  from interleaved i
  order by i.slot_pos asc, i.personalized_score desc, i.created_at desc, i.id desc
  limit v_limit;
end;
$$;

-- =============================================================================
-- SCHEMA, TABLE, SEQUENCE & FUNCTION PRIVILEGES (REQUIRED ALONGSIDE RLS)
-- =============================================================================
grant usage on schema public to anon, authenticated, service_role;

-- Revoke broad default privileges from PUBLIC and anon before granting least-privilege access
revoke all on all tables in schema public from public;
revoke all on all sequences in schema public from public;
revoke all on all tables in schema public from anon;
revoke all on all sequences in schema public from anon;

grant all on all tables in schema public to service_role;
grant all on all sequences in schema public to service_role;
grant all on all functions in schema public to service_role;

grant select on public.users to anon;
grant select, insert, update on public.users to authenticated;

grant select on public.sounds to anon;
grant select, insert on public.sounds to authenticated;

grant select on public.videos to anon;
grant select, insert, update, delete on public.videos to authenticated;

grant select, insert on public.moderation_jobs to authenticated;

grant select on public.comments to anon;
grant select, insert, delete on public.comments to authenticated;

grant select on public.likes to anon;
grant select, insert, delete on public.likes to authenticated;

grant select, insert, delete on public.saved_videos to authenticated;

grant select on public.followers to anon;
grant select, insert, delete on public.followers to authenticated;

grant select on public.hashtags to anon;
grant select, insert, update on public.hashtags to authenticated;

grant select, insert, update on public.notifications to authenticated;
grant select, insert, update on public.conversations to authenticated;
grant select, insert, update on public.messages to authenticated;

grant select on public.live_streams to anon, authenticated;
grant select on public.gifts to anon, authenticated;
grant select, insert on public.transactions to authenticated;
grant select on public.advertisements to anon, authenticated;
grant select, insert on public.reports to authenticated;
grant select, insert, delete on public.blocked_users to authenticated;
grant select on public.app_settings to anon, authenticated;

grant select, insert, update, delete on public.user_feed_state to authenticated;
grant select, insert, update, delete on public.user_watch_history to authenticated;

grant usage, select on all sequences in schema public to authenticated;

-- Restrict RPC execution: public feed/counter helpers for anon+authenticated; mutating/private RPCs for authenticated only
revoke execute on function public.auto_confirm_new_user() from public, anon, authenticated;
revoke execute on function public.toggle_video_like(uuid) from public, anon;
revoke execute on function public.toggle_follow_user(uuid) from public, anon;
revoke execute on function public.send_virtual_gift(uuid, uuid, integer, text) from public, anon;
revoke execute on function public.claim_reward_coins(integer, text) from public, anon;
revoke execute on function public.request_user_verification() from public, anon;
revoke execute on function public.mark_conversation_delivered(uuid) from public, anon;
revoke execute on function public.mark_inbox_delivered() from public, anon;
revoke execute on function public.mark_conversation_read(uuid) from public, anon;
revoke execute on function public.get_unread_inbox_count() from public, anon;
revoke execute on function public.record_user_video_watch(uuid, text, bigint, boolean, integer) from public, anon;
revoke execute on function public.sync_video_comments_count(uuid) from public, anon;
revoke execute on function public.clear_user_feed_history() from public, anon;

grant execute on function public.increment_video_views(uuid) to anon, authenticated;
grant execute on function public.increment_video_shares(uuid) to anon, authenticated;
grant execute on function public.sync_video_comments_count(uuid) to authenticated;
grant execute on function public.blade_extract_video_tokens(text, text, text, text[], text) to anon, authenticated;
grant execute on function public.blade_are_categories_affiliated(text, text) to anon, authenticated;
grant execute on function public.get_user_feed_rotation_state(text) to anon, authenticated;
grant execute on function public.get_personalized_feed_videos(text, integer, uuid, uuid[], integer) to anon, authenticated;

grant execute on function public.toggle_video_like(uuid) to authenticated;
grant execute on function public.toggle_follow_user(uuid) to authenticated;
grant execute on function public.send_virtual_gift(uuid, uuid, integer, text) to authenticated;
grant execute on function public.claim_reward_coins(integer, text) to authenticated;
grant execute on function public.request_user_verification() to authenticated;
grant execute on function public.mark_conversation_delivered(uuid) to authenticated;
grant execute on function public.mark_inbox_delivered() to authenticated;
grant execute on function public.mark_conversation_read(uuid) to authenticated;
grant execute on function public.get_unread_inbox_count() to authenticated;
grant execute on function public.record_user_video_watch(uuid, text, bigint, boolean, integer) to authenticated;
grant execute on function public.clear_user_feed_history() to authenticated;

-- Immediately reload PostgREST schema cache so REST endpoints recognize new columns, grants & RPCs
notify pgrst, 'reload schema';
