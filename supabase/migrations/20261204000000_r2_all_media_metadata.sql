-- =============================================================================
-- BLADE CLOUDFLARE R2 FULL MEDIA METADATA MIGRATION (IDEMPOTENT)
-- Extends existing tables (videos, users, messages) without duplicate tables
-- or breaking existing Supabase Storage records.
-- =============================================================================

-- 1. VIDEOS & PHOTOS + VIDEO THUMBNAILS (public.videos)
alter table public.videos add column if not exists r2_object_key text not null default '';
alter table public.videos add column if not exists storage_provider text not null default 'supabase';
alter table public.videos add column if not exists original_filename text not null default '';
alter table public.videos add column if not exists mime_type text not null default '';
alter table public.videos add column if not exists file_size_bytes bigint not null default 0;
alter table public.videos add column if not exists uploaded_at timestamptz default now();
alter table public.videos add column if not exists thumbnail_r2_object_key text not null default '';
alter table public.videos add column if not exists thumbnail_mime_type text not null default '';
alter table public.videos add column if not exists thumbnail_file_size_bytes bigint not null default 0;

create index if not exists idx_videos_r2_object_key
  on public.videos (r2_object_key)
  where r2_object_key <> '';
create index if not exists idx_videos_thumbnail_r2_object_key
  on public.videos (thumbnail_r2_object_key)
  where thumbnail_r2_object_key <> '';

-- 2. PROFILE AVATARS (public.users)
alter table public.users add column if not exists avatar_r2_object_key text not null default '';
alter table public.users add column if not exists avatar_original_filename text not null default '';
alter table public.users add column if not exists avatar_mime_type text not null default '';
alter table public.users add column if not exists avatar_file_size_bytes bigint not null default 0;
alter table public.users add column if not exists avatar_uploaded_at timestamptz;

-- 3. CHAT MEDIA (public.messages)
alter table public.messages add column if not exists media_r2_object_key text not null default '';
alter table public.messages add column if not exists media_original_filename text not null default '';
alter table public.messages add column if not exists media_mime_type text not null default '';
alter table public.messages add column if not exists media_file_size_bytes bigint not null default 0;
alter table public.messages add column if not exists media_uploaded_at timestamptz;
alter table public.messages add column if not exists storage_provider text not null default 'supabase';

create index if not exists idx_messages_media_r2_object_key
  on public.messages (media_r2_object_key)
  where media_r2_object_key <> '';

-- 4. Keep get_personalized_feed_videos synchronized with public.videos (returns setof public.videos)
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
    end if;
  end if;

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
  with candidates as (
    select
      v.*,
      coalesce(
        (select array_agg(distinct lower(trim(ltrim(t, '#'))))
         from unnest(coalesce(v.hashtags, '{}'::text[])) as t
         where trim(ltrim(t, '#')) <> ''),
        '{}'::text[]
      ) as clean_hashtags,
      public.blade_extract_video_tokens(v.category, v.title, v.caption, v.hashtags, v.sound_title) as tokens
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
      ) as related_score
    from candidates c
  ),
  related_waves as (
    select
      s.*,
      row_number() over (partition by s.user_id order by s.related_score desc, s.created_at desc, s.id desc) as creator_wave
    from scored s
    where v_anchor_id is not null and s.related_score > 0.0
  ),
  ranked_related as (
    select
      rw.*,
      row_number() over (order by rw.creator_wave asc, rw.related_score desc, rw.created_at desc, rw.id desc)::double precision as slot_pos
    from related_waves rw
    order by rw.creator_wave asc, rw.related_score desc, rw.created_at desc, rw.id desc
    limit v_limit
  ),
  diverse_waves as (
    select
      s.*,
      row_number() over (partition by s.user_id order by s.created_at desc, s.id desc) as creator_wave
    from scored s
    where v_anchor_id is null or s.related_score <= 0.0
  ),
  ranked_diverse as (
    select
      dw.*,
      (
        case
          when v_anchor_id is null then
            row_number() over (order by dw.creator_wave asc, dw.created_at desc, dw.id desc)::double precision
          else
            (v_streak_offset::double precision + ((row_number() over (order by dw.creator_wave asc, dw.created_at desc, dw.id desc) - 1)::double precision * 4.0) + 0.5)
        end
      ) as slot_pos
    from diverse_waves dw
    order by dw.creator_wave asc, dw.created_at desc, dw.id desc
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
  order by i.slot_pos asc, i.created_at desc, i.id desc
  limit v_limit;
end;
$$;

grant execute on function public.get_personalized_feed_videos(text, integer, uuid, uuid[], integer) to anon, authenticated;

notify pgrst, 'reload schema';
