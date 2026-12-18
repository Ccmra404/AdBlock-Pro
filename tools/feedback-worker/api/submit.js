import { handleSubmit } from '../worker.js';

export default {
  async fetch(request) {
    if (request.method !== 'POST') {
      return Response.json({ ok: false, error: 'method_not_allowed' }, { status: 405 });
    }
    return handleSubmit(request, { ...process.env, TRUST_CF_IP: '0' });
  },
};
