import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';

const script = fileURLToPath(new URL('./check-kafka-consumer-safety.mjs', import.meta.url));
const result = await runAsync(process.execPath, [script, '--selftest']);

assert.equal(result.status, 0, result.stderr || result.stdout);
assert.match(result.stdout, /selftest OK/);
