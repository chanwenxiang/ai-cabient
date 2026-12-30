#!/usr/bin/env node
/**
 * `check-device-cache-hint.mjs` 的负向夹具（S8③：判据改动必须同批给可执行用例）。
 * 门禁尾部有 main 守卫，import 不会扫真实树。
 *
 *   node scripts/check-device-cache-hint.test.mjs
 */
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { checkOneService, PER_SERVICE_THRESHOLD } from './check-device-cache-hint.mjs';

const TAG = '[check-device-cache-hint.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const dir = mkdtempSync(join(tmpdir(), 'device-cache-hint-'));
function fixture(name, lines) {
  const p = join(dir, name);
  writeFileSync(p, lines.join('\n'));
  return p;
}
function calls(n) {
  return Array.from(
    { length: n },
    (_, i) => `  public void m${i}() { deviceInfoRepository.findById("id${i}"); }`
  );
}

try {
  // 1) 恰好达到阈值 ⇒ 计为该 repo 的调用次数
  {
    const { repoCalls } = checkOneService(
      fixture('AtThreshold.java', ['public class S {', ...calls(PER_SERVICE_THRESHOLD), '}'])
    );
    assert(
      repoCalls.DeviceInfo === PER_SERVICE_THRESHOLD,
      `应计 ${PER_SERVICE_THRESHOLD} 次，实际 ${repoCalls.DeviceInfo}`
    );
  }

  // 2) 低于阈值 ⇒ 计数仍记录，但不构成 HINT（由 run 侧过滤）
  {
    const { repoCalls } = checkOneService(
      fixture('Below.java', ['public class S {', ...calls(PER_SERVICE_THRESHOLD - 1), '}'])
    );
    assert(
      repoCalls.DeviceInfo === PER_SERVICE_THRESHOLD - 1,
      `应计 ${PER_SERVICE_THRESHOLD - 1} 次`
    );
  }

  // 3) 非 HOT_REPOS（高频写入域）不参与统计
  {
    const { repoCalls } = checkOneService(
      fixture('Warehouse.java', [
        'public class S {',
        '  public void m() { warehouseRepository.findById("a"); }',
        '  public void n() { warehouseSkuStockRepository.findById("b"); }',
        '}'
      ])
    );
    assert(Object.keys(repoCalls).length === 0, `写入域不应进热点表：${JSON.stringify(repoCalls)}`);
  }

  // 4) 注释掉的调用不计入
  {
    const { repoCalls } = checkOneService(
      fixture('Commented.java', [
        'public class S {',
        '  // deviceInfoRepository.findById("x");',
        '}'
      ])
    );
    assert(!repoCalls.DeviceInfo, `注释不应计入：${JSON.stringify(repoCalls)}`);
  }

  // 5) 多个热点 repo 分别计数
  {
    const { repoCalls } = checkOneService(
      fixture('Two.ts', [
        'public class S {',
        '  public void a() { deviceInfoRepository.findById("a"); }',
        '  public void b() { minioVideoRepository.findById("b"); }',
        '}'
      ])
    );
    assert(
      repoCalls.DeviceInfo === 1 && repoCalls.MinioVideo === 1,
      `应分别计数：${JSON.stringify(repoCalls)}`
    );
  }
} finally {
  try {
    rmSync(dir, { recursive: true, force: true });
  } catch (e) {
    console.warn(
      `${TAG} WARN 沙箱清理失败（best-effort，不改变已定版结果）：${dir}（${e?.message ?? e}）`
    );
  }
}

console.log(`${TAG} OK：${checks} 条断言通过`);
