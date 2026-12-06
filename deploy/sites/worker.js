// Static deployment of Pixel Grid. The browser runs the shared simulation in
// solo mode when no game server is available; this worker only serves assets
// and answers the auth probe so the client falls through to a guest.
export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    if (url.pathname === "/api/auth/user") {
      return Response.json(
        { user: null },
        { headers: { "cache-control": "no-store" } },
      );
    }

    if (url.pathname === "/api/healthz") {
      return Response.json({ status: "ok" });
    }

    return env.ASSETS.fetch(request);
  },
};
