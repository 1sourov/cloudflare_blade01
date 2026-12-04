-- =============================================================================
-- Migration: Fix permission denied for table users & enforce least-privilege RLS
-- Run in Supabase Dashboard -> SQL Editor or via `supabase db push`
-- =============================================================================

begin;

-- 1. Ensure schema usage is granted
grant usage on schema public to anon, authenticated, service_role;

-- 2. Revoke unnecessary broad privileges from PUBLIC and anon
revoke all on all tables in schema public from public;
revoke all on all sequences in schema public from public;
revoke all on all tables in schema public from anon;
revoke all on all sequences in schema public from anon;

grant all on all tables in schema public to service_role;
grant all on all sequences in schema public to service_role;
grant all on all functions in schema public to service_role;

-- 3. Grant required table privileges for public.users (RLS stays enabled)
alter table public.users enable row level security;
grant select on table public.users to anon;
grant select, insert, update on table public.users to authenticated;

-- 4. Configure idempotent, auth.uid()-enforced RLS policies on public.users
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

-- 5. Grant minimal required privileges across related tables & sequences
grant select on table public.sounds to anon;
grant select, insert on table public.sounds to authenticated;

grant select on table public.videos to anon;
grant select, insert, update, delete on table public.videos to authenticated;

grant select, insert on table public.moderation_jobs to authenticated;

grant select on table public.comments to anon;
grant select, insert, delete on table public.comments to authenticated;

grant select on table public.likes to anon;
grant select, insert, delete on table public.likes to authenticated;

grant select, insert, delete on table public.saved_videos to authenticated;

grant select on table public.followers to anon;
grant select, insert, delete on table public.followers to authenticated;

grant select on table public.hashtags to anon;
grant select, insert, update on table public.hashtags to authenticated;

grant select, insert, update on table public.notifications to authenticated;
grant select, insert, update on table public.conversations to authenticated;
grant select, insert, update on table public.messages to authenticated;

grant select on table public.live_streams to anon, authenticated;
grant select on table public.gifts to anon, authenticated;
grant select, insert on table public.transactions to authenticated;
grant select on table public.advertisements to anon, authenticated;
grant select, insert on table public.reports to authenticated;
grant select, insert, delete on table public.blocked_users to authenticated;
grant select on table public.app_settings to anon, authenticated;

grant select, insert, update, delete on table public.user_feed_state to authenticated;
grant select, insert, update, delete on table public.user_watch_history to authenticated;

grant usage, select on all sequences in schema public to authenticated;

-- 6. Restrict function execution to least-privilege roles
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
revoke execute on function public.clear_user_feed_history() from public, anon;

grant execute on function public.increment_video_views(uuid) to anon, authenticated;
grant execute on function public.increment_video_shares(uuid) to anon, authenticated;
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

commit;

-- Reload PostgREST schema cache
notify pgrst, 'reload schema';
