-- MuChi Admin backend schema. Applied to the active NiChi project.
alter table public.poco_profiles
  add column if not exists plan text not null default 'free',
  add column if not exists pro_expires_at timestamptz,
  add column if not exists pro_permanent boolean not null default false,
  add column if not exists status text not null default 'active',
  add column if not exists ban_reason text,
  add column if not exists daily_used integer not null default 0,
  add column if not exists api_error text,
  add column if not exists api_error_count integer not null default 0;

alter table public.poco_profiles drop constraint if exists poco_profiles_plan_check;
alter table public.poco_profiles add constraint poco_profiles_plan_check check (plan in ('free','pro'));
alter table public.poco_profiles drop constraint if exists poco_profiles_status_check;
alter table public.poco_profiles add constraint poco_profiles_status_check check (status in ('active','banned'));
alter table public.poco_profiles drop constraint if exists poco_profiles_daily_used_check;
alter table public.poco_profiles add constraint poco_profiles_daily_used_check check (daily_used >= 0);

create table if not exists public.error_logs (
  id bigint generated always as identity primary key,
  user_id uuid references auth.users(id) on delete set null,
  account_id text,
  http_status integer,
  error_code text,
  message text not null default '',
  source text not null default 'app',
  created_at timestamptz not null default now()
);
create index if not exists error_logs_created_at_idx on public.error_logs(created_at desc);
create index if not exists error_logs_user_id_idx on public.error_logs(user_id);

create table if not exists public.tickets (
  id uuid primary key default gen_random_uuid(),
  user_id uuid references auth.users(id) on delete set null,
  account_id text,
  category text not null default 'support',
  subject text not null default '',
  message text not null,
  status text not null default 'open',
  admin_reply text,
  replied_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  constraint tickets_status_check check (status in ('open','in_progress','answered','closed'))
);
create index if not exists tickets_created_at_idx on public.tickets(created_at desc);
create index if not exists tickets_status_idx on public.tickets(status);

create table if not exists public.transactions (
  id uuid primary key default gen_random_uuid(),
  user_id uuid references auth.users(id) on delete set null,
  account_id text,
  provider text not null default 'manual',
  transaction_ref text,
  amount bigint not null default 0,
  currency text not null default 'VND',
  status text not null default 'pending',
  plan_days integer,
  note text,
  metadata jsonb not null default '{}'::jsonb,
  created_at timestamptz not null default now(),
  completed_at timestamptz,
  constraint transactions_status_check check (status in ('pending','success','failed','cancelled'))
);
create index if not exists transactions_created_at_idx on public.transactions(created_at desc);
create index if not exists transactions_status_idx on public.transactions(status);

create table if not exists public.admin_audit_logs (
  id bigint generated always as identity primary key,
  admin_user_id uuid references auth.users(id) on delete set null,
  target_user_id uuid references auth.users(id) on delete set null,
  action text not null,
  details jsonb not null default '{}'::jsonb,
  created_at timestamptz not null default now()
);
create index if not exists admin_audit_logs_created_at_idx on public.admin_audit_logs(created_at desc);

alter table public.error_logs enable row level security;
alter table public.tickets enable row level security;
alter table public.transactions enable row level security;
alter table public.admin_audit_logs enable row level security;
revoke all on public.error_logs, public.tickets, public.transactions, public.admin_audit_logs from anon, authenticated;
grant all on public.error_logs, public.tickets, public.transactions, public.admin_audit_logs to service_role;
grant usage, select on sequence public.error_logs_id_seq, public.admin_audit_logs_id_seq to service_role;

create or replace function public.admin_grant_pro(p_user_id uuid, p_days integer default null, p_permanent boolean default false)
returns timestamptz language plpgsql security definer set search_path = public
as $$
declare v_expiry timestamptz;
begin
  if p_permanent then
    update public.poco_profiles set plan='pro', pro_permanent=true, pro_expires_at=null, updated_at=now()
    where user_id=p_user_id;
    if not found then raise exception 'Profile not found'; end if;
    return null;
  end if;
  if p_days not in (30,90) then raise exception 'p_days must be 30 or 90'; end if;
  update public.poco_profiles
    set plan='pro', pro_permanent=false,
        pro_expires_at=greatest(coalesce(pro_expires_at,now()),now()) + make_interval(days => p_days),
        updated_at=now()
    where user_id=p_user_id returning pro_expires_at into v_expiry;
  if not found then raise exception 'Profile not found'; end if;
  return v_expiry;
end;
$$;
revoke all on function public.admin_grant_pro(uuid,integer,boolean) from public, anon, authenticated;
grant execute on function public.admin_grant_pro(uuid,integer,boolean) to service_role;
