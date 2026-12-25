#!/usr/bin/env node
/**
 * check-shared-types-consistency.mjs 的负向夹具：纯判据 evaluate 注入，一向一违例。
 * 每向都断言「红且红因对」，基线必须绿；不碰真实工作树。
 *   node scripts/check-shared-types-consistency.test.mjs
 */
import assert from 'node:assert/strict';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(join(dirname(fileURLToPath(import.meta.url)), '..'));
const gate = await import(
  pathToFileURL(join(ROOT, 'scripts', 'check-shared-types-consistency.mjs')).href
);

const TAG = '[check-shared-types-consistency.test]';
let passed = 0;
function check(name, fn) {
  fn();
  passed++;
  console.log(`${TAG} OK ${name}`);
}

const ANCHORS = { handInterfaces: 2, schemas: 2, aliasExports: 1, indexExports: 3, duplicates: 2 };
const OPTS = {
  anchors: ANCHORS,
  knownDrift: { OrderReadModel: { handOnly: ['payTime'], schemaOnly: ['lineSkuIds'] } },
  knownNotSurfaced: ['OpenApiExternalProductDto'],
  keyFields: { OrderReadModel: ['orderId', 'totalAmountCents'] }
};

function baseline() {
  return {
    handInterfaces: {
      OrderReadModel: ['orderId', 'totalAmountCents', 'status', 'payTime'],
      SessionDto: ['sessionId', 'deviceId']
    },
    schemas: {
      OrderReadModel: ['orderId', 'totalAmountCents', 'status', 'lineSkuIds'],
      SessionDto: ['sessionId', 'deviceId'],
      MerchantDto: ['merchantId']
    },
    aliasFiles: {
      'order-models': { OpenApiOrderReadModel: 'OrderReadModel' },
      'replenishment-models': { OpenApiExternalProductDto: 'ExternalProductDto' }
    },
    indexExports: [
      'OrderReadModel',
      'SessionDto',
      'OpenApiOrderReadModel',
      'DEFAULT_PREAUTH_CENTS'
    ],
    directSchemaRefs: ['MerchantDto'],
    generatedImports: [{ file: 'order-models', name: 'OpenApiOrderReadModel' }],
    reexports: [{ file: 'order-models', names: ['OpenApiOrderReadModel'] }],
    srcConstValue: 2000,
    dist: {
      exports: ['OrderReadModel', 'SessionDto', 'OpenApiOrderReadModel', 'DEFAULT_PREAUTH_CENTS'],
      interfaces: {
        OrderReadModel: ['orderId', 'totalAmountCents', 'status', 'payTime'],
        SessionDto: ['sessionId', 'deviceId']
      },
      constValue: 2000,
      generatedDts: ['openapi', 'order-models', 'replenishment-models']
    }
  };
}
// 基线里 ExternalProductDto schema 需存在，否则 R4 先红
function green() {
  const m = baseline();
  m.schemas.ExternalProductDto = ['skuId'];
  return m;
}

check('基线（已知漂移已登记）→ 绿', () => {
  assert.deepEqual(gate.evaluate(green(), OPTS), []);
});

check('R1 生成 schema 新增字段手写没接 → 红', () => {
  const m = green();
  m.schemas.SessionDto.push('userId');
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R1 SessionDto')),
    errs.join('\n')
  );
});

check('R1 手写新增兼容字段未登记 → 红', () => {
  const m = green();
  m.handInterfaces.SessionDto.push('legacyState');
  m.dist.interfaces.SessionDto.push('legacyState');
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R1 SessionDto')),
    errs.join('\n')
  );
});

check('R1 漂移已修复但登记册没缩小 → 红（陈旧）', () => {
  const m = green();
  m.handInterfaces.OrderReadModel.push('lineSkuIds');
  m.dist.interfaces.OrderReadModel.push('lineSkuIds');
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R1 OrderReadModel')),
    errs.join('\n')
  );
});

check('R1 登记册登记了已不存在的同名类型 → 红', () => {
  const errs = gate.evaluate(green(), {
    ...OPTS,
    knownDrift: { ...OPTS.knownDrift, GhostDto: { handOnly: [], schemaOnly: ['x'] } }
  });
  assert.ok(
    errs.some((e) => e.includes('GhostDto') && e.includes('陈旧')),
    errs.join('\n')
  );
});

check('R2 关键钱字段手写缺失（即使登记）→ 红', () => {
  const m = green();
  m.handInterfaces.OrderReadModel = m.handInterfaces.OrderReadModel.filter(
    (f) => f !== 'totalAmountCents'
  );
  m.dist.interfaces.OrderReadModel = [...m.handInterfaces.OrderReadModel];
  const errs = gate.evaluate(m, {
    ...OPTS,
    knownDrift: {
      OrderReadModel: { handOnly: ['payTime'], schemaOnly: ['lineSkuIds', 'totalAmountCents'] }
    }
  });
  assert.ok(
    errs.some((e) => e.startsWith('R2 OrderReadModel.totalAmountCents')),
    errs.join('\n')
  );
});

check('R3 index 直引不存在的 schema → 红', () => {
  const m = green();
  m.directSchemaRefs.push('RenamedAwayDto');
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R3') && e.includes('RenamedAwayDto')),
    errs.join('\n')
  );
});

check('R3 re-export 生成文件里没有的名字 → 红', () => {
  const m = green();
  m.reexports[0].names.push('OpenApiGhostDto');
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R3') && e.includes('OpenApiGhostDto')),
    errs.join('\n')
  );
});

check('R4 新生成别名未浮出且未登记 → 红', () => {
  const m = green();
  m.aliasFiles['order-models'].OpenApiNewDto = 'MerchantDto';
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R4') && e.includes('OpenApiNewDto')),
    errs.join('\n')
  );
});

check('R4 别名引用不存在的 schema → 红', () => {
  const m = green();
  m.aliasFiles['order-models'].OpenApiOrderReadModel = 'GhostSchema';
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R4') && e.includes('GhostSchema')),
    errs.join('\n')
  );
});

check('R5 dist 缺失 → 红（不许跳过报绿）', () => {
  const m = green();
  m.dist = null;
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R5') && e.includes('build:packages')),
    errs.join('\n')
  );
});

check('R5 dist 导出落后 src → 红', () => {
  const m = green();
  m.dist.exports = m.dist.exports.filter((n) => n !== 'SessionDto');
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R5') && e.includes('SessionDto')),
    errs.join('\n')
  );
});

check('R5 dist 字段落后 src → 红', () => {
  const m = green();
  m.dist.interfaces.SessionDto = ['sessionId'];
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R5 SessionDto')),
    errs.join('\n')
  );
});

check('R5 DEFAULT_PREAUTH_CENTS src/dist 不一致 → 红', () => {
  const m = green();
  m.dist.constValue = 1000;
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.includes('DEFAULT_PREAUTH_CENTS')),
    errs.join('\n')
  );
});

check('R5 dist/generated 缺件 → 红', () => {
  const m = green();
  m.dist.generatedDts = ['openapi', 'order-models'];
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R5 dist/generated')),
    errs.join('\n')
  );
});

check('R0 扫描面塌了 → 红', () => {
  const m = green();
  m.schemas = { OrderReadModel: m.schemas.OrderReadModel };
  const errs = gate.evaluate(m, OPTS);
  assert.ok(
    errs.some((e) => e.startsWith('R0')),
    errs.join('\n')
  );
});

check('解析器：注释里的假字段/假导出不算数，CRLF 归一', () => {
  const text =
    'export interface Foo {\r\n  /** ghostField: string */\r\n  realField?: string;\r\n}\r\n' +
    '// export interface Bar { x: string }\r\n';
  assert.deepEqual(gate.parseInterfaces(text, '  '), { Foo: ['realField'] });
});

console.log(`${TAG} OK：${passed} 项断言全过`);
