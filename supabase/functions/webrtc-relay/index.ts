// Rabit WebRTC Relay & ICE Configuration Edge Function
// Authenticates user via Supabase JWT and returns STUN/TURN ICE server descriptors
// plus optional ephemeral wake status without storing any message content.

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }

  try {
    const authHeader = req.headers.get("Authorization");
    if (!authHeader) {
      return new Response(JSON.stringify({ error: "Missing Authorization header" }), {
        status: 401,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
    const supabaseAnonKey = Deno.env.get("SUPABASE_ANON_KEY") ?? "";
    const client = createClient(supabaseUrl, supabaseAnonKey, {
      global: { headers: { Authorization: authHeader } },
    });

    const { data: { user }, error: userError } = await client.auth.getUser();
    if (userError || !user) {
      return new Response(JSON.stringify({ error: "Unauthorized" }), {
        status: 401,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    const turnUrl = Deno.env.get("RABIT_TURN_URL") ?? "turn:openrelay.metered.ca:443";
    const turnUsername = Deno.env.get("RABIT_TURN_USER") ?? "openrelayproject";
    const turnCredential = Deno.env.get("RABIT_TURN_PASS") ?? "openrelayproject";

    const iceServers = [
      { urls: ["stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302"] },
      { urls: [turnUrl], username: turnUsername, credential: turnCredential },
    ];

    return new Response(
      JSON.stringify({
        userId: user.id,
        iceServers,
        realtimeSignalingTopic: `signaling:${user.id}`,
        timestamp: new Date().toISOString(),
      }),
      { status: 200, headers: { ...corsHeaders, "Content-Type": "application/json" } },
    );
  } catch (err) {
    return new Response(JSON.stringify({ error: String(err) }), {
      status: 500,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  }
});
