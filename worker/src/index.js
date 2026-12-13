// Dering relay on Cloudflare Workers: one Durable Object per laptop–phone pair ("room").
//
// Both sides keep a WebSocket open to wss://<relay>/r/<room>?as=laptop|phone. A frame from one side is passed to
// the other side's sockets unchanged. Frames carry sealed messages (pair.py / Seal.java), so the relay only sees
// random bytes and a box name. Sockets use the hibernation API and "ping" is answered without waking the object,
// so an idle pair costs nothing on the free plan.
//
// Frames: phone->laptop {"reply": rid, "m": sealed}; laptop->phone {"box": rid | "ring", "m": sealed};
// relay->phone {"box": rid, "offline": true} when no laptop is connected.
//
// Connector for AI apps (Claude, ChatGPT...): POST /mcp/<room>/<secret> carries one MCP JSON-RPC message. It goes to
// the laptop as {"mcp": rid, "secret", "body"}; the laptop checks the secret and answers {"mcpReply": rid, "status",
// "body"}. shortcut: a secret in the URL instead of OAuth 2.1, fine for the owner's own connector; OAuth before others
// sign in. These messages are not sealed: Cloudflare sees what the AI app asks (not the call itself).

const ROOM = /^\/r\/([A-Za-z0-9_-]{8,64})$/;
const MCP = /^\/mcp\/([A-Za-z0-9_-]{8,64})\/([A-Za-z0-9_-]{16,128})$/;
const MCP_WAIT = 55 * 1000;  // the laptop's tools wait up to 45 s for a call to finish
const MAX_FRAME = 1000 * 1000,  // a 15 s recording of the user, sealed (Cloudflare allows 1 MiB)
      MAX_SOCKETS = 8;

const SETUP = `<!DOCTYPE html><html lang="id"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Dering</title><style>body{font:18px system-ui;background:#0B1220;color:#F2F5FA;text-align:center;padding:48px 24px}
a{display:inline-block;margin-top:24px;padding:16px 28px;border-radius:999px;background:#2fbf71;color:#fff;text-decoration:none;font-weight:600}</style></head>
<body><h1>Dering</h1><p>Pasang aplikasinya dulu, lalu ketuk tombol ini.</p><a id="go">Sambungkan aplikasi</a>
<p style="font-size:15px;color:#8a9bab;margin-top:32px">Tidak terjadi apa-apa? Buka link ini di Chrome (bukan dari dalam WhatsApp/Telegram),
atau salin link halaman ini, buka aplikasi Dering, lalu tempel di kolom alamat dan ketuk Simpan.</p>
<script>/* the key stays in the #fragment: browsers never send it to this server.
   Android Chrome opens apps reliably through intent:// links; plain custom schemes often do nothing. */
const q = location.hash.slice(1);
document.getElementById("go").href = /Android/.test(navigator.userAgent)
  ? "intent://setup?" + q + "#Intent;scheme=dering;package=app.dering;end"
  : "dering://setup?" + q;</script></body></html>`;

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (url.pathname === "/health") return Response.json({ ok: true });
    if (url.pathname === "/setup") return new Response(SETUP, { headers: { "content-type": "text/html; charset=utf-8" } });
    const c = url.pathname.match(MCP);
    if (c) {
      if (req.method !== "POST") return new Response("POST only", { status: 405, headers: { allow: "POST" } });
      const body = await req.text();
      if (body.length > MAX_FRAME) return new Response("too large", { status: 413 });
      return env.ROOMS.get(env.ROOMS.idFromName(c[1])).fetch("https://room/mcp", {
        method: "POST", body: JSON.stringify({ secret: c[2], body }),
      });
    }
    const m = url.pathname.match(ROOM);
    if (!m) return new Response("not found", { status: 404 });
    if (req.headers.get("Upgrade") !== "websocket") return new Response("websocket only", { status: 426 });
    const as = url.searchParams.get("as");
    if (as !== "laptop" && as !== "phone") return new Response("as=laptop or as=phone", { status: 400 });
    return env.ROOMS.get(env.ROOMS.idFromName(m[1])).fetch(req);
  },
};

export class Room {
  constructor(state) {
    this.state = state;
    state.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));  // keep-alive without waking
  }

  async fetch(req) {
    if (new URL(req.url).pathname === "/mcp") return this.mcp(await req.json());
    const as = new URL(req.url).searchParams.get("as");
    if (this.state.getWebSockets(as).length >= MAX_SOCKETS) return new Response("too many connections", { status: 429 });
    const [client, server] = Object.values(new WebSocketPair());
    this.state.acceptWebSocket(server, [as]);
    return new Response(null, { status: 101, webSocket: client });
  }

  /** Hand one MCP message to the laptop and wait for its answer. */
  async mcp({ secret, body }) {
    const laptops = this.state.getWebSockets("laptop");
    let id = null;
    try { id = JSON.parse(body).id ?? null; } catch {}
    const fail = (message) => Response.json({ jsonrpc: "2.0", id, error: { code: -32000, message } });
    if (!laptops.length) return fail("Laptop Dering sedang offline.");
    const rid = crypto.randomUUID();
    this.pending ??= new Map();
    const answer = new Promise((resolve) => {
      this.pending.set(rid, resolve);
      setTimeout(() => resolve(null), MCP_WAIT);
    });
    for (const l of laptops) try { l.send(JSON.stringify({ mcp: rid, secret, body })); } catch {}
    const r = await answer;
    this.pending.delete(rid);
    if (!r) return fail("Laptop Dering tidak menjawab.");
    return new Response(r.body || null, { status: r.status, headers: r.body ? { "content-type": "application/json" } : {} });
  }

  async webSocketMessage(ws, msg) {
    if (typeof msg !== "string" || msg.length > MAX_FRAME) return;
    const from = this.state.getTags(ws)[0];
    if (from === "laptop" && msg.startsWith('{"mcpReply"')) {
      try {
        const f = JSON.parse(msg);
        this.pending?.get(f.mcpReply)?.(f);
      } catch {}
      return;
    }
    const peers = this.state.getWebSockets(from === "laptop" ? "phone" : "laptop");
    if (!peers.length) {  // tell the sender nobody heard it: the phone's request fails fast, the laptop logs a lost ring
      try {
        const f = JSON.parse(msg);
        ws.send(JSON.stringify(from === "phone" ? { box: f.reply, offline: true } : { box: f.box, offline: "phone" }));
      } catch {}
      return;
    }
    for (const p of peers) try { p.send(msg); } catch {}
  }

  async webSocketClose(ws, code) {
    try { ws.close(code, "bye"); } catch {}
  }
}
