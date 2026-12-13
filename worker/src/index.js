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

// The bell: a laptop asks it to ring its phone through Firebase, which wakes an app the phone's battery saver froze.
// Only the relay that holds the app's Firebase key (secret FCM_SERVICE_ACCOUNT) can ring; others answer 501.
// Anyone who knows a phone's Firebase token could ring it empty, so one ring per token per 10 s (per worker instance).
let google = null;
const lastRing = new Map();  // { token, until }: the access token, reused for its hour

function b64url(bytes) {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function googleToken(sa) {
  if (google && google.until > Date.now() + 60000) return google.token;
  const now = Math.floor(Date.now() / 1000);
  const part = (o) => b64url(new TextEncoder().encode(JSON.stringify(o)));
  const unsigned = part({ alg: "RS256", typ: "JWT" }) + "." + part({
    iss: sa.client_email, scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: "https://oauth2.googleapis.com/token", iat: now, exp: now + 3600,
  });
  const der = Uint8Array.from(atob(sa.private_key.replace(/-----[^-]+-----|\s/g, "")), (ch) => ch.charCodeAt(0));
  const key = await crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const sig = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned)));
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST", headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: unsigned + "." + b64url(sig) }),
  });
  const j = await r.json();
  if (!j.access_token) throw new Error("google sign-in failed: " + (j.error_description || j.error || r.status));
  google = { token: j.access_token, until: Date.now() + j.expires_in * 1000 };
  return google.token;
}

async function bell(req, env) {
  if (req.method !== "POST") return new Response("POST only", { status: 405, headers: { allow: "POST" } });
  if (!env.FCM_SERVICE_ACCOUNT) return new Response("this relay has no Firebase key", { status: 501 });
  const body = await req.text();
  if (body.length > 4096) return new Response("too large", { status: 413 });
  let b;
  try { b = JSON.parse(body); } catch { return new Response("bad json", { status: 400 }); }
  if (typeof b.token !== "string" || !/^[\w:.-]{20,4096}$/.test(b.token) || !/^[\w-]{1,64}$/.test(String(b.id)))
    return new Response("token and id required", { status: 400 });
  const now = Date.now();
  if (now - (lastRing.get(b.token) || 0) < 10000) return new Response("too often", { status: 429 });
  if (lastRing.size > 10000) lastRing.clear();
  lastRing.set(b.token, now);
  const sa = JSON.parse(env.FCM_SERVICE_ACCOUNT);
  const r = await fetch(`https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`, {
    method: "POST",
    headers: { authorization: "Bearer " + (await googleToken(sa)), "content-type": "application/json" },
    body: JSON.stringify({ message: { token: b.token, data: { type: "ring", id: b.id }, android: { priority: "HIGH", ttl: "60s" } } }),
  });
  if (r.ok) return new Response("ok");
  return new Response(await r.text(), { status: r.status === 404 ? 410 : 502 });  // 410: the app was removed or reinstalled
}

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (url.pathname === "/health") return Response.json({ ok: true });
    if (url.pathname === "/bell") return bell(req, env);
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
