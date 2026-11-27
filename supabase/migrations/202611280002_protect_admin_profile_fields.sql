-- Prevent normal app sessions from editing privileged subscription / moderation fields.
revoke insert, update on table public.poco_profiles from anon, authenticated;
grant insert (user_id, account_id, display_name, username, avatar_url, nickname, created_at, updated_at)
  on table public.poco_profiles to authenticated;
grant update (display_name, username, avatar_url, nickname, updated_at)
  on table public.poco_profiles to authenticated;
