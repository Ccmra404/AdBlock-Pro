import worker from '../worker.js';

export default {
  async fetch(request) {
    return worker.fetch(request, process.env);
  },
};
