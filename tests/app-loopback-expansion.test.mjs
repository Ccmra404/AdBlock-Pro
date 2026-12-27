import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const client = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/AppControlClient.kt', import.meta.url),
  'utf8',
);
const repo = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/data/AppRepository.kt', import.meta.url),
  'utf8',
);
const activity = readFileSync(
  new URL('../app/src/main/kotlin/com/ccmra/adblockpro/MainActivity.kt', import.meta.url),
  'utf8',
);

test('AppControlClient whitelists check_host, filtering/status, querylog_config, querylog/clear and debounced notifyNetworkReset', () => {
  assert.match(client, /"\/api\/v1\/querylog_config"/);
  assert.match(client, /"\/api\/v1\/filtering\/status"/);
  assert.match(client, /"\/api\/v1\/querylog\/clear"/);
  assert.match(client, /fun isAllowedCheckHostPath\(/);
  assert.match(client, /fun notifyNetworkReset\(/);
  assert.match(client, /val active = currentSession\(\) \?: return false/);
  assert.match(client, /performHttp\(active, "POST", "\/api\/v1\/network-reset", "\{\}"\)/);
});

test('AppRepository tries loopback /api/v1 before Shell fallback for querylog_config and check_host (including 404 compat)', () => {
  assert.match(repo, /appControl\.request\("POST", "\/api\/v1\/querylog_config", body\)/);
  assert.match(repo, /appControl\.request\("GET", "\/api\/v1\/querylog_config"\)/);
  assert.match(repo, /appControl\.request\("GET", "\/api\/v1\/filtering\/check_host\?name=\$domain\$uidQuery"\)/);
  assert.match(repo, /!loopback\.transportUnavailable && loopback\.statusCode != 404/);
});

test('MainActivity NetworkCallback triggers debounced loopback network-reset only on real network switches', () => {
  assert.match(activity, /override fun onAvailable\(network: Network\)/);
  assert.match(activity, /maybeNotifyNetworkReset\(network, networkCapabilities\)/);
  assert.match(activity, /prevHandle == null -> false/);
  assert.match(activity, /AppControlClient\.shared\.notifyNetworkReset\(\)/);
});
