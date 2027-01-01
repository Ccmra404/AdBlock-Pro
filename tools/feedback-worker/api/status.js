import { handleStatus } from '../worker.js';

export default {
  async fetch(request) {
    return handleStatus(request, process.env);
  },
};
