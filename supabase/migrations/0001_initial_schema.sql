-- 0001_initial_schema.sql
-- Core PostgreSQL schema for Rabit (Rabitchat) Central Backend with Client-Side E2EE
-- Private EC keys & SQLCipher passphrases NEVER leave the user's device.

CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- 1. User Profiles (links Supabase Auth user UUID to Rabit P2P Cryptographic Identity)
CREATE TABLE IF NOT EXISTS public.profiles (
    id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
    username text UNIQUE,
    display_name text NOT NULL CHECK (char_length(display_name) BETWEEN 1 AND 60),
    bio text NOT NULL DEFAULT '' CHECK (char_length(bio) <= 200),
    avatar_path text,
    peer_id text UNIQUE NOT NULL,
    public_key_b64 text NOT NULL,
    fingerprint text NOT NULL,
    is_online boolean NOT NULL DEFAULT false,
    last_seen_at timestamptz NOT NULL DEFAULT now(),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_profiles_username ON public.profiles (lower(username));
CREATE UNIQUE INDEX IF NOT EXISTS idx_profiles_username_lower_unique ON public.profiles (lower(username)) WHERE username IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_profiles_peer_id ON public.profiles (peer_id);
CREATE INDEX IF NOT EXISTS idx_profiles_online_last_seen ON public.profiles (is_online DESC, last_seen_at DESC);

-- 2. User Contacts & Verification State (tracks safety-number verification & blocklist)
CREATE TABLE IF NOT EXISTS public.user_contacts (
    owner_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
    contact_user_id uuid REFERENCES public.profiles(id) ON DELETE SET NULL,
    peer_id text NOT NULL,
    display_name text NOT NULL,
    bio text NOT NULL DEFAULT '',
    public_key_b64 text NOT NULL,
    fingerprint text NOT NULL,
    verified boolean NOT NULL DEFAULT false,
    blocked boolean NOT NULL DEFAULT false,
    added_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, peer_id)
);

CREATE INDEX IF NOT EXISTS idx_user_contacts_owner ON public.user_contacts (owner_id);
CREATE INDEX IF NOT EXISTS idx_user_contacts_contact_user ON public.user_contacts (contact_user_id);

-- 3. Conversations (1-on-1 Direct & Encrypted Mesh/Cloud Groups)
CREATE TABLE IF NOT EXISTS public.conversations (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    client_conv_id text UNIQUE NOT NULL,
    is_group boolean NOT NULL DEFAULT false,
    title text NOT NULL DEFAULT '',
    avatar_path text,
    created_by uuid REFERENCES public.profiles(id) ON DELETE SET NULL,
    disappearing_seconds bigint NOT NULL DEFAULT 0 CHECK (disappearing_seconds >= 0),
    pinned_message_client_id text,
    last_message_at timestamptz NOT NULL DEFAULT now(),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_conversations_client_conv_id ON public.conversations (client_conv_id);
CREATE INDEX IF NOT EXISTS idx_conversations_last_message_at ON public.conversations (last_message_at DESC);
CREATE INDEX IF NOT EXISTS idx_conversations_created_by ON public.conversations (created_by);

-- 4. Conversation Members (roles, per-member E2EE group key envelope, per-user mute/pin)
CREATE TABLE IF NOT EXISTS public.conversation_members (
    conversation_id uuid NOT NULL REFERENCES public.conversations(id) ON DELETE CASCADE,
    user_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
    role text NOT NULL DEFAULT 'member' CHECK (role IN ('owner', 'admin', 'member')),
    encrypted_group_key text,
    key_sender_public_key_b64 text,
    pinned boolean NOT NULL DEFAULT false,
    muted boolean NOT NULL DEFAULT false,
    last_read_at timestamptz,
    joined_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (conversation_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_conversation_members_user ON public.conversation_members (user_id, conversation_id);

-- 5. Encrypted Messages (server stores client-side E2EE ciphertext, NEVER plaintext)
CREATE TABLE IF NOT EXISTS public.messages (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    client_msg_id text UNIQUE NOT NULL,
    conversation_id uuid NOT NULL REFERENCES public.conversations(id) ON DELETE CASCADE,
    sender_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
    sender_peer_id text NOT NULL,
    sender_name text NOT NULL,
    msg_type text NOT NULL DEFAULT 'TEXT'
        CHECK (msg_type IN ('TEXT', 'IMAGE', 'VIDEO', 'VOICE', 'FILE', 'SYSTEM')),
    encrypted_content text NOT NULL,
    encrypted_file_meta text,
    storage_path text,
    reply_to_client_msg_id text,
    reactions_json text NOT NULL DEFAULT '{}',
    status text NOT NULL DEFAULT 'SENT'
        CHECK (status IN ('PENDING', 'SENT', 'DELIVERED', 'READ', 'FAILED')),
    is_edited boolean NOT NULL DEFAULT false,
    is_deleted boolean NOT NULL DEFAULT false,
    expires_at timestamptz,
    client_timestamp_ms bigint NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_messages_conv_created ON public.messages (conversation_id, created_at ASC);
CREATE INDEX IF NOT EXISTS idx_messages_conv_client_ts ON public.messages (conversation_id, client_timestamp_ms ASC);
CREATE INDEX IF NOT EXISTS idx_messages_client_msg_id ON public.messages (client_msg_id);
CREATE INDEX IF NOT EXISTS idx_messages_sender_id ON public.messages (sender_id);
CREATE INDEX IF NOT EXISTS idx_messages_conv_status ON public.messages (conversation_id, status);
CREATE INDEX IF NOT EXISTS idx_messages_expires_at ON public.messages (expires_at) WHERE expires_at IS NOT NULL;

-- 6. Delivery & Read Receipts
CREATE TABLE IF NOT EXISTS public.message_receipts (
    message_id uuid NOT NULL REFERENCES public.messages(id) ON DELETE CASCADE,
    user_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
    delivered_at timestamptz,
    read_at timestamptz,
    PRIMARY KEY (message_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_message_receipts_user ON public.message_receipts (user_id);

-- 7. Call History & Signaling Audit Logs (media itself remains strictly P2P WebRTC DTLS-SRTP)
CREATE TABLE IF NOT EXISTS public.call_logs (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    call_id text UNIQUE NOT NULL,
    conversation_id uuid REFERENCES public.conversations(id) ON DELETE SET NULL,
    caller_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
    callee_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
    call_type text NOT NULL CHECK (call_type IN ('audio', 'video')),
    status text NOT NULL DEFAULT 'initiated'
        CHECK (status IN ('initiated', 'ringing', 'connected', 'ended', 'missed', 'declined')),
    started_at timestamptz NOT NULL DEFAULT now(),
    ended_at timestamptz,
    duration_seconds integer NOT NULL DEFAULT 0 CHECK (duration_seconds >= 0)
);

CREATE INDEX IF NOT EXISTS idx_call_logs_caller ON public.call_logs (caller_id, started_at DESC);
CREATE INDEX IF NOT EXISTS idx_call_logs_callee ON public.call_logs (callee_id, started_at DESC);

-- Ensure full row images for Realtime UPDATE/DELETE broadcasts
ALTER TABLE public.profiles REPLICA IDENTITY FULL;
ALTER TABLE public.conversations REPLICA IDENTITY FULL;
ALTER TABLE public.conversation_members REPLICA IDENTITY FULL;
ALTER TABLE public.messages REPLICA IDENTITY FULL;
ALTER TABLE public.message_receipts REPLICA IDENTITY FULL;
ALTER TABLE public.call_logs REPLICA IDENTITY FULL;

-- Enable Postgres Changes publication for Realtime sync (idempotent)
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'supabase_realtime') THEN
        IF NOT EXISTS (
            SELECT 1 FROM pg_publication_tables
            WHERE pubname = 'supabase_realtime' AND schemaname = 'public' AND tablename = 'messages'
        ) THEN
            ALTER PUBLICATION supabase_realtime ADD TABLE public.messages;
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM pg_publication_tables
            WHERE pubname = 'supabase_realtime' AND schemaname = 'public' AND tablename = 'conversations'
        ) THEN
            ALTER PUBLICATION supabase_realtime ADD TABLE public.conversations;
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM pg_publication_tables
            WHERE pubname = 'supabase_realtime' AND schemaname = 'public' AND tablename = 'conversation_members'
        ) THEN
            ALTER PUBLICATION supabase_realtime ADD TABLE public.conversation_members;
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM pg_publication_tables
            WHERE pubname = 'supabase_realtime' AND schemaname = 'public' AND tablename = 'message_receipts'
        ) THEN
            ALTER PUBLICATION supabase_realtime ADD TABLE public.message_receipts;
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM pg_publication_tables
            WHERE pubname = 'supabase_realtime' AND schemaname = 'public' AND tablename = 'call_logs'
        ) THEN
            ALTER PUBLICATION supabase_realtime ADD TABLE public.call_logs;
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM pg_publication_tables
            WHERE pubname = 'supabase_realtime' AND schemaname = 'public' AND tablename = 'profiles'
        ) THEN
            ALTER PUBLICATION supabase_realtime ADD TABLE public.profiles;
        END IF;
    END IF;
END $$;
