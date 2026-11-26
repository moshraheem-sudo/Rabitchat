# Rabit (Rabitchat) — Supabase Backend Setup & Deployment Guide

This folder contains the complete central Supabase backend for **Rabit**, designed with **hybrid end-to-end encryption (E2EE)**:
- **Client-side E2EE remains intact**: Message bodies, file metadata, and media blobs are encrypted on-device with ECDH P-256 + HKDF-SHA256 + AES-256-GCM (for 1-on-1) or AES-256-GCM wrapped per member (for groups) **before** reaching PostgreSQL or Storage.
- **Private keys never leave the device**: Hardware-backed Android Keystore protects the EC private key and SQLCipher local database passphrase.
- **Local P2P & Cloudflare Worker preserved**: WebRTC DTLS-SRTP media calls, local LAN mDNS discovery, and `cloudflare-worker/signaling-worker.js` remain operational alongside Supabase Auth, PostgREST, Realtime, and Storage.

---

## 1. Directory Structure

```text
supabase/
├── config.toml                                 # Supabase CLI project settings
├── migrations/
│   ├── 0001_initial_schema.sql                 # Tables, indexes, Realtime publication
│   ├── 0002_rls_and_realtime_auth.sql          # Row Level Security + Private Realtime authorization
│   ├── 0003_storage_buckets_and_policies.sql   # Private avatars & chat-media buckets + Storage RLS
│   └── 0004_rpcs_and_triggers.sql              # Atomic RPCs, triggers, cleanup helpers
└── functions/
    ├── webrtc-relay/index.ts                   # Authenticated STUN/TURN & signaling topic helper
    └── account-cleanup/index.ts                # Disappearing-message purge & offline status helper
```

---

## 2. Prerequisites

1. Install [Supabase CLI](https://supabase.com/docs/guides/cli):
   ```bash
   npm install -g supabase
   ```
2. Create a Supabase project at [supabase.com](https://supabase.com/dashboard).

---

## 3. Link & Push Database Migrations

```bash
supabase login
supabase link --project-ref <YOUR_PROJECT_REF>
supabase db push
```

This applies all 4 migrations cleanly:
- Creates `profiles`, `user_contacts`, `conversations`, `conversation_members`, `messages`, `message_receipts`, and `call_logs`.
- Enables Row Level Security (RLS) on every table + `realtime.messages` private channel authorization.
- Creates private storage buckets `avatars` and `chat-media` with folder/membership RLS.
- Installs RPCs (`create_or_get_direct_conversation`, `create_group_conversation`, `search_profiles`, `mark_conversation_messages_read`, `purge_expired_messages`).

---

## 4. Deploy Edge Functions (Optional Enhanced Relay/Cleanup)

```bash
supabase functions deploy webrtc-relay
supabase functions deploy account-cleanup
```

Optional TURN server secrets (if using custom TURN credentials):
```bash
supabase secrets set RABIT_TURN_URL="turn:your-turn-server:443" RABIT_TURN_USER="user" RABIT_TURN_PASS="pass"
```

---

## 5. Configure Android Client Secrets (AI Studio Secrets Panel)

In **Google AI Studio**, open the **Secrets** panel and configure:
- `SUPABASE_URL` → `https://<YOUR_PROJECT_REF>.supabase.co`
- `SUPABASE_PUBLISHABLE_KEY` → Your Supabase **Anon / Publishable Key** (`sb_publishable_...` or `anon` JWT)

> **NEVER** place a `service_role` or `sb_secret_...` key inside `.env` or Android code.

---

## 6. Auth & Password Recovery Notes

- In **Supabase Dashboard → Authentication → URL Configuration**, add:
  - Site URL: `com.aistudio.rabit.q7m4xk://auth-callback`
  - Redirect URLs: `com.aistudio.rabit.q7m4xk://auth-callback`
- In **Authentication → Providers → Email**, ensure Email provider is enabled.
- Optional: Disable "Confirm email" during rapid testing so newly registered accounts sign in immediately, or leave enabled for verified email production rollout.

---

## 7. Security Guarantees

- `auth.uid()` is enforced across all database tables, private Realtime channels (`room:<conversation_uuid>`, `signaling:<user_uuid>`), and Storage paths (`chat-media/<conversation_uuid>/...`).
- `client_msg_id` (`UNIQUE` on `public.messages`) ensures idempotent deduplication across offline retries, P2P DataChannel delivery, and Supabase Realtime sync.
