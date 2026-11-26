-- 0003_storage_buckets_and_policies.sql
-- Storage buckets and strict path-based RLS policies for avatars and client-side encrypted chat media.

INSERT INTO storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
VALUES
    ('avatars', 'avatars', false, 5242880, ARRAY['image/jpeg', 'image/png', 'image/webp']),
    ('chat-media', 'chat-media', false, 52428800, ARRAY['application/octet-stream', 'image/jpeg', 'image/png', 'video/mp4', 'audio/mp4', 'audio/aac', 'application/pdf'])
ON CONFLICT (id) DO UPDATE SET
    public = EXCLUDED.public,
    file_size_limit = EXCLUDED.file_size_limit,
    allowed_mime_types = EXCLUDED.allowed_mime_types;

-- Avatars: <user_id>/avatar.jpg (readable by authenticated users, writable only by owner)
DROP POLICY IF EXISTS "avatars_select_authenticated" ON storage.objects;
CREATE POLICY "avatars_select_authenticated"
    ON storage.objects FOR SELECT
    TO authenticated
    USING (bucket_id = 'avatars');

DROP POLICY IF EXISTS "avatars_insert_own" ON storage.objects;
CREATE POLICY "avatars_insert_own"
    ON storage.objects FOR INSERT
    TO authenticated
    WITH CHECK (
        bucket_id = 'avatars'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );

DROP POLICY IF EXISTS "avatars_update_own" ON storage.objects;
CREATE POLICY "avatars_update_own"
    ON storage.objects FOR UPDATE
    TO authenticated
    USING (
        bucket_id = 'avatars'
        AND (storage.foldername(name))[1] = auth.uid()::text
    )
    WITH CHECK (
        bucket_id = 'avatars'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );

DROP POLICY IF EXISTS "avatars_delete_own" ON storage.objects;
CREATE POLICY "avatars_delete_own"
    ON storage.objects FOR DELETE
    TO authenticated
    USING (
        bucket_id = 'avatars'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );

-- Chat Media: <conversation_uuid>/<client_msg_id>.enc (client-side AES-256-GCM encrypted bytes)
-- Accessible strictly to verified members of that conversation.
DROP POLICY IF EXISTS "chat_media_select_member" ON storage.objects;
CREATE POLICY "chat_media_select_member"
    ON storage.objects FOR SELECT
    TO authenticated
    USING (
        bucket_id = 'chat-media'
        AND (storage.foldername(name))[1] ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
        AND public.is_conversation_member(((storage.foldername(name))[1])::uuid, auth.uid())
    );

DROP POLICY IF EXISTS "chat_media_insert_member" ON storage.objects;
CREATE POLICY "chat_media_insert_member"
    ON storage.objects FOR INSERT
    TO authenticated
    WITH CHECK (
        bucket_id = 'chat-media'
        AND (storage.foldername(name))[1] ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
        AND public.is_conversation_member(((storage.foldername(name))[1])::uuid, auth.uid())
    );

DROP POLICY IF EXISTS "chat_media_delete_owner_or_admin" ON storage.objects;
CREATE POLICY "chat_media_delete_owner_or_admin"
    ON storage.objects FOR DELETE
    TO authenticated
    USING (
        bucket_id = 'chat-media'
        AND (
            owner = auth.uid()
            OR (
                (storage.foldername(name))[1] ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                AND public.is_conversation_admin(((storage.foldername(name))[1])::uuid, auth.uid())
            )
        )
    );
