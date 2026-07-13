// Minos notification relay — Cloudflare Worker.
// GitHub webhook in, minimal push-gateway call out. See ../README.md.

export default {
  async fetch(request, env) {
    if (request.method !== "POST") return new Response("minos relay ok");
    const raw = await request.arrayBuffer();

    const sig = request.headers.get("X-Hub-Signature-256") || "";
    const expected = "sha256=" + (await hmacHex(env.WEBHOOK_SECRET, raw));
    if (!timingSafeEqual(sig, expected)) return new Response("bad signature", { status: 403 });

    const event = request.headers.get("X-GitHub-Event");
    if (event === "ping") return Response.json({ pong: true });
    if (event !== "pull_request") return Response.json({ skipped: event });

    const evt = JSON.parse(new TextDecoder().decode(raw));
    if (!["opened", "reopened", "ready_for_review"].includes(evt.action))
      return Response.json({ skipped: evt.action });

    const repo = evt.repository.full_name;
    const num = evt.pull_request.number;
    const title = evt.pull_request.title;
    const author = evt.pull_request.user.login;
    const gateway = env.GATEWAY_URL || "https://minos.botelle.org/api/push";

    let sent = 0;
    const tokens = (env.DEVICE_TOKENS || "").split(",").map((s) => s.trim()).filter(Boolean);
    for (const deviceToken of tokens) {
      const r = await fetch(gateway, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          deviceToken,
          title: `New PR · ${repo}`,
          body: `#${num} ${title} — by ${author}`,
          url: `minos://pr/${repo}/${num}?src=github`,
        }),
      });
      if (r.ok) sent++;
    }
    return Response.json({ opened: `${repo}#${num}`, pushed: sent, devices: tokens.length });
  },
};

async function hmacHex(secret, data) {
  const key = await crypto.subtle.importKey(
    "raw", new TextEncoder().encode(secret),
    { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const sig = await crypto.subtle.sign("HMAC", key, data);
  return [...new Uint8Array(sig)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function timingSafeEqual(a, b) {
  if (a.length !== b.length) return false;
  let out = 0;
  for (let i = 0; i < a.length; i++) out |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return out === 0;
}
