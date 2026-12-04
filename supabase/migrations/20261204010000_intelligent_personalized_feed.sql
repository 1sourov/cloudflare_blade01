-- =============================================================================
-- BLADE INTELLIGENT PERSONALIZED VIDEO FEED & WATCH-TIME LEARNING MIGRATION
-- Idempotent upgrade reusing existing tables (videos, users, likes, comments,
-- saved_videos, followers, user_feed_state, user_watch_history).
-- =============================================================================

-- 1. Enrich existing user_watch_history with normalized watch-time & skip/repeat metrics
alter table public.user_watch_history
  add column if not exists video_duration_ms bigint not null default 0;
alter table public.user_watch_history
  add column if not exists completion_rate double precision not null default 0.0;
alter table public.user_watch_history
  add column if not exists skip_count integer not null default 0;
alter table public.user_watch_history
  add column if not exists repeat_count integer not null default 0;

-- 2. Performance indexes for fast scalable personalization & feed pagination
create index if not exists idx_user_watch_history_user_weight
  on public.user_watch_history (user_id, last_watched_at desc, signal_weight);
create index if not exists idx_likes_user_created
  on public.likes (user_id, created_at desc);
create index if not exists idx_comments_user_created
  on public.comments (user_id, created_at desc);
create index if not exists idx_saved_videos_user_created
  on public.saved_videos (user_id, created_at desc);
create index if not exists idx_followers_follower_following
  on public.followers (follower_id, following_id);
create index if not exists idx_videos_user_created
  on public.videos (user_id, created_at desc)
  where moderation_status = 'approved' and privacy = 'public';

-- 3. Expand category affinity graph (football/soccer, cooking, tech, comedy, etc.)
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

-- 4. Upgrade record_user_video_watch to normalize watch time against video duration,
-- track >=20s engagement, completion rate, quick skips, and repeated loops.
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

-- 5. Intelligent multi-signal personalized ranking RPC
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
  with user_interactions as (
    -- Real-time watch history with duration (>=20s), completion, repeat & skip signals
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
            -- 1. Category & affiliated-topic user interest
            coalesce((
              select sum(
                case
                  when lower(trim(coalesce(c.category, ''))) = ucs.cat then ucs.cat_score * 2.2
                  else public.blade_are_categories_affiliated(c.category, ucs.cat) * ucs.cat_score * 1.15
                end
              )
              from user_category_scores ucs
            ), 0.0)
            -- 2. Token / hashtag / caption interest learned from watch time, likes, comments & skips
            + coalesce((
              select sum(uts.tok_score) * 1.4
              from unnest(c.tokens) tk
              join user_token_scores uts on uts.tok = tk
            ), 0.0)
            -- 3. Creator preference & followed creator boost
            + coalesce((
              select ucs.creator_score * 1.5
              from user_creator_scores ucs
              where ucs.creator_id = c.user_id
            ), 0.0)
            -- 4. Freshness boost so newly uploaded videos surface fairly alongside interest matches
            + (
              case
                when c.age_hours <= 6.0 then 58.0
                when c.age_hours <= 24.0 then 42.0
                when c.age_hours <= 72.0 then 26.0
                else greatest(0.0, 16.0 - (c.age_hours / 48.0))
              end
            )
            -- 5. Content quality & balanced engagement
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
            -- 6. Cross-rotation recency cooldown & skip suppression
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

grant execute on function public.blade_are_categories_affiliated(text, text) to anon, authenticated;
grant execute on function public.record_user_video_watch(uuid, text, bigint, boolean, integer) to authenticated;
grant execute on function public.get_personalized_feed_videos(text, integer, uuid, uuid[], integer) to anon, authenticated;

notify pgrst, 'reload schema';
