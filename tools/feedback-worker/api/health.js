export default {
  async fetch() {
    return Response.json({ ok: true, service: 'adblock-pro-feedback' });
  },
};
