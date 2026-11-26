-- 01_verify_schema_rls_realtime.sql
-- Transactional SQL Verification Suite for Rabit (Rabitchat) Supabase Schema & RLS.
-- Safe to run in Supabase SQL Editor: wraps simulated users & assertions in BEGIN ... ROLLBACK
-- so no test data persists after verification completes.

BEGIN;

-- 1. Verify all expected tables exist with RLS enabled
DO $$
DECLARE
    t text;
    rls_on boolean;
    required_tables text[] := ARRAY[
        'profiles',
        'user_contacts',
        'conversations',
        'conversation_members',
        'messages',
        'message_receipts',
        'call_logs'
    ];
BEGIN
    FOREACH t IN ARRAY required_tables LOOP
        SELECT relrowsecurity INTO rls_on
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public' AND c.relname = t;

        IF rls_on IS DISTINCT FROM true THEN
            RAISE EXCEPTION 'RLS check failed: public.% does not have row level security enabled', t;
        END IF;
    END LOOP;
END $$;

-- 2. Verify critical indexes exist
DO $$
DECLARE
    idx text;
    required_indexes text[] := ARRAY[
        'idx_profiles_username',
        'idx_profiles_peer_id',
        'idx_conversations_client_conv_id',
        'idx_conversations_last_message_at',
        'idx_conversation_members_user',
        'idx_messages_conv_created',
        'idx_messages_conv_client_ts',
        'idx_messages_client_msg_id',
        'idx_message_receipts_user'
    ];
BEGIN
    FOREACH idx IN ARRAY required_indexes LOOP
        IF NOT EXISTS (
            SELECT 1 FROM pg_indexes WHERE schemaname = 'public' AND indexname = idx
        ) THEN
            RAISE EXCEPTION 'Missing index: public.%', idx;
        END IF;
    END LOOP;
END $$;

-- 3. Verify Realtime publication includes core tables
DO $$
DECLARE
    pub_count integer;
BEGIN
    SELECT count(*) INTO pub_count
    FROM pg_publication_tables
    WHERE pubname = 'supabase_realtime'
      AND schemaname = 'public'
      AND tablename IN ('profiles', 'conversations', 'conversation_members', 'messages', 'message_receipts', 'call_logs');

    IF pub_count < 6 THEN
        RAISE EXCEPTION 'Realtime publication incomplete: expected 6 tables, found %', pub_count;
    END IF;
END $$;

-- 4. Functional & Zero-Trust RLS Simulation (User A, User B, Outsider User C)
DO $$
DECLARE
    u_a uuid := '11111111-1111-4111-8111-111111111111';
    u_b uuid := '22222222-2222-4222-8222-222222222222';
    u_c uuid := '33333333-3333-4333-8333-333333333333';
    v_conv_id uuid;
    v_msg_id uuid;
    v_visible integer;
    v_blocked boolean := false;
BEGIN
    -- Seed 3 auth.users rows (handle_new_user trigger automatically creates public.profiles rows!)
    INSERT INTO auth.users (id, email, raw_user_meta_data, aud, role, created_at, updated_at)
    VALUES
        (u_a, 'alice_test@rabit.invalid', '{"display_name":"Alice","peer_id":"RBT-TEST-ALICE","public_key_b64":"PUB_A","fingerprint":"FP_A"}'::jsonb, 'authenticated', 'authenticated', now(), now()),
        (u_b, 'bob_test@rabit.invalid', '{"display_name":"Bob","peer_id":"RBT-TEST-BOB","public_key_b64":"PUB_B","fingerprint":"FP_B"}'::jsonb, 'authenticated', 'authenticated', now(), now()),
        (u_c, 'eve_test@rabit.invalid', '{"display_name":"Eve","peer_id":"RBT-TEST-EVE","public_key_b64":"PUB_C","fingerprint":"FP_C"}'::jsonb, 'authenticated', 'authenticated', now(), now())
    ON CONFLICT (id) DO NOTHING;

    -- Verify handle_new_user trigger created profiles automatically
    SELECT count(*) INTO v_visible FROM public.profiles WHERE id IN (u_a, u_b, u_c);
    IF v_visible <> 3 THEN
        RAISE EXCEPTION 'handle_new_user trigger failed: expected 3 profiles, got %', v_visible;
    END IF;

    -- Act as authenticated User A: create direct conversation with User B and send message
    PERFORM set_config('request.jwt.claim.sub', u_a::text, true);
    PERFORM set_config('request.jwt.claim.role', 'authenticated', true);
    SET LOCAL ROLE authenticated;

    SELECT (public.create_or_get_direct_conversation(u_b)).id INTO v_conv_id;

    INSERT INTO public.messages (
        client_msg_id, conversation_id, sender_id, sender_peer_id, sender_name,
        msg_type, encrypted_content, client_timestamp_ms
    )
    VALUES (
        'test-msg-verify-001', v_conv_id, u_a, 'RBT-TEST-ALICE', 'Alice',
        'TEXT', '{"v":1,"mode":"ecdh","ct":"CIPHERTEXT_SAMPLE"}', 1760000000000
    )
    RETURNING id INTO v_msg_id;

    -- Act as User B (authorized member): must see conversation & message, cannot tamper with Alice's ciphertext
    PERFORM set_config('request.jwt.claim.sub', u_b::text, true);
    SELECT count(*) INTO v_visible FROM public.messages WHERE id = v_msg_id;
    IF v_visible <> 1 THEN
        RAISE EXCEPTION 'Authorized member B could not read message';
    END IF;

    v_blocked := false;
    BEGIN
        UPDATE public.messages
        SET encrypted_content = 'TAMPERED_BY_B'
        WHERE id = v_msg_id;
    EXCEPTION WHEN OTHERS THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'Security failure: member B was able to overwrite sender A encrypted_content!';
    END IF;

    -- User B CAN mark conversation read (updates receipt & status)
    PERFORM public.mark_conversation_messages_read(v_conv_id);

    -- Act as Outsider User C: must see 0 conversations, 0 messages, and be blocked from joining/sending
    PERFORM set_config('request.jwt.claim.sub', u_c::text, true);
    SELECT count(*) INTO v_visible FROM public.conversations WHERE id = v_conv_id;
    IF v_visible <> 0 THEN
        RAISE EXCEPTION 'RLS leak: outsider C can see private conversation!';
    END IF;

    SELECT count(*) INTO v_visible FROM public.messages WHERE id = v_msg_id;
    IF v_visible <> 0 THEN
        RAISE EXCEPTION 'RLS leak: outsider C can read private messages!';
    END IF;

    v_blocked := false;
    BEGIN
        INSERT INTO public.conversation_members (conversation_id, user_id, role)
        VALUES (v_conv_id, u_c, 'owner');
    EXCEPTION WHEN insufficient_privilege THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'Security failure: outsider C was able to force-join private conversation!';
    END IF;

    v_blocked := false;
    BEGIN
        INSERT INTO public.messages (
            client_msg_id, conversation_id, sender_id, sender_peer_id, sender_name,
            msg_type, encrypted_content, client_timestamp_ms
        )
        VALUES (
            'test-msg-intruder-002', v_conv_id, u_c, 'RBT-TEST-EVE', 'Eve',
            'TEXT', 'MALICIOUS', 1760000001000
        );
    EXCEPTION WHEN insufficient_privilege THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'Security failure: outsider C was able to inject message into private conversation!';
    END IF;

    RESET ROLE;
    RAISE NOTICE 'ALL RABIT SUPABASE SCHEMA, INDEX, TRIGGER, REALTIME & RLS TESTS PASSED SUCCESSFULLY!';
END $$;

ROLLBACK;
