-- =============================================================================
-- BLADE MEDIA, FEED & STORAGE OPTIMIZATION MIGRATION (IDEMPOTENT)
-- Adds composite/partial feed & engagement indexes, comment-count sync trigger +
-- RPC, and a strictly private storage bucket ('private-videos') with owner RLS.
-- =============================================================================

-- 1. Performance Indexes for Paginated Feeds & User-State Lookups
create index if not exists idx_videos_public_approved_created
  on public.videos (created_at desc, id desc)
  where privacy = 'public' and moderation_status = 'approved';

create index if not exists idx_videos_user_created
  on public.videos (user_id, created_at desc, id desc);

create index if not exists idx_likes_user_video
  on public.likes (user_id, video_id);

create index if not exists idx_saved_videos_user_video
  on public.saved_videos (user_id, video_id);

create index if not exists idx_followers_follower_following
  on public.followers (follower_id, following_id);

create index if not exists idx_blocked_users_blocker
  on public.blocked_users (blocker_id, blocked_id);

-- 2. Authoritative Comment Count Sync RPC & Trigger (eliminates per-page count scans)
create or replace function public.sync_video_comments_count(p_video_id uuid)
returns integer
language plpgsql
security definer
set search_path = public
as $$
declare
  v_count integer := 0;
begin
  if p_video_id is null then
    return 0;
  end if;
  select count(*)::integer
  into v_count
  from public.comments
  where video_id = p_video_id;

  update public.videos
  set comments_count = v_count
  where id = p_video_id;

  return v_count;
end;
$$;

create or replace function public.sync_video_comments_count_trigger()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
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

revoke execute on function public.sync_video_comments_count(uuid) from public, anon;
grant execute on function public.sync_video_comments_count(uuid) to authenticated;

-- 3. Strictly Private Storage Bucket ('private-videos') + Owner-Only RLS
insert into storage.buckets (id, name, public)
values ('private-videos', 'private-videos', false)
on conflict (id) do update set public = false;

drop policy if exists "Owner read private videos storage" on storage.objects;
create policy "Owner read private videos storage"
  on storage.objects
  for select
  using (
    bucket_id = 'private-videos'
    and auth.role() = 'authenticated'
    and auth.uid()::text = (storage.foldername(name))[1]
  );

drop policy if exists "Owner upload private videos storage" on storage.objects;
create policy "Owner upload private videos storage"
  on storage.objects
  for insert
  with check (
    bucket_id = 'private-videos'
    and auth.role() = 'authenticated'
    and auth.uid()::text = (storage.foldername(name))[1]
  );

drop policy if exists "Owner update private videos storage" on storage.objects;
create policy "Owner update private videos storage"
  on storage.objects
  for update
  using (
    bucket_id = 'private-videos'
    and auth.role() = 'authenticated'
    and auth.uid()::text = (storage.foldername(name))[1]
  )
  with check (
    bucket_id = 'private-videos'
    and auth.role() = 'authenticated'
    and auth.uid()::text = (storage.foldername(name))[1]
  );

drop policy if exists "Owner delete private videos storage" on storage.objects;
create policy "Owner delete private videos storage"
  on storage.objects
  for delete
  using (
    bucket_id = 'private-videos'
    and auth.role() = 'authenticated'
    and auth.uid()::text = (storage.foldername(name))[1]
  );

notify pgrst, 'reload schema';
