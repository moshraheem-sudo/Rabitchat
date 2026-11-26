-- 0002_rls_and_realtime_auth.sql
-- Zero-trust Row Level Security (RLS) policies + Private Realtime Broadcast/Presence authorization

-- Helper functions (SECURITY DEFINER avoids infinite recursion inside RLS policies)
CREATE OR REPLACE FUNCTION public.is_conversation_member(_conv_id uuid, _user_id uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
    SELECT EXISTS (
        SELECT 1
        FROM public.conversation_members cm
        WHERE cm.conversation_id = _conv_id
          AND cm.user_id = _user_id
    );
$$;

CREATE OR REPLACE FUNCTION public.is_conversation_admin(_conv_id uuid, _user_id uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
    SELECT EXISTS (
        SELECT 1
        FROM public.conversation_members cm
        WHERE cm.conversation_id = _conv_id
          AND cm.user_id = _user_id
          AND cm.role IN ('owner', 'admin')
    );
$$;

CREATE OR REPLACE FUNCTION public.can_access_realtime_topic(_topic text, _user_id uuid)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    prefix text;
    target_id text;
BEGIN
    IF _user_id IS NULL OR _topic IS NULL THEN
        RETURN false;
    END IF;

    prefix := split_part(_topic, ':', 1);
    target_id := split_part(_topic, ':', 2);

    IF prefix = 'presence' AND target_id = 'global' THEN
        RETURN true;
    ELSIF prefix = 'signaling' THEN
        RETURN target_id = _user_id::text;
    ELSIF prefix = 'room' THEN
        BEGIN
            RETURN public.is_conversation_member(target_id::uuid, _user_id);
        EXCEPTION WHEN invalid_text_representation THEN
            RETURN false;
        END;
    END IF;

    RETURN false;
END;
$$;

CREATE OR REPLACE FUNCTION public.can_broadcast_realtime_topic(_topic text, _user_id uuid)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    prefix text;
    target_id text;
BEGIN
    IF _user_id IS NULL OR _topic IS NULL THEN
        RETURN false;
    END IF;

    prefix := split_part(_topic, ':', 1);
    target_id := split_part(_topic, ':', 2);

    IF prefix = 'presence' AND target_id = 'global' THEN
        RETURN true;
    ELSIF prefix = 'room' THEN
        BEGIN
            RETURN public.is_conversation_member(target_id::uuid, _user_id);
        EXCEPTION WHEN invalid_text_representation THEN
            RETURN false;
        END;
    ELSIF prefix = 'signaling' THEN
        BEGIN
            RETURN EXISTS (
                SELECT 1 FROM public.profiles p
                WHERE p.id = target_id::uuid
            ) AND NOT EXISTS (
                SELECT 1 FROM public.user_contacts uc
                WHERE uc.owner_id = target_id::uuid
                  AND uc.contact_user_id = _user_id
                  AND uc.blocked = true
            );
        EXCEPTION WHEN invalid_text_representation THEN
            RETURN false;
        END;
    END IF;

    RETURN false;
END;
$$;

-- Enable RLS on ALL public tables
ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_contacts ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.conversations ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.conversation_members ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.messages ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.message_receipts ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.call_logs ENABLE ROW LEVEL SECURITY;

-- 1. Profiles Policies
DROP POLICY IF EXISTS "profiles_select_authenticated" ON public.profiles;
CREATE POLICY "profiles_select_authenticated"
    ON public.profiles FOR SELECT
    TO authenticated
    USING (true);

DROP POLICY IF EXISTS "profiles_insert_own" ON public.profiles;
CREATE POLICY "profiles_insert_own"
    ON public.profiles FOR INSERT
    TO authenticated
    WITH CHECK (auth.uid() = id);

DROP POLICY IF EXISTS "profiles_update_own" ON public.profiles;
CREATE POLICY "profiles_update_own"
    ON public.profiles FOR UPDATE
    TO authenticated
    USING (auth.uid() = id)
    WITH CHECK (auth.uid() = id);

-- 2. User Contacts Policies (strictly owner-scoped)
DROP POLICY IF EXISTS "user_contacts_owner_all" ON public.user_contacts;
CREATE POLICY "user_contacts_owner_all"
    ON public.user_contacts FOR ALL
    TO authenticated
    USING (auth.uid() = owner_id)
    WITH CHECK (auth.uid() = owner_id);

-- 3. Conversations Policies
DROP POLICY IF EXISTS "conversations_select_members" ON public.conversations;
CREATE POLICY "conversations_select_members"
    ON public.conversations FOR SELECT
    TO authenticated
    USING (public.is_conversation_member(id, auth.uid()) OR created_by = auth.uid());

DROP POLICY IF EXISTS "conversations_insert_creator" ON public.conversations;
CREATE POLICY "conversations_insert_creator"
    ON public.conversations FOR INSERT
    TO authenticated
    WITH CHECK (created_by = auth.uid());

DROP POLICY IF EXISTS "conversations_update_members" ON public.conversations;
DROP POLICY IF EXISTS "conversations_update_authorized" ON public.conversations;
CREATE POLICY "conversations_update_authorized"
    ON public.conversations FOR UPDATE
    TO authenticated
    USING (
        public.is_conversation_admin(id, auth.uid())
        OR (NOT is_group AND public.is_conversation_member(id, auth.uid()))
    )
    WITH CHECK (
        public.is_conversation_admin(id, auth.uid())
        OR (NOT is_group AND public.is_conversation_member(id, auth.uid()))
    );

DROP POLICY IF EXISTS "conversations_delete_admin" ON public.conversations;
CREATE POLICY "conversations_delete_admin"
    ON public.conversations FOR DELETE
    TO authenticated
    USING (public.is_conversation_admin(id, auth.uid()) OR created_by = auth.uid());

-- 4. Conversation Members Policies
DROP POLICY IF EXISTS "conversation_members_select_member" ON public.conversation_members;
CREATE POLICY "conversation_members_select_member"
    ON public.conversation_members FOR SELECT
    TO authenticated
    USING (public.is_conversation_member(conversation_id, auth.uid()));

DROP POLICY IF EXISTS "conversation_members_insert_admin_or_self" ON public.conversation_members;
DROP POLICY IF EXISTS "conversation_members_insert_admin_or_creator" ON public.conversation_members;
CREATE POLICY "conversation_members_insert_admin_or_creator"
    ON public.conversation_members FOR INSERT
    TO authenticated
    WITH CHECK (
        public.is_conversation_admin(conversation_id, auth.uid())
        OR (
            user_id = auth.uid()
            AND EXISTS (
                SELECT 1 FROM public.conversations c
                WHERE c.id = conversation_id
                  AND c.created_by = auth.uid()
            )
        )
    );

DROP POLICY IF EXISTS "conversation_members_update_self_or_admin" ON public.conversation_members;
CREATE POLICY "conversation_members_update_self_or_admin"
    ON public.conversation_members FOR UPDATE
    TO authenticated
    USING (
        user_id = auth.uid()
        OR public.is_conversation_admin(conversation_id, auth.uid())
    )
    WITH CHECK (
        user_id = auth.uid()
        OR public.is_conversation_admin(conversation_id, auth.uid())
    );

DROP POLICY IF EXISTS "conversation_members_delete_self_or_admin" ON public.conversation_members;
CREATE POLICY "conversation_members_delete_self_or_admin"
    ON public.conversation_members FOR DELETE
    TO authenticated
    USING (
        user_id = auth.uid()
        OR public.is_conversation_admin(conversation_id, auth.uid())
    );

-- 5. Messages Policies
-- Column-level mutability is strictly enforced by trigger trg_enforce_message_update_permissions:
-- only sender can edit content/media; only sender/admin can soft-delete; members can update reactions/read status.
DROP POLICY IF EXISTS "messages_select_member" ON public.messages;
CREATE POLICY "messages_select_member"
    ON public.messages FOR SELECT
    TO authenticated
    USING (public.is_conversation_member(conversation_id, auth.uid()));

DROP POLICY IF EXISTS "messages_insert_member_sender" ON public.messages;
CREATE POLICY "messages_insert_member_sender"
    ON public.messages FOR INSERT
    TO authenticated
    WITH CHECK (
        sender_id = auth.uid()
        AND public.is_conversation_member(conversation_id, auth.uid())
    );

DROP POLICY IF EXISTS "messages_update_member" ON public.messages;
CREATE POLICY "messages_update_member"
    ON public.messages FOR UPDATE
    TO authenticated
    USING (public.is_conversation_member(conversation_id, auth.uid()))
    WITH CHECK (public.is_conversation_member(conversation_id, auth.uid()));

DROP POLICY IF EXISTS "messages_delete_sender_or_admin" ON public.messages;
CREATE POLICY "messages_delete_sender_or_admin"
    ON public.messages FOR DELETE
    TO authenticated
    USING (
        sender_id = auth.uid()
        OR public.is_conversation_admin(conversation_id, auth.uid())
    );

-- 6. Message Receipts Policies
DROP POLICY IF EXISTS "message_receipts_select_member" ON public.message_receipts;
CREATE POLICY "message_receipts_select_member"
    ON public.message_receipts FOR SELECT
    TO authenticated
    USING (
        EXISTS (
            SELECT 1 FROM public.messages m
            WHERE m.id = message_id
              AND public.is_conversation_member(m.conversation_id, auth.uid())
        )
    );

DROP POLICY IF EXISTS "message_receipts_insert_self" ON public.message_receipts;
CREATE POLICY "message_receipts_insert_self"
    ON public.message_receipts FOR INSERT
    TO authenticated
    WITH CHECK (
        user_id = auth.uid()
        AND EXISTS (
            SELECT 1 FROM public.messages m
            WHERE m.id = message_id
              AND public.is_conversation_member(m.conversation_id, auth.uid())
        )
    );

DROP POLICY IF EXISTS "message_receipts_update_self" ON public.message_receipts;
CREATE POLICY "message_receipts_update_self"
    ON public.message_receipts FOR UPDATE
    TO authenticated
    USING (user_id = auth.uid())
    WITH CHECK (user_id = auth.uid());

-- 7. Call Logs Policies
DROP POLICY IF EXISTS "call_logs_select_participants" ON public.call_logs;
CREATE POLICY "call_logs_select_participants"
    ON public.call_logs FOR SELECT
    TO authenticated
    USING (caller_id = auth.uid() OR callee_id = auth.uid());

DROP POLICY IF EXISTS "call_logs_insert_caller" ON public.call_logs;
DROP POLICY IF EXISTS "call_logs_insert_participants" ON public.call_logs;
CREATE POLICY "call_logs_insert_participants"
    ON public.call_logs FOR INSERT
    TO authenticated
    WITH CHECK (caller_id = auth.uid() OR callee_id = auth.uid());

DROP POLICY IF EXISTS "call_logs_update_participants" ON public.call_logs;
CREATE POLICY "call_logs_update_participants"
    ON public.call_logs FOR UPDATE
    TO authenticated
    USING (caller_id = auth.uid() OR callee_id = auth.uid())
    WITH CHECK (caller_id = auth.uid() OR callee_id = auth.uid());

-- 8. Supabase Realtime Authorization (Private Broadcast & Presence channels)
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.tables
        WHERE table_schema = 'realtime' AND table_name = 'messages'
    ) THEN
        ALTER TABLE realtime.messages ENABLE ROW LEVEL SECURITY;

        DROP POLICY IF EXISTS "realtime_messages_select_authorized" ON realtime.messages;
        CREATE POLICY "realtime_messages_select_authorized"
            ON realtime.messages FOR SELECT
            TO authenticated
            USING (public.can_access_realtime_topic(realtime.topic(), auth.uid()));

        DROP POLICY IF EXISTS "realtime_messages_insert_authorized" ON realtime.messages;
        CREATE POLICY "realtime_messages_insert_authorized"
            ON realtime.messages FOR INSERT
            TO authenticated
            WITH CHECK (public.can_broadcast_realtime_topic(realtime.topic(), auth.uid()));
    END IF;
END $$;
