// Static deployment of Pixel Grid. The browser runs the shared simulation in
// solo mode when no game server is available; this worker only serves assets.
export default {
  async fetch(request, env) {
    return env.ASSETS.fetch(request);
  },
};
