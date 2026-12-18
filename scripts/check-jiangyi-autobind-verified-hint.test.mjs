#!/usr/bin/env node
/**
 * check-jiangyi-autobind-verified-hint.mjs 的负向用例（真树绿 + 逐分支注入红 + 还原 md5 一致）。
 *   node scripts/check-jiangyi-autobind-verified-hint.test.mjs
 */
import { readFileSync, writeFileSync as _writeFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import {
  serviceProblems,
  noteProblems,
  viewProblems
} from './check-jiangyi-autobind-verified-hint.mjs';

const TAG = '[check-autobind-hint.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}
const md5 = (s) => createHash('md5').update(s).digest('hex');

const SERVICE_REAL = readFileSync(
  'services/trade-service/src/main/java/com/aicabinet/trade/service/JiangyiMappingAutoBindService.java',
  'utf8'
);
const VIEW_REAL = readFileSync('clients/admin-vue/src/views/skus/SkuJiangyiLinkDialog.vue', 'utf8');

// 0) 真树全绿 + 注释不误判
assert(serviceProblems(SERVICE_REAL).length === 0, '真树 service 应绿');
assert(noteProblems(SERVICE_REAL).length === 0, '真树 note 应绿');
assert(viewProblems(VIEW_REAL).length === 0, '真树 view 应绿');
assert(
  serviceProblems('// mappingReviewService.isVerified(deviceId)\nclass X {}').length > 0,
  '注释里的 isVerified 不算'
);

// 1) 删注入 → 红
{
  const broken = SERVICE_REAL.replace(
    /private final JiangyiMappingReviewService mappingReviewService;/,
    '// removed'
  );
  assert(
    serviceProblems(broken).some((p) => p.includes('未注入')),
    '删注入须红'
  );
}

// 2) 删 isVerified 调用 → 红
{
  const broken = SERVICE_REAL.replace(
    /mappingVerified = mappingReviewService\.isVerified\(deviceId\);/,
    'mappingVerified = true;'
  );
  assert(
    serviceProblems(broken).some((p) => p.includes('未调用 isVerified')),
    '删 isVerified 调用须红'
  );
}

// 3) 删 record 字段 → 红
{
  const broken = SERVICE_REAL.replace(/boolean mappingVerified\) \{\}/, 'String unused) {}');
  assert(noteProblems(broken).length > 0, '删 record 字段须红');
}

// 4) 前端新流程引导退化 → 红（四种注入）
{
  const cases = [
    [VIEW_REAL.replace(/function\s+stateNextStep\s*\(/, 'function otherName('), '状态引导函数'],
    [VIEW_REAL.replace(/§7\.11/g, '上架'), '§7.11 同步引导'],
    [VIEW_REAL.replace(/§7\.12/g, '下发'), '§7.12 参数下发引导'],
    [VIEW_REAL.replace(/NEED_PHONE/g, 'NEED_X'), 'NEED_PHONE 手机采集引导']
  ];
  for (const [broken, name] of cases) {
    assert(viewProblems(broken).length > 0, `前端${name}注入须红`);
  }
}

// 5) 旧模型链文案回流 → 红
{
  const broken = VIEW_REAL.replace(
    'function stateNextStep',
    'const oldCopy = "不在模型";\nfunction stateNextStep'
  );
  assert(
    viewProblems(broken).some((p) => p.includes('旧模型链')),
    '旧模型链文案回流须红'
  );
}

// 6) 还原字节一致（真树未被本测试改动）
assert(
  md5(
    readFileSync(
      'services/trade-service/src/main/java/com/aicabinet/trade/service/JiangyiMappingAutoBindService.java',
      'utf8'
    )
  ) === md5(SERVICE_REAL),
  'service 真树字节被污染'
);
assert(
  md5(readFileSync('clients/admin-vue/src/views/skus/SkuJiangyiLinkDialog.vue', 'utf8')) ===
    md5(VIEW_REAL),
  'view 真树字节被污染'
);

console.log(`${TAG} OK：${checks} 项断言全过（真树绿 / 八种注入红 / 字节零污染）`);
