#!/usr/bin/env node
/**
 * `check-dto-rate-nullable.mjs` 的负向夹具（S8③：判据改动必须同批给可执行用例）。
 * 门禁尾部有 main 守卫，import 不会扫真实树。
 *
 *   node scripts/check-dto-rate-nullable.test.mjs
 */
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { checkOneFile, scanFloorError } from './check-dto-rate-nullable.mjs';

const TAG = '[check-dto-rate-nullable.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const dir = mkdtempSync(join(tmpdir(), 'dto-rate-nullable-'));
function fixture(name, lines) {
  const p = join(dir, name);
  writeFileSync(p, lines.join('\n'));
  return p;
}

try {
  // 1) 基本类型 double 的 rate 字段 ⇒ 命中
  {
    const hits = checkOneFile(
      fixture('BadDto.java', ['public class BadDto {', '  private double successRate;', '}'])
    );
    assert(
      hits.length === 1 && hits[0].field === 'successRate',
      `应命中 successRate：${JSON.stringify(hits)}`
    );
  }

  // 2) 包装类型 Double ⇒ 不命中
  {
    const hits = checkOneFile(
      fixture('GoodDto.java', ['public class GoodDto {', '  private Double successRate;', '}'])
    );
    assert(hits.length === 0, `Double 不应命中：${JSON.stringify(hits)}`);
  }

  // 3) 非 rate 家族字段（rateLimit）⇒ 不命中
  {
    const hits = checkOneFile(
      fixture('LimitDto.java', ['public class LimitDto {', '  private double rateLimit;', '}'])
    );
    assert(hits.length === 0, `rateLimit 不应命中：${JSON.stringify(hits)}`);
  }

  // 4) rate 家族 + 后缀（disputeRate24h）⇒ 命中
  {
    const hits = checkOneFile(
      fixture('SuffixDto.java', [
        'public class SuffixDto {',
        '  private double disputeRate24h;',
        '}'
      ])
    );
    assert(hits.length === 1, `disputeRate24h 应命中：${JSON.stringify(hits)}`);
  }

  // 5) 方法返回类型不是字段 ⇒ 不命中（无分号结尾）
  {
    const hits = checkOneFile(
      fixture('MethodDto.java', [
        'public class MethodDto {',
        '  public double getSuccessRate() {',
        '    return 1.0;',
        '  }',
        '}'
      ])
    );
    assert(hits.length === 0, `方法返回类型不应命中：${JSON.stringify(hits)}`);
  }

  // 6) 局部变量（带赋值）⇒ 不命中
  {
    const hits = checkOneFile(
      fixture('LocalDto.java', [
        'public class LocalDto {',
        '  void m() {',
        '    double successRate = 0.5;',
        '  }',
        '}'
      ])
    );
    assert(hits.length === 0, `局部变量不应命中：${JSON.stringify(hits)}`);
  }

  // 7) 注释里的字段声明 ⇒ 不命中
  {
    const hits = checkOneFile(
      fixture('CommentedDto.java', [
        'public class CommentedDto {',
        '  // private double successRate;',
        '  private Double successRate;',
        '}'
      ])
    );
    assert(hits.length === 0, `注释不应命中：${JSON.stringify(hits)}`);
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

// 8) 扫描面下限：低于阈值必须判红，真实量级不报（防「0 文件 0 违规 = OK」假绿）
assert(scanFloorError(10) !== null, '10 个 DTO 文件应判扫描面塌陷');
assert(scanFloorError(209) === null, '209 个 DTO 文件不应判红');

console.log(`${TAG} OK：${checks} 条断言通过`);
