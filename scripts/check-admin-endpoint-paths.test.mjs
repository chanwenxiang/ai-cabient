#!/usr/bin/env node
/**
 * check-admin-endpoint-paths.mjs 的负向夹具：纯判据 evaluateEndpointPaths 注入，
 * 一向一违例。每向都断言「红且红因对」（dead/staleExempt 点名），基线必须绿；
 * 不碰真实工作树。
 *   node scripts/check-admin-endpoint-paths.test.mjs
 */
import assert from 'node:assert/strict';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(join(dirname(fileURLToPath(import.meta.url)), '..'));
const gate = await import(
  pathToFileURL(join(ROOT, 'scripts', 'check-admin-endpoint-paths.mjs')).href
);

const TAG = '[check-admin-endpoint-paths.test]';
let passed = 0;
function check(name, fn) {
  fn();
  passed++;
  console.log(`${TAG} OK ${name}`);
}

const BACKEND = new Set([
  '/api/v2/ops/admin/devices/{id}/detail',
  '/api/v2/ops/admin/warehouse/inbound-adjustments',
  '/api/v2/ops/admin/warehouse/outbounds/{id}/approve'
]);

function baselineRefs() {
  return new Map([
    // {} 段匹配后端 {param}
    ['/api/v2/ops/admin/devices/{}/detail', 'clients/admin-vue/src/api/endpoints.ts'],
    ['/api/v2/ops/admin/warehouse/inbound-adjustments', 'clients/admin-vue/src/api/endpoints.ts'],
    // 动态 action 尾段：{} 匹配后端任意单段字面量（warehouseOutboundAction 形态）
    ['/api/v2/ops/admin/warehouse/outbounds/{}/{}', 'clients/admin-vue/src/api/endpoints.ts']
  ]);
}

check('基线（{} 匹配 {param} + 动态 action 段）→ 绿', () => {
  const r = gate.evaluateEndpointPaths({ refs: baselineRefs(), backend: BACKEND, exempt: [] });
  assert.deepEqual(r, { dead: [], staleExempt: [] });
});

check('基线（refs 普通对象 + backend 数组形态）→ 绿', () => {
  const r = gate.evaluateEndpointPaths({
    refs: { '/api/v2/ops/admin/devices/{}/detail': 'endpoints.ts' },
    backend: [...BACKEND],
    exempt: []
  });
  assert.deepEqual(r, { dead: [], staleExempt: [] });
});

check('死路由（后端无此 path）→ dead 点名且带来源', () => {
  const refs = baselineRefs();
  refs.set('/api/v2/ops/admin/devices/{}/removed-detail', 'clients/admin-vue/src/views/Device.vue');
  const r = gate.evaluateEndpointPaths({ refs, backend: BACKEND, exempt: [] });
  assert.deepEqual(r.dead, [
    {
      p: '/api/v2/ops/admin/devices/{}/removed-detail',
      from: 'clients/admin-vue/src/views/Device.vue'
    }
  ]);
  assert.deepEqual(r.staleExempt, []);
});

check('死路由在豁免登记内 → 绿（豁免覆盖且未陈旧）', () => {
  const refs = baselineRefs();
  const p = '/api/v2/ops/admin/growth/recall-batches';
  refs.set(p, 'clients/admin-vue/src/api/endpoints.ts');
  const r = gate.evaluateEndpointPaths({ refs, backend: BACKEND, exempt: [p] });
  assert.deepEqual(r, { dead: [], staleExempt: [] });
});

check('豁免陈旧：openapi 重生成后后端已命中 → staleExempt 点名', () => {
  const p = '/api/v2/ops/admin/warehouse/inbound-adjustments';
  const r = gate.evaluateEndpointPaths({ refs: baselineRefs(), backend: BACKEND, exempt: [p] });
  assert.deepEqual(r.dead, []);
  assert.deepEqual(r.staleExempt, [p]);
});

check('豁免陈旧：前端引用已删 → staleExempt 点名', () => {
  const p = '/api/v2/ops/admin/growth/recall-batches';
  const r = gate.evaluateEndpointPaths({ refs: baselineRefs(), backend: BACKEND, exempt: [p] });
  assert.deepEqual(r.dead, []);
  assert.deepEqual(r.staleExempt, [p]);
});

check('normalize：${id} → {} 且查询串截断', () => {
  assert.equal(
    gate.normalize('/api/v2/ops/admin/devices/${id}/detail?verbose=1'),
    '/api/v2/ops/admin/devices/{}/detail'
  );
  assert.equal(
    gate.normalize('/api/v2/ops/admin/devices/${id}/detail${qs}'),
    '/api/v2/ops/admin/devices/{}/detail'
  );
});

check('matches：段数不同不命中、字面段不同不命中', () => {
  assert.equal(
    gate.matches('/api/v2/ops/admin/devices/{}', '/api/v2/ops/admin/devices/{id}/detail'),
    false
  );
  assert.equal(
    gate.matches('/api/v2/ops/admin/devices/{}/summary', '/api/v2/ops/admin/devices/{id}/detail'),
    false
  );
});

check('EXEMPT 存量已清零（2026-12-30 regen 后）', () => {
  assert.deepEqual(gate.EXEMPT, []);
});

check('中危63：未登记 {} 不匹配字面量、action 拼写错、method 不符 → 红', () => {
  assert.equal(
    gate.matches('/api/v2/ops/admin/devices/{}/{}', '/api/v2/ops/admin/devices/{id}/detail'),
    false
  );
  const typo = gate.evaluateEndpointPaths({
    refs: new Map([['/api/v2/ops/admin/warehouse/outbounds/{}/approv', 'x.vue']]),
    backend: BACKEND,
    exempt: []
  });
  assert.equal(typo.dead.length, 1);
  const method = gate.evaluateEndpointPaths({
    refs: new Map([['/api/v2/ops/admin/warehouse/inbound-adjustments', 'x.vue']]),
    backend: BACKEND,
    exempt: [],
    backendMethods: { '/api/v2/ops/admin/warehouse/inbound-adjustments': ['get'] },
    refMethods: { '/api/v2/ops/admin/warehouse/inbound-adjustments': 'post' }
  });
  assert.equal(method.dead.length, 1);
});

console.log(`${TAG} OK：${passed} 项断言全过`);
