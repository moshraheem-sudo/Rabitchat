-- 0004_rpcs_and_triggers.sql
-- Triggers and SECURITY DEFINER RPC functions for atomic conversation/group creation,
-- user search, read receipts, and disappearing message cleanup.

CREATE OR REPLACE FUNCTION public.touch_updated_at()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_profiles_updated_at ON public.profiles;
CREATE TRIGGER trg_profiles_updated_at
    BEFORE UPDATE ON public.profiles
    FOR EACH ROW EXECUTE FUNCTION public.touch_updated_at();

DROP TRIGGER IF EXISTS trg_conversations_updated_at ON public.conversations;
CREATE TRIGGER trg_conversations_updated_at
    BEFORE UPDATE ON public.conversations
    FOR EACH ROW EXECUTE FUNCTION public.touch_updated_at();

DROP TRIGGER IF EXISTS trg_messages_updated_at ON public.messages;
CREATE TRIGGER trg_messages_updated_at
    BEFORE UPDATE ON public.messages
    FOR EACH ROW EXECUTE FUNCTION public.touch_updated_at();

CREATE OR REPLACE FUNCTION public.on_message_inserted()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
    UPDATE public.conversations
    SET last_message_at = GREATEST(last_message_at, NEW.created_at),
        updated_at = now()
    WHERE id = NEW.conversation_id;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_on_message_inserted ON public.messages;
CREATE TRIGGER trg_on_message_inserted
    AFTER INSERT ON public.messages
    FOR EACH ROW EXECUTE FUNCTION public.on_message_inserted();

-- Auto-bootstrap profile row on new auth.users signup if metadata was passed
CREATE OR REPLACE FUNCTION public.handle_new_user()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    meta_name text;
    meta_peer_id text;
    meta_pub_key text;
    meta_fp text;
    meta_username text;
BEGIN
    meta_name := COALESCE(NULLIF(trim(NEW.raw_user_meta_data ->> 'display_name'), ''), split_part(NEW.email, '@', 1), 'Rabit User');
    meta_peer_id := COALESCE(NULLIF(trim(NEW.raw_user_meta_data ->> 'peer_id'), ''), 'RBT-' || upper(substr(replace(NEW.id::text, '-', ''), 1, 16)));
    meta_pub_key := COALESCE(NULLIF(trim(NEW.raw_user_meta_data ->> 'public_key_b64'), ''), '');
    meta_fp := COALESCE(NULLIF(trim(NEW.raw_user_meta_data ->> 'fingerprint'), ''), 'PENDING');
    meta_username := NULLIF(lower(trim(NEW.raw_user_meta_data ->> 'username')), '');

    INSERT INTO public.profiles (
        id, username, display_name, bio, peer_id, public_key_b64, fingerprint, is_online, last_seen_at
    )
    VALUES (
        NEW.id,
        meta_username,
        left(meta_name, 60),
        '',
        meta_peer_id,
        meta_pub_key,
        meta_fp,
        true,
        now()
    )
    ON CONFLICT (id) DO NOTHING;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS on_auth_user_created ON auth.users;
CREATE TRIGGER on_auth_user_created
    AFTER INSERT ON auth.users
    FOR EACH ROW EXECUTE FUNCTION public.handle_new_user();

-- Canonical 1-on-1 Direct Conversation RPC
CREATE OR REPLACE FUNCTION public.create_or_get_direct_conversation(p_other_user_id uuid)
RETURNS public.conversations
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_me uuid := auth.uid();
    v_conv public.conversations;
    v_pair_key text;
BEGIN
    IF v_me IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;
    IF p_other_user_id IS NULL OR p_other_user_id = v_me THEN
        RAISE EXCEPTION 'Invalid target user';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM public.profiles WHERE id = p_other_user_id) THEN
        RAISE EXCEPTION 'Target profile not found';
    END IF;

    IF v_me::text < p_other_user_id::text THEN
        v_pair_key := 'dm:' || v_me::text || ':' || p_other_user_id::text;
    ELSE
        v_pair_key := 'dm:' || p_other_user_id::text || ':' || v_me::text;
    END IF;

    SELECT * INTO v_conv
    FROM public.conversations
    WHERE client_conv_id = v_pair_key;

    IF NOT FOUND THEN
        INSERT INTO public.conversations (client_conv_id, is_group, title, created_by)
        VALUES (v_pair_key, false, '', v_me)
        ON CONFLICT (client_conv_id) DO UPDATE SET updated_at = now()
        RETURNING * INTO v_conv;
    END IF;

    INSERT INTO public.conversation_members (conversation_id, user_id, role)
    VALUES
        (v_conv.id, v_me, 'owner'),
        (v_conv.id, p_other_user_id, 'member')
    ON CONFLICT (conversation_id, user_id) DO NOTHING;

    RETURN v_conv;
END;
$$;

-- Atomic Group Conversation Creation with Per-Member Wrapped E2EE Keys
CREATE OR REPLACE FUNCTION public.create_group_conversation(
    p_client_conv_id text,
    p_title text,
    p_member_ids uuid[],
    p_encrypted_keys jsonb DEFAULT '{}'::jsonb,
    p_sender_pub_key text DEFAULT ''
)
RETURNS public.conversations
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_me uuid := auth.uid();
    v_conv public.conversations;
    v_uid uuid;
BEGIN
    IF v_me IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;
    IF p_title IS NULL OR char_length(trim(p_title)) = 0 THEN
        RAISE EXCEPTION 'Group title required';
    END IF;

    INSERT INTO public.conversations (client_conv_id, is_group, title, created_by)
    VALUES (p_client_conv_id, true, left(trim(p_title), 80), v_me)
    RETURNING * INTO v_conv;

    INSERT INTO public.conversation_members (
        conversation_id, user_id, role, encrypted_group_key, key_sender_public_key_b64
    )
    VALUES (
        v_conv.id,
        v_me,
        'owner',
        p_encrypted_keys ->> v_me::text,
        NULLIF(p_sender_pub_key, '')
    )
    ON CONFLICT (conversation_id, user_id) DO NOTHING;

    IF p_member_ids IS NOT NULL THEN
        FOREACH v_uid IN ARRAY p_member_ids LOOP
            IF v_uid IS NOT NULL AND v_uid <> v_me THEN
                INSERT INTO public.conversation_members (
                    conversation_id, user_id, role, encrypted_group_key, key_sender_public_key_b64
                )
                VALUES (
                    v_conv.id,
                    v_uid,
                    'member',
                    p_encrypted_keys ->> v_uid::text,
                    NULLIF(p_sender_pub_key, '')
                )
                ON CONFLICT (conversation_id, user_id) DO NOTHING;
            END IF;
        END LOOP;
    END IF;

    RETURN v_conv;
END;
$$;

-- Search public profiles by username, display_name, or Rabit Peer ID
CREATE OR REPLACE FUNCTION public.search_profiles(p_query text)
RETURNS SETOF public.profiles
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
    SELECT p.*
    FROM public.profiles p
    WHERE auth.uid() IS NOT NULL
      AND p.id <> auth.uid()
      AND (
          lower(COALESCE(p.username, '')) LIKE '%' || lower(trim(p_query)) || '%'
          OR lower(p.display_name) LIKE '%' || lower(trim(p_query)) || '%'
          OR upper(p.peer_id) = upper(trim(p_query))
      )
    ORDER BY p.is_online DESC, p.last_seen_at DESC
    LIMIT 25;
$$;

-- Mark incoming messages in a conversation as READ and record receipts
CREATE OR REPLACE FUNCTION public.mark_conversation_messages_read(p_conversation_id uuid)
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_me uuid := auth.uid();
    v_count integer := 0;
BEGIN
    IF v_me IS NULL OR NOT public.is_conversation_member(p_conversation_id, v_me) THEN
        RETURN 0;
    END IF;

    INSERT INTO public.message_receipts (message_id, user_id, delivered_at, read_at)
    SELECT m.id, v_me, now(), now()
    FROM public.messages m
    WHERE m.conversation_id = p_conversation_id
      AND m.sender_id <> v_me
    ON CONFLICT (message_id, user_id) DO UPDATE
        SET delivered_at = COALESCE(public.message_receipts.delivered_at, now()),
            read_at = now();

    UPDATE public.messages
    SET status = 'READ', updated_at = now()
    WHERE conversation_id = p_conversation_id
      AND sender_id <> v_me
      AND status IN ('SENT', 'DELIVERED');

    GET DIAGNOSTICS v_count = ROW_COUNT;

    UPDATE public.conversation_members
    SET last_read_at = now()
    WHERE conversation_id = p_conversation_id
      AND user_id = v_me;

    RETURN v_count;
END;
$$;

-- Purge expired disappearing messages
CREATE OR REPLACE FUNCTION public.purge_expired_messages()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_deleted integer := 0;
BEGIN
    DELETE FROM public.messages
    WHERE expires_at IS NOT NULL
      AND expires_at <= now();
    GET DIAGNOSTICS v_deleted = ROW_COUNT;
    RETURN v_deleted;
END;
$$;
