import { handleReply } from '../worker.js';

export default {
  async fetch(request) {
    return handleReply(request, process.env);
  },
};
