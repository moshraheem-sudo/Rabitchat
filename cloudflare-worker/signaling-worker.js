/**
 * Rabit Zero-Storage Signaling & Wake Relay — Cloudflare Worker + Durable Object
 * License: GPL-3.0-or-later
 *
 * PRIVACY GUARANTEE:
 * - Zero database bindings (no D1, no KV, no R2, no cloud message storage).
 * - Zero logging of SDP, Peer IDs, or payloads.
 * - Strictly forwards ephemeral WebRTC SDP offers/answers, ICE candidates,
 *   and zero-content wake pings between currently connected sockets.
 * - All message content, files, voice notes, and E2EE keys stay strictly P2P
 *   between user devices.
 */

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/health") {
      return new Response(
        JSON.stringify({ status: "ok", storage: "none", mode: "ephemeral-signaling" }),
        { headers: { "content-type": "application/json" } }
      );
    }
    if (url.pathname === "/signal") {
      const id = env.SIGNAL_HUB.idFromName("global-ephemeral-hub");
      const stub = env.SIGNAL_HUB.get(id);
      return stub.fetch(request);
    }
    return new Response("Rabit Ephemeral Signaling Relay", { status: 200 });
  }
};

export class SignalHub {
  constructor(state) {
    this.state = state;
    this.peers = new Map(); // in-memory only; wiped on eviction/disconnect
  }

  async fetch(request) {
    if (request.headers.get("Upgrade") !== "websocket") {
      return new Response("Expected WebSocket upgrade", { status: 426 });
    }
    const url = new URL(request.url);
    const peerId = url.searchParams.get("peerId");
    if (!peerId || peerId.length < 8 || peerId.length > 128) {
      return new Response("Invalid peerId", { status: 400 });
    }

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept();

    this.peers.set(peerId, server);

    server.addEventListener("message", (event) => {
      try {
        const frame = JSON.parse(event.data);
        // Strictly allow ONLY signaling & zero-content wake packet types
        const allowed = ["offer", "answer", "ice", "presence_ping", "wake"];
        if (!allowed.includes(frame.type) || !frame.to) return;

        const target = this.peers.get(frame.to);
        if (target && target.readyState === 1) {
          target.send(
            JSON.stringify({
              type: frame.type,
              from: peerId,
              to: frame.to,
              sdp: frame.sdp || null,
              candidate: frame.candidate || null,
              pubKey: frame.pubKey || null,
              displayName: frame.displayName || null,
              ts: Date.now()
            })
          );
        } else if (frame.type === "presence_ping") {
          server.send(JSON.stringify({ type: "peer_offline", peerId: frame.to }));
        }
      } catch (_) {
        // Never log payload errors to prevent metadata leaks
      }
    });

    server.addEventListener("close", () => {
      if (this.peers.get(peerId) === server) {
        this.peers.delete(peerId);
      }
    });

    return new Response(null, { status: 101, webSocket: client });
  }
}
