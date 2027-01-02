#!/usr/bin/env node
/**
 * 负向夹具：check-primitive-patch-clear.mjs 的两条判据必须「该红的红、不该红的不红」，
 * 且必须真跑 buildPrimitiveClassMap / parseTypeDecl / scanRepo（防 stub 假绿）。
 *
 * 覆盖回派 P1-6/7/8：作用域与 persist 假绿、三元位置、文本块掩码与类表解析 fail-closed。
 *
 *   node scripts/check-primitive-patch-clear.test.mjs
 */
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  violationsInSource,
  maskJavaComments,
  maskJavaSource,
  parseTypeDecl,
  buildPrimitiveClassMap,
  scanRepo,
  PRIMITIVE_ANCHORS
} from './check-primitive-patch-clear.mjs';

const TAG = '[check-primitive-patch-clear.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const hasPrimitive = (cls) => cls === 'MoneyBill';
const rule = (v, name) => v.filter((x) => x.rule === name);
const patchHits = (src) =>
  rule(violationsInSource('a.java', src, hasPrimitive), 'primitive-entity-patch');
const ternaryHits = (src) =>
  rule(violationsInSource('a.java', src, hasPrimitive), 'nested-ternary-unboxing');

// ── A 判据：primitive 实体 patch ──────────────────────────────────────────

// 1) new + setStatus + update(patch, wrapper) ⇒ 红
{
  const src = `
class S {
  void doConfirm() {
    MoneyBill patch = new MoneyBill();
    patch.setStatus("CONFIRMED");
    billRepository.update(patch, Wrappers.lambdaQuery().eq("x", 1));
  }
}`;
  assert(patchHits(src).length === 1, `应命中 primitive patch：${JSON.stringify(patchHits(src))}`);
}

// 2) updateById(patch) ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    patch.setStatus("VOIDED");
    repo.updateById(patch);
  }
}`;
  assert(patchHits(src).length === 1, `updateById 应命中：${JSON.stringify(patchHits(src))}`);
}

// 3) insert 前置的新实体再 updateById（合法）⇒ 不红
{
  const src = `
class S {
  void f() {
    MoneyBill row = new MoneyBill();
    row.setStatus("PENDING");
    repo.insert(row);
    row.setStatus("PAID");
    repo.updateById(row);
  }
}`;
  assert(patchHits(src).length === 0, `insert 后 update 不应报：${JSON.stringify(patchHits(src))}`);
}

// 4) UpdateWrapper 显式 set（正解）⇒ 不红
{
  const src = `
class S {
  void confirm() {
    repo.update(null, new UpdateWrapper<MoneyBill>().set("status", "CONFIRMED").set("confirmed_at", now));
  }
}`;
  assert(
    patchHits(src).length === 0,
    `wrapper 显式列更新不应报：${JSON.stringify(patchHits(src))}`
  );
}

// 5) 实体类无 primitive 字段（包装类型）⇒ 不红
{
  const src = `
class S {
  void f() {
    BoxedLedger patch = new BoxedLedger();
    patch.setStatus("SETTLED");
    repo.update(patch, Wrappers.lambdaQuery().eq("id", 1));
  }
}`;
  assert(
    patchHits(src).length === 0,
    `无 primitive 字段实体不应报：${JSON.stringify(patchHits(src))}`
  );
}

// 6) 内联 new patch ⇒ 红
{
  const src = `
class S {
  void f() {
    repo.update(new MoneyBill(), Wrappers.lambdaQuery().eq("id", 1));
  }
}`;
  assert(patchHits(src).length === 1, `内联 new 应命中：${JSON.stringify(patchHits(src))}`);
}

// 7) saveOrUpdate(patch) ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    patch.setStatus("CONFIRMED");
    repo.saveOrUpdate(patch);
  }
}`;
  assert(patchHits(src).length === 1, `saveOrUpdate 应命中：${JSON.stringify(patchHits(src))}`);
}

// 8) 跨行 + 远距（远超旧 80 行窗口）⇒ 红
{
  const filler = Array.from({ length: 120 }, (_, i) => `    int f${i} = ${i};`).join('\n');
  const src = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    patch.setStatus("CONFIRMED");
${filler}
    billRepository
        .update(
            patch,
            Wrappers.lambdaQuery().eq("merchant_id", 1));
  }
}`;
  assert(patchHits(src).length === 1, `跨行/远距 update 应命中：${JSON.stringify(patchHits(src))}`);
}

// 9) 别名变量 ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    patch.setStatus("CONFIRMED");
    MoneyBill alias = patch;
    repo.update(alias, Wrappers.lambdaQuery().eq("id", 1));
  }
}`;
  assert(patchHits(src).length === 1, `别名 update 应命中：${JSON.stringify(patchHits(src))}`);
}

// 10) 变量离开作用域后同名复用 ⇒ 各自独立判定
{
  const src = `
class S {
  void a() {
    MoneyBill patch = new MoneyBill();
    repo.insert(patch);
  }
  void b() {
    MoneyBill patch = new MoneyBill();
    patch.setStatus("X");
    repo.updateById(patch);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `新作用域同名变量应重新判定：${JSON.stringify(patchHits(src))}`
  );
}

// ── P1-6：作用域 / persist 假绿 ───────────────────────────────────────────

// 11) 重赋值：persist 后变量被换成新对象 ⇒ update 必须红（旧版按名字记住「已持久化」）
{
  const src = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    repo.insert(patch);
    patch = new MoneyBill();
    patch.setStatus("CONFIRMED");
    repo.updateById(patch);
  }
}`;
  assert(patchHits(src).length === 1, `重赋值后 update 应命中：${JSON.stringify(patchHits(src))}`);
}

// 12) 兄弟方法里的 persist 不得顶替本方法的 persist ⇒ 红
{
  const src = `
class S {
  void a() {
    MoneyBill patch = new MoneyBill();
    repo.insert(patch);
  }
  void b(MoneyBill patch) {
    repo.updateById(patch);
  }
}`;
  // b 的 patch 是形参（未声明）→ 无法判定；但 a 的 persist 绝不能把 b 的 update 洗白。
  // 同文件里另给一个「b 里 new 出来但只在 a 里 insert」的形态做硬断言：
  const src2 = `
class S {
  void a() {
    MoneyBill patch = new MoneyBill();
    repo.insert(patch);
  }
  void b() {
    MoneyBill patch = new MoneyBill();
    repo.updateById(patch);
  }
}`;
  assert(
    patchHits(src2).length === 1,
    `兄弟方法 persist 不得洗白本方法：${JSON.stringify(patchHits(src2))}`
  );
  // F（第三轮）：形参 patch 不得静默跳过——无仓储读/无 insert 证据 ⇒ 按 fail-closed 判红
  assert(
    rule(violationsInSource('a.java', src, hasPrimitive), 'primitive-entity-patch-unproven')
      .length === 1,
    `形参 patch 应 fail-closed 判红：${JSON.stringify(violationsInSource('a.java', src, hasPrimitive))}`
  );
}

// 13) 条件分支里才 persist ⇒ 不算已持久化 ⇒ 红
{
  const src = `
class S {
  void f(boolean flag) {
    MoneyBill patch = new MoneyBill();
    if (flag) {
      repo.insert(patch);
    }
    repo.updateById(patch);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `条件分支内 persist 不得洗白：${JSON.stringify(patchHits(src))}`
  );
}

// 14) 无关对象上的 persist（insert 的是别的变量）⇒ 不得洗白 ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    MoneyBill other = new MoneyBill();
    repo.insert(other);
    repo.updateById(patch);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `无关对象的 persist 不得洗白：${JSON.stringify(patchHits(src))}`
  );
}

// 15) 合法 persist 正例：同作用域、非条件分支的 insert 后 update ⇒ 不红
{
  const src = `
class S {
  void f() {
    MoneyBill row = new MoneyBill();
    row.setStatus("PENDING");
    repo.insert(row);
    if (row.getStatus() != null) {
      row.setStatus("PAID");
    }
    repo.updateById(row);
  }
}`;
  assert(
    patchHits(src).length === 0,
    `合法 persist 正例不得误报：${JSON.stringify(patchHits(src))}`
  );
}

// 16) 嵌套块里的 persist 仍属声明作用域链 ⇒ 合法（正例）
{
  const src = `
class S {
  void f() {
    MoneyBill row = new MoneyBill();
    {
      repo.insert(row);
    }
    repo.updateById(row);
  }
}`;
  assert(patchHits(src).length === 0, `嵌套块 persist 正例：${JSON.stringify(patchHits(src))}`);
}

// ── B 判据：嵌套三元 null/primitive 拆箱（任意语句位置） ─────────────────

// 17) 声明赋值（P1-1 原形）⇒ 红
{
  const src = `
class S {
  void f() {
    Integer costCents = row.getTotalCostCents() != null
        ? (int) Math.min(row.getTotalCostCents(), Integer.MAX_VALUE)
        : row.getCostCents() == null ? null
        : (int) Math.min((long) row.getCostCents() * qty, Integer.MAX_VALUE);
  }
}`;
  assert(ternaryHits(src).length === 1, `声明赋值三元应命中：${JSON.stringify(ternaryHits(src))}`);
}

// 18) return 位置 ⇒ 红（旧版只认声明赋值）
{
  const src = `
class S {
  Integer f() {
    return a != null ? (int) a : b == null ? null : (int) b;
  }
}`;
  assert(ternaryHits(src).length === 1, `return 三元应命中：${JSON.stringify(ternaryHits(src))}`);
}

// 19) 方法实参位置 ⇒ 红
{
  const src = `
class S {
  void f() {
    sink(a != null ? (int) a : (b == null ? null : (int) b));
  }
}`;
  assert(ternaryHits(src).length === 1, `实参三元应命中：${JSON.stringify(ternaryHits(src))}`);
}

// 20) 字段初始化位置 ⇒ 红
{
  const src = `
class S {
  Integer x = a != null ? (int) a : (b == null ? null : (int) b);
}`;
  assert(
    ternaryHits(src).length === 1,
    `字段初始化三元应命中：${JSON.stringify(ternaryHits(src))}`
  );
}

// 21) 普通赋值（非声明）⇒ 红
{
  const src = `
class S {
  void f() {
    x = a != null ? (int) a : (b == null ? null : (int) b);
  }
}`;
  assert(ternaryHits(src).length === 1, `普通赋值三元应命中：${JSON.stringify(ternaryHits(src))}`);
}

// 22) 条件分支内的三元 ⇒ 红
{
  const src = `
class S {
  void f() {
    if (flag) {
      sink(a != null ? (int) a : (b == null ? null : (int) b));
    }
  }
}`;
  assert(
    ternaryHits(src).length === 1,
    `条件分支内三元应命中：${JSON.stringify(ternaryHits(src))}`
  );
}

// 23) 显式 if/else 保持 null ⇒ 不红
{
  const src = `
class S {
  void f() {
    Integer costCents = null;
    if (row.getTotalCostCents() != null) {
      costCents = (int) Math.min(row.getTotalCostCents(), Integer.MAX_VALUE);
    } else if (row.getCostCents() != null) {
      costCents = (int) Math.min((long) row.getCostCents() * qty, Integer.MAX_VALUE);
    }
  }
}`;
  assert(ternaryHits(src).length === 0, `显式分支不应报：${JSON.stringify(ternaryHits(src))}`);
}

// 24) 独立并列三元（各 1 层）⇒ 不红（不得因 qCount>=2 误报）
{
  const src = `
class S {
  void f() {
    Long total = a == null ? 0L : (long) a;
    Long other = b == null ? 0L : (long) b;
    sink(a == null ? null : a.toString(), b == null ? null : b.toString());
  }
}`;
  assert(ternaryHits(src).length === 0, `独立三元不应报：${JSON.stringify(ternaryHits(src))}`);
}

// 25) 单层 cond ? null : (int) x ⇒ 不报（javac 实证不拆箱，类型为包装类）
{
  const src = `
class S {
  Integer f(boolean flag, int x) {
    return flag ? null : (int) x;
  }
}`;
  assert(
    ternaryHits(src).length === 0,
    `单层 null+cast 不应报：${JSON.stringify(ternaryHits(src))}`
  );
}

// 26) 注释里的旧缺陷形态不报（等长掩码生效）
{
  const src = `
class S {
  // Integer costCents = a != null ? (int) a : b == null ? null : (int) b;
  // MoneyBill patch = new MoneyBill(); repo.update(patch, null);
  void f() {}
}`;
  const masked = maskJavaComments(src);
  assert(!masked.includes('Integer costCents'), '注释应被掩码');
  assert(
    violationsInSource('a.java', src, hasPrimitive).length === 0,
    `注释形态不应报：${JSON.stringify(violationsInSource('a.java', src, hasPrimitive))}`
  );
}

// ── P1-8：文本块掩码 + 类表解析 fail-closed ─────────────────────────────

// 27) 文本块里出现「看起来像违规」的文本 ⇒ 不报（被正确掩码，不误伤）
{
  const src = `
class S {
  String doc = """
      MoneyBill patch = new MoneyBill();
      repo.update(patch, null);
      Integer x = a != null ? (int) a : b == null ? null : (int) b;
      """;
  void f() {}
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(v.length === 0, `文本块内容不应被当代码：${JSON.stringify(v)}`);
}

// 28) 文本块**之后**的真实违规仍被抓住（文本块不能把后面的代码吃掉）
{
  const src = `
class S {
  String doc = """
      hello \\"world\\"
      """;
  void f() {
    MoneyBill patch = new MoneyBill();
    repo.updateById(patch);
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(
    rule(v, 'primitive-entity-patch').length === 1,
    `文本块之后的违规必须被抓住：${JSON.stringify(v)}`
  );
}

// 29) 文本块**之前**的真实违规仍被抓住
{
  const src = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    repo.updateById(patch);
  }
  String doc = """
      tail
      """;
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(
    rule(v, 'primitive-entity-patch').length === 1,
    `文本块之前的违规必须被抓住：${JSON.stringify(v)}`
  );
}

// 30) 未闭合文本块 ⇒ fail-closed（unparseable-source），不得靠「掩到文件尾」让违规消失
{
  const src = `
class S {
  String doc = """
      unterminated
  void f() {
    MoneyBill patch = new MoneyBill();
    repo.updateById(patch);
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(
    rule(v, 'unparseable-source').length === 1,
    `未闭合文本块应 fail-closed：${JSON.stringify(v)}`
  );
}

// 31) maskJavaSource：正常文本块掩码后不残留内容，且后续代码完整可见
{
  const { text, errors } = maskJavaSource('String a = """\nx\n"""; int y = 1;');
  assert(errors.length === 0, `正常文本块不应报错：${JSON.stringify(errors)}`);
  assert(text.includes('int y = 1'), `文本块后代码应可见：${JSON.stringify(text)}`);
  assert(!text.includes('x'), `文本块内容应被掩掉：${JSON.stringify(text)}`);
}

// 32) 类表解析：畸形/缺失/错位 ⇒ fail-closed（抛错）
{
  let threw = 0;
  try {
    parseTypeDecl('a/Foo.java', 'public class Bar { private int x; }');
  } catch {
    threw++;
  }
  assert(threw === 1, '类名与文件名不一致应抛错');

  threw = 0;
  try {
    parseTypeDecl('a/Foo.java', 'just some text without type declaration');
  } catch {
    threw++;
  }
  assert(threw === 1, '无类型声明应抛错');

  threw = 0;
  try {
    parseTypeDecl('a/Foo.java', 'public class Foo { private int x; ');
  } catch {
    threw++;
  }
  assert(threw === 1, '花括号不配平应抛错');

  threw = 0;
  try {
    parseTypeDecl('a/Foo.java', 'public class Foo { String s = "unterminated; private int x; }');
  } catch {
    threw++;
  }
  assert(threw === 1, '未闭合字符串应抛错');

  const ok = parseTypeDecl('a/Foo.java', 'public class Foo { private long grossCents; }');
  assert(
    ok.className === 'Foo' && ok.hasPrimitiveField === true,
    `正常类应解析成功：${JSON.stringify(ok)}`
  );
  const boxed = parseTypeDecl('a/Bar.java', 'public class Bar { private Long grossCents; }');
  assert(boxed.hasPrimitiveField === false, `包装类型字段不算 primitive：${JSON.stringify(boxed)}`);
  const staticOnly = parseTypeDecl(
    'a/Baz.java',
    'public class Baz { private static final int MAX = 3; private String s; }'
  );
  assert(staticOnly.hasPrimitiveField === false, `仅 static 常量不算实体 primitive 列`);
}

// 33) 真跑 buildPrimitiveClassMap + scanRepo（临时夹具仓）——防 stub 假绿
{
  const root = mkdtempSync(join(tmpdir(), 'primitive-gate-'));
  try {
    const dir = join(root, 'services', 'demo', 'src', 'main', 'java', 'demo');
    mkdirSync(dir, { recursive: true });
    writeFileSync(
      join(dir, 'MoneyBill.java'),
      'package demo;\npublic class MoneyBill {\n  private long grossCents;\n  private String status;\n}\n'
    );
    writeFileSync(
      join(dir, 'BoxedLedger.java'),
      'package demo;\npublic class BoxedLedger {\n  private Long grossCents;\n  private String status;\n}\n'
    );
    writeFileSync(
      join(dir, 'BadService.java'),
      `package demo;
class BadService {
  void confirm() {
    MoneyBill patch = new MoneyBill();
    patch.setStatus("CONFIRMED");
    repo.update(patch, Wrappers.lambdaQuery().eq("merchant_id", 1));
  }
}
`
    );
    writeFileSync(
      join(dir, 'GoodService.java'),
      `package demo;
class GoodService {
  void confirm() {
    repo.update(null, new UpdateWrapper<MoneyBill>().set("status", "CONFIRMED"));
  }
}
`
    );

    const map = buildPrimitiveClassMap(root);
    assert(
      map.has('MoneyBill'),
      `buildPrimitiveClassMap 应识别 primitive 实体：${[...map.keys()]}`
    );
    assert(!map.has('BoxedLedger'), `包装类型实体不应进 primitive 表：${[...map.keys()]}`);

    const { filesScanned, violations } = scanRepo(root);
    assert(filesScanned === 4, `scanRepo 应扫 4 个 main java 文件，实际 ${filesScanned}`);
    assert(
      violations.length === 1 &&
        violations[0].file.endsWith('BadService.java') &&
        violations[0].rule === 'primitive-entity-patch',
      `scanRepo 应只报 BadService：${JSON.stringify(violations)}`
    );
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
}

// 34) 类表畸形（夹具仓里有畸形文件）⇒ buildPrimitiveClassMap 抛错（不得静默跳过）
{
  const root = mkdtempSync(join(tmpdir(), 'primitive-gate-bad-'));
  try {
    const dir = join(root, 'services', 'demo', 'src', 'main', 'java', 'demo');
    mkdirSync(dir, { recursive: true });
    writeFileSync(join(dir, 'Broken.java'), 'public class Broken { private int x; ');
    let threw = false;
    try {
      buildPrimitiveClassMap(root);
    } catch {
      threw = true;
    }
    assert(threw, '畸形类文件必须让 buildPrimitiveClassMap fail-closed');
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
}

// 35) 真实仓库：primitive 类表锚点在 + 阈值收紧（防解析器退化后门禁恒绿）
{
  const map = buildPrimitiveClassMap(process.cwd());
  assert(map.size >= 158, `真实仓库 primitive 实体类数量异常（下限 158）：${map.size}`);
  for (const anchor of ['MerchantSettlementBill', 'CabinetOrder', 'CacheEntry', 'Merchant']) {
    assert(
      PRIMITIVE_ANCHORS.includes(anchor),
      `G 锚点应包含 ${anchor}：${PRIMITIVE_ANCHORS.join(',')}`
    );
    assert(map.has(anchor), `真实仓库 primitive 锚点缺失：${anchor}`);
  }
  // 嵌套类锚点（CacheEntry 在 CacheService 内部）与同名不同包并集锚点（Merchant）都必须真入表
  assert(map.has('CacheEntry'), '嵌套类 CacheEntry 应入表');
  assert(map.has('Merchant'), '同名不同包并集 Merchant 应入表');
  const real = scanRepo(process.cwd(), { classMap: map });
  assert(real.filesScanned >= 1700, `真实仓库扫描文件数异常（下限 1700）：${real.filesScanned}`);
  assert(
    real.violations.length === 0,
    `真实仓库不得有违规：${JSON.stringify(real.violations.slice(0, 5))}`
  );
}

// ── 第三轮回派 C/D/E/F/G（2026-12-31）──────────────────────────────────────

const unprovenHits = (src) =>
  rule(violationsInSource('a.java', src, hasPrimitive), 'primitive-entity-patch-unproven');

// C1) 无花括号条件里 insert 不得洗白 ⇒ 红
{
  const src = `
class S {
  void f(boolean flag) {
    MoneyBill patch = new MoneyBill();
    if (flag) repo.insert(patch);
    repo.updateById(patch);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `无花括号条件内 persist 不得洗白：${JSON.stringify(patchHits(src))}`
  );
}

// C2) lambda 内 insert 不得洗白 ⇒ 红
{
  const src = `
class S {
  void f(java.util.List<MoneyBill> list) {
    MoneyBill patch = new MoneyBill();
    list.forEach(x -> repo.insert(patch));
    repo.updateById(patch);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `lambda 内 persist 不得洗白：${JSON.stringify(patchHits(src))}`
  );
}

// C3) 匿名类体内 insert 不得洗白 ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    Runnable r = new Runnable() {
      public void run() {
        repo.insert(patch);
      }
    };
    repo.updateById(patch);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `匿名类体内 persist 不得洗白：${JSON.stringify(patchHits(src))}`
  );
}

// C4) 正例：无花括号条件外（同一作用域、非不确定上下文）的 insert 仍算已持久化
{
  const src = `
class S {
  void f() {
    MoneyBill row = new MoneyBill();
    repo.insert(row);
    repo.updateById(row);
  }
}`;
  assert(patchHits(src).length === 0, `正常 persist 正例不应报：${JSON.stringify(patchHits(src))}`);
}

// D1) 同名变量遮蔽（合法 Java：局部变量遮蔽字段）：内层 new 出来的 patch 不得借用外层仓库读安全字段洗白 ⇒ 红一次
{
  const src = `
class S {
  private MoneyBill outer = billRepository.findById(1L);
  void f(boolean flag) {
    if (flag) {
      MoneyBill outer = new MoneyBill();
      repo.updateById(outer);
    }
    repo.updateById(outer);
  }
}`;
  const hits = patchHits(src);
  assert(hits.length === 1, `遮蔽内层 patch 应判红且只报内层一次：${JSON.stringify(hits)}`);
  assert(hits[0].line === 7, `命中的应是内层 updateById（第 7 行）：${JSON.stringify(hits)}`);
}

// D2) 内层 persist 不得洗白外层同名变量（合法 Java：内层局部遮蔽字段）⇒ 红
{
  const src = `
class S {
  private MoneyBill v = new MoneyBill();
  void f() {
    {
      MoneyBill v = new MoneyBill();
      repo.insert(v);
    }
    repo.updateById(v);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `内层 persist 不得洗白外层：${JSON.stringify(patchHits(src))}`
  );
}

// E1) updateBatchById(List.of(patch)) 列表字面量实参 ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    repo.updateBatchById(java.util.List.of(patch));
  }
}`;
  assert(
    patchHits(src).length === 1,
    `updateBatchById(List.of(patch)) 应命中：${JSON.stringify(patchHits(src))}`
  );
}

// E2) 列表变量实参 ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    java.util.List<MoneyBill> batch = java.util.List.of(patch);
    repo.updateBatchById(batch);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `updateBatchById(list 变量) 应命中：${JSON.stringify(patchHits(src))}`
  );
}

// E3) 正例：列表元素来自仓储整实体 ⇒ 不报
{
  const src = `
class S {
  void f() {
    MoneyBill loaded = billRepository.findById(1L);
    repo.updateBatchById(java.util.List.of(loaded));
  }
}`;
  assert(patchHits(src).length === 0, `仓储整实体列表不应报：${JSON.stringify(patchHits(src))}`);
}

// F1) builder 造 patch ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill patch = MoneyBill.builder().status("CONFIRMED").build();
    repo.updateById(patch);
  }
}`;
  assert(patchHits(src).length === 1, `builder patch 应命中：${JSON.stringify(patchHits(src))}`);
}

// F2) 跨方法返回的 patch ⇒ 红（旧实现解析不到声明直接跳过）
{
  const src = `
class S {
  void f() {
    MoneyBill patch = buildPatch();
    repo.updateById(patch);
  }
  private MoneyBill buildPatch() {
    MoneyBill p = new MoneyBill();
    p.setStatus("CONFIRMED");
    return p;
  }
}`;
  assert(patchHits(src).length === 1, `跨方法返回 patch 应命中：${JSON.stringify(patchHits(src))}`);
}

// F3) 形参 patch（方法体无仓储读/无 insert）⇒ fail-closed 判红
{
  const src = `
class S {
  void apply(MoneyBill patch) {
    repo.updateById(patch);
  }
}`;
  assert(
    unprovenHits(src).length === 1,
    `形参 patch 应 fail-closed 判红：${JSON.stringify(unprovenHits(src))}`
  );
}

// F4) 正例：形参来源按**变量级**追踪——所有调用点实参都是仓储整实体 ⇒ 不报
{
  const src = `
class S {
  void caller(Long id) {
    MoneyBill loaded = billRepository.findById(id);
    apply(loaded);
  }
  void apply(MoneyBill bill) {
    bill.setStatus("PAID");
    repo.updateById(bill);
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(v.length === 0, `形参（调用点实参为仓储整实体）正例不应报：${JSON.stringify(v)}`);
}

// F4b) 负例：方法体内有无关的仓储读不得洗白形参（第四轮：取消整块放行）
{
  const src = `
class S {
  void apply(MoneyBill bill) {
    MoneyBill existing = billRepository.findById(bill.getId());
    bill.setStatus("PAID");
    repo.updateById(bill);
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(
    rule(v, 'primitive-entity-patch-unproven').length === 1,
    `无关仓储读不得洗白形参：${JSON.stringify(v)}`
  );
}

// F4c) 负例：只有一个安全调用点、另一个调用点传 patch ⇒ 不得洗白（全部调用点都要安全）
{
  const src = `
class S {
  void caller1(Long id) {
    apply(billRepository.findById(id));
  }
  void caller2() {
    MoneyBill patch = new MoneyBill();
    apply(patch);
  }
  void apply(MoneyBill bill) {
    repo.updateById(bill);
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(v.length > 0, `单个安全调用点不得洗白另一个 patch 调用点：${JSON.stringify(v)}`);
}

// F5) 正例：形参在方法内被 insert（upsert 形态）⇒ 不报
{
  const src = `
class S {
  void upsert(MoneyBill bill) {
    if (repo.selectById(bill.getId()) == null) {
      repo.insert(bill);
      return;
    }
    repo.updateById(bill);
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(v.length === 0, `upsert 形态正例不应报：${JSON.stringify(v)}`);
}

// F6) 正例：仓储读取的整实体 updateById 不报
{
  const src = `
class S {
  void f() {
    MoneyBill loaded = billRepository.findById(1L);
    loaded.setStatus("PAID");
    repo.updateById(loaded);
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(v.length === 0, `仓储整实体正例不应报：${JSON.stringify(v)}`);
}

// G1) 包私有字段也算 primitive 实体列
{
  const parsed = parseTypeDecl(
    'a/Foo.java',
    'public class Foo {\n  long grossCents;\n  String status;\n}'
  );
  assert(
    parsed.hasPrimitiveField === true,
    `包私有 primitive 字段应计入：${JSON.stringify(parsed)}`
  );
}

// G2) record 组件 / 构造器形参不算字段（不得把 record 误当 primitive 实体）
{
  const parsed = parseTypeDecl(
    'a/Bar.java',
    'public record Bar(boolean flag, int count) {\n  public Bar(boolean flag) {\n    this(flag, 0);\n  }\n}'
  );
  assert(
    parsed.hasPrimitiveField === false,
    `record 组件/构造器形参不算字段：${JSON.stringify(parsed)}`
  );
  const withMethod = parseTypeDecl(
    'a/Baz.java',
    'public class Baz {\n  private String s;\n  int calc(int a) {\n    int local = a + 1;\n    return local;\n  }\n}'
  );
  assert(
    withMethod.hasPrimitiveField === false,
    `方法形参/局部变量不算字段：${JSON.stringify(withMethod)}`
  );
}

// G3) 继承 primitive 父类 ⇒ 子类也算 primitive 实体（buildPrimitiveClassMap 继承闭包）
{
  const root = mkdtempSync(join(tmpdir(), 'primitive-gate-inherit-'));
  try {
    const dir = join(root, 'services', 'demo', 'src', 'main', 'java', 'demo');
    mkdirSync(dir, { recursive: true });
    writeFileSync(
      join(dir, 'BaseBill.java'),
      'package demo;\npublic class BaseBill {\n  private long grossCents;\n}\n'
    );
    writeFileSync(
      join(dir, 'SubBill.java'),
      'package demo;\npublic class SubBill extends BaseBill {\n  private String status;\n}\n'
    );
    writeFileSync(
      join(dir, 'Plain.java'),
      'package demo;\npublic class Plain {\n  private String status;\n}\n'
    );
    const map = buildPrimitiveClassMap(root);
    assert(map.has('BaseBill'), '父类应在 primitive 表');
    assert(map.has('SubBill'), `继承 primitive 父类的子类也应进表：${[...map.keys()]}`);
    assert(!map.has('Plain'), '无 primitive 字段的类不应进表');
    const sub = parseTypeDecl(
      'demo/SubBill.java',
      'public class SubBill extends BaseBill { private String s; }'
    );
    assert(sub.extendsName === 'BaseBill', `应解析出 extends：${JSON.stringify(sub)}`);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
}

// G4) 继承子类的 patch 也被门禁抓住（类表闭包生效）
{
  const root = mkdtempSync(join(tmpdir(), 'primitive-gate-inherit2-'));
  try {
    const dir = join(root, 'services', 'demo', 'src', 'main', 'java', 'demo');
    mkdirSync(dir, { recursive: true });
    writeFileSync(
      join(dir, 'BaseBill.java'),
      'package demo;\npublic class BaseBill {\n  private long grossCents;\n}\n'
    );
    writeFileSync(
      join(dir, 'SubBill.java'),
      'package demo;\npublic class SubBill extends BaseBill {\n  private String status;\n}\n'
    );
    writeFileSync(
      join(dir, 'Svc.java'),
      `package demo;
class Svc {
  void f() {
    SubBill patch = new SubBill();
    patch.setStatus("X");
    repo.updateById(patch);
  }
}
`
    );
    const { violations } = scanRepo(root);
    assert(
      violations.length === 1 && violations[0].rule === 'primitive-entity-patch',
      `继承子类 patch 应被抓住：${JSON.stringify(violations)}`
    );
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
}

// ── 第四轮回派 C/D/E/F/G（2026-12-31 复审）────────────────────────────────

// C5) 三元分支里 insert 不算已持久化 ⇒ 红
{
  const src = `
class S {
  void f(boolean flag) {
    MoneyBill patch = new MoneyBill();
    Object o = flag ? repo.insert(patch) : null;
    repo.updateById(patch);
  }
}`;
  assert(patchHits(src).length === 1, `三元里 persist 不得洗白：${JSON.stringify(patchHits(src))}`);
}

// C6) 短路右侧 insert 不算已持久化（&& 与 ||）⇒ 红
{
  const src = `
class S {
  void f(boolean flag) {
    MoneyBill p1 = new MoneyBill();
    if (flag && repo.insert(p1) > 0) { }
    repo.updateById(p1);
    MoneyBill p2 = new MoneyBill();
    boolean b = flag || repo.insert(p2) > 0;
    repo.updateById(p2);
  }
}`;
  assert(patchHits(src).length === 2, `短路里 persist 不得洗白：${JSON.stringify(patchHits(src))}`);
}

// C7) 局部类体里的 insert 不算已持久化 ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    class Local {
      void g() { repo.insert(patch); }
    }
    repo.updateById(patch);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `局部类里 persist 不得洗白：${JSON.stringify(patchHits(src))}`
  );
}

// C8) 非仓储接收者的 insert/save 不算持久化（校验接收者）⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill p1 = new MoneyBill();
    auditService.insert(p1);
    repo.updateById(p1);
    MoneyBill p2 = new MoneyBill();
    someCache.save(p2);
    repo.updateById(p2);
  }
}`;
  assert(
    patchHits(src).length === 2,
    `非仓储接收者 persist 不得洗白：${JSON.stringify(patchHits(src))}`
  );
}

// C9) 形参/unknown persist 看顺序：update 之后的 insert 不算 ⇒ 红
{
  const src = `
class S {
  void apply(MoneyBill bill) {
    repo.updateById(bill);
    repo.insert(bill);
  }
}`;
  assert(
    unprovenHits(src).length === 1,
    `update 之后的 persist 不得洗白：${JSON.stringify(unprovenHits(src))}`
  );
}

// C10) 形参/unknown persist 看重赋值：insert 后重赋值再 update ⇒ 红
{
  const src = `
class S {
  void apply(MoneyBill bill) {
    repo.insert(bill);
    bill = new MoneyBill();
    repo.updateById(bill);
  }
}`;
  assert(patchHits(src).length === 1, `重赋值后 persist 失效：${JSON.stringify(patchHits(src))}`);
}

// C11) 正例：insert 与 update 在**同一分支**（persist 支配 update）⇒ 不红
{
  const src = `
class S {
  void f(boolean flag) {
    MoneyBill patch = new MoneyBill();
    if (flag) {
      repo.insert(patch);
      repo.updateById(patch);
    }
  }
}`;
  assert(
    patchHits(src).length === 0,
    `同分支 insert→update 正例不应报：${JSON.stringify(patchHits(src))}`
  );
}

// C12) 形参 persist 在条件分支里（分支可能不跑）⇒ 不算已持久化 ⇒ 红
{
  const src = `
class S {
  void apply(MoneyBill bill, boolean flag) {
    if (flag) {
      repo.insert(bill);
    }
    repo.updateById(bill);
  }
}`;
  assert(
    unprovenHits(src).length === 1,
    `条件分支内 persist 不得洗白形参：${JSON.stringify(unprovenHits(src))}`
  );
}

// D3) lambda 形参遮蔽外层同名 safe 字段（合法 Java：lambda 形参可遮蔽字段）⇒ 内层红一次、外层字段不误红
{
  const src = `
class S {
  private MoneyBill op = repo.findById(1L);
  void f(java.util.List<MoneyBill> list) {
    list.forEach(op -> {
      repo.updateById(op);
    });
    repo.updateById(op);
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(
    unprovenHits(src).length === 1 && patchHits(src).length === 0,
    `lambda 形参遮蔽外层 safe 字段应判红一次且只内层：${JSON.stringify(v)}`
  );
}

// D4) instanceof 模式变量遮蔽外层同名 safe 字段（合法 Java：模式变量可遮蔽字段）⇒ 内层红一次、外层 this.mb 不误红
{
  const src = `
class S {
  private MoneyBill mb = repo.findById(1L);
  void f(Object x) {
    if (x instanceof MoneyBill mb) {
      repo.updateById(mb);
    }
    repo.updateById(this.mb);
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(
    unprovenHits(src).length === 1 && patchHits(src).length === 0,
    `instanceof 模式变量不得解析到外层 safe 字段：${JSON.stringify(v)}`
  );
}

// E4) updateBatchById(List.of(a, b)) 多元素全查（两个都是 patch ⇒ 两条）
{
  const src = `
class S {
  void f() {
    MoneyBill a = new MoneyBill();
    MoneyBill b = new MoneyBill();
    repo.updateBatchById(java.util.List.of(a, b));
  }
}`;
  assert(patchHits(src).length === 2, `多元素集合实参应全查：${JSON.stringify(patchHits(src))}`);
}

// E5) 集合实参非裸标识符元素（内联 new / helper 调用）⇒ 红
{
  const src = `
class S {
  void f() {
    repo.updateBatchById(java.util.List.of(new MoneyBill()));
  }
}`;
  assert(patchHits(src).length === 1, `内联 new 元素应命中：${JSON.stringify(patchHits(src))}`);
}

// E6) ArrayList add 构造的集合变量 ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill a = new MoneyBill();
    java.util.List<MoneyBill> list = new java.util.ArrayList<>();
    list.add(a);
    repo.updateBatchById(list);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `ArrayList add 构造应命中：${JSON.stringify(patchHits(src))}`
  );
}

// E7) List.copyOf / 变量传递 ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill a = new MoneyBill();
    java.util.List<MoneyBill> batch = java.util.List.of(a);
    java.util.List<MoneyBill> copy = java.util.List.copyOf(batch);
    repo.updateBatchById(copy);
  }
}`;
  assert(patchHits(src).length === 1, `List.copyOf 应命中：${JSON.stringify(patchHits(src))}`);

  const streamed = `
class S {
  void f() {
    MoneyBill a = new MoneyBill();
    java.util.List<MoneyBill> batch = java.util.List.of(a);
    java.util.List<MoneyBill> copy = batch.stream().toList();
    repo.updateBatchById(copy);
  }
}`;
  assert(
    patchHits(streamed).length === 1,
    `stream().toList() 应命中：${JSON.stringify(patchHits(streamed))}`
  );
}

// E8) 正例：for-each 源为仓储结果 + map.values（容器由仓储结果 put）⇒ 不红
{
  const src = `
class S {
  void f() {
    java.util.Map<String, MoneyBill> m = new java.util.LinkedHashMap<>();
    for (MoneyBill x : repo.selectList(null)) {
      m.put(x.getId(), x);
    }
    for (MoneyBill y : m.values()) {
      repo.updateById(y);
    }
  }
}`;
  assert(
    patchHits(src).length === 0 && unprovenHits(src).length === 0,
    `仓储结果 values 正例不应报：${JSON.stringify(violationsInSource('a.java', src, hasPrimitive))}`
  );
}

// E9) 负例：values()/stream() 不无条件 safe（源未知 ⇒ 判红）
{
  const src = `
class S {
  void f(java.util.Map<String, MoneyBill> m) {
    for (MoneyBill y : m.values()) {
      repo.updateById(y);
    }
  }
}`;
  assert(
    unprovenHits(src).length === 1,
    `未知源 values 不得无条件 safe：${JSON.stringify(unprovenHits(src))}`
  );
}

// F7) this / super / 裸 / service 上的 updateById 都纳入判据 ⇒ 各红
{
  const src = `
class S extends Base {
  void f() {
    MoneyBill p1 = new MoneyBill();
    this.updateById(p1);
    MoneyBill p2 = new MoneyBill();
    someService.updateById(p2);
    MoneyBill p3 = new MoneyBill();
    updateById(p3);
    MoneyBill p4 = new MoneyBill();
    super.updateById(p4);
  }
}`;
  assert(
    patchHits(src).length === 4,
    `this/service/裸/super updateById 应全部命中：${JSON.stringify(patchHits(src))}`
  );
}

// F8) 实参强转 / requireNonNull / 字段 / 数组 / 内联 builder / helper 不得跳过
{
  const cast = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    repo.updateById((MoneyBill) patch);
  }
}`;
  assert(patchHits(cast).length === 1, `强转实参应命中：${JSON.stringify(patchHits(cast))}`);

  const rn = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    repo.updateById(java.util.Objects.requireNonNull(patch));
  }
}`;
  assert(patchHits(rn).length === 1, `requireNonNull 实参应命中：${JSON.stringify(patchHits(rn))}`);

  const field = `
class S {
  private MoneyBill field = new MoneyBill();
  void f() {
    repo.updateById(field);
  }
}`;
  assert(patchHits(field).length === 1, `字段实参应命中：${JSON.stringify(patchHits(field))}`);

  const arr = `
class S {
  void f() {
    MoneyBill[] arr = new MoneyBill[] { new MoneyBill() };
    repo.updateById(arr[0]);
  }
}`;
  assert(patchHits(arr).length === 1, `数组元素实参应命中：${JSON.stringify(patchHits(arr))}`);

  const builder = `
class S {
  void f() {
    repo.updateById(MoneyBill.builder().status("X").build());
  }
}`;
  assert(
    patchHits(builder).length === 1,
    `内联 builder 实参应命中：${JSON.stringify(patchHits(builder))}`
  );

  const helper = `
class S {
  void f() {
    repo.updateById(buildPatch());
  }
  private MoneyBill buildPatch() {
    MoneyBill p = new MoneyBill();
    return p;
  }
}`;
  assert(
    patchHits(helper).length === 1,
    `helper 返回 patch 实参应命中：${JSON.stringify(patchHits(helper))}`
  );
}

// F9) 重赋值重新分类：分支内换成仓储整实体后再 update（同分支）⇒ 不红
{
  const src = `
class S {
  void f(Long id, boolean flag) {
    MoneyBill c = new MoneyBill();
    if (flag) {
      c = repo.findByIdForUpdate(id).orElseThrow();
      repo.updateById(c);
    } else {
      c.setStatus("NEW");
      repo.insert(c);
    }
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(v.length === 0, `重赋值成仓储整实体正例不应报：${JSON.stringify(v)}`);
}

// F10) 多声明符 `Type a = x, b = y;` ⇒ 两个都进表 ⇒ 红
{
  const src = `
class S {
  void f() {
    MoneyBill a = new MoneyBill(), b = new MoneyBill();
    repo.updateById(b);
  }
}`;
  assert(patchHits(src).length === 1, `多声明符应命中：${JSON.stringify(patchHits(src))}`);
}

// F11) 仓储名接收者上的非读方法（buildPatch）⇒ 判红（旧夹具固化成正例，第五轮改判红）
{
  const src = `
class S {
  void f(Long id) {
    MoneyBill x = billRepository.buildPatch(id);
    repo.updateById(x);
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(
    v.length === 1 && rule(v, 'primitive-entity-patch-unproven').length === 1,
    `billRepository.buildPatch() 非读方法不得判 safe：${JSON.stringify(v)}`
  );
}

// F12) 复合三元：两分支都 safe ⇒ 不红；含 patch 分支 ⇒ 红
{
  const ok = `
class S {
  void f(boolean c, Long id) {
    MoneyBill x = c ? repo.findA(id) : repo.findB(id);
    repo.updateById(x);
  }
}`;
  assert(violationsInSource('a.java', ok, hasPrimitive).length === 0, `复合三元 safe 正例不应报`);

  const bad = `
class S {
  void f(boolean c, Long id) {
    MoneyBill x = c ? new MoneyBill() : repo.findB(id);
    repo.updateById(x);
  }
}`;
  assert(
    patchHits(bad).length === 1,
    `复合三元含 patch 分支应命中：${JSON.stringify(patchHits(bad))}`
  );
}

// F13) orElse：safe 实参 ⇒ 不红；patch 实参（不得被 base 的 safe 掩盖）⇒ 红
{
  const ok = `
class S {
  void f(Long id) {
    MoneyBill x = repo.findById(id).orElse(repo.findB(id));
    repo.updateById(x);
  }
}`;
  assert(violationsInSource('a.java', ok, hasPrimitive).length === 0, `orElse(safe) 正例不应报`);

  const bad = `
class S {
  void f(Long id) {
    MoneyBill x = repo.findById(id).orElse(new MoneyBill());
    repo.updateById(x);
  }
}`;
  assert(patchHits(bad).length === 1, `orElse(patch) 应命中：${JSON.stringify(patchHits(bad))}`);
}

// F14) helper 重载：任一重载返回 patch ⇒ patch；全部重载 safe ⇒ safe
{
  const mixed = `
class S {
  void f(Long id) {
    MoneyBill x = load(id);
    repo.updateById(x);
  }
  private MoneyBill load(Long id) {
    return repo.findById(id);
  }
  private MoneyBill load(Long id, boolean flag) {
    return new MoneyBill();
  }
}`;
  assert(patchHits(mixed).length === 1, `重载含 patch 应命中：${JSON.stringify(patchHits(mixed))}`);

  const allSafe = `
class S {
  void f(Long id) {
    MoneyBill x = load(id);
    repo.updateById(x);
  }
  private MoneyBill load(Long id) {
    return repo.findById(id);
  }
  private MoneyBill load(String id) {
    return repo.findByName(id);
  }
}`;
  assert(
    violationsInSource('a.java', allSafe, hasPrimitive).length === 0,
    `重载全 safe 正例不应报`
  );
}

// F15) FQCN 声明与 new ⇒ 红
{
  const src = `
class S {
  void f() {
    com.foo.MoneyBill p = new com.foo.MoneyBill();
    repo.updateById(p);
  }
}`;
  assert(patchHits(src).length === 1, `FQCN patch 应命中：${JSON.stringify(patchHits(src))}`);
}

// F16) Optional 别名：repo 返回的 Optional 变量 ifPresent ⇒ 元素 safe 正例
{
  const src = `
class S {
  void f(Long id) {
    java.util.Optional<MoneyBill> o = repo.findById(id);
    o.ifPresent(x -> {
      repo.updateById(x);
    });
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(v.length === 0, `Optional 别名正例不应报：${JSON.stringify(v)}`);
}

// G5) char 字段也是 primitive 列
{
  const parsed = parseTypeDecl('a/Foo.java', 'public class Foo { private char flag; }');
  assert(parsed.hasPrimitiveField === true, `char 字段应计入 primitive：${JSON.stringify(parsed)}`);
}

// G6) FQCN extends（取简单名）
{
  const parsed = parseTypeDecl(
    'a/Sub.java',
    'public class Sub extends com.foo.BaseBill { private String s; }'
  );
  assert(parsed.extendsName === 'BaseBill', `FQCN extends 应取简单名：${JSON.stringify(parsed)}`);
}

// G7) 包私有 helper 在文件名类型之前不假红
{
  const parsed = parseTypeDecl(
    'a/Foo.java',
    'class Helper { private long x; }\npublic class Foo { private String s; }'
  );
  assert(
    parsed.className === 'Foo' && parsed.hasPrimitiveField === false,
    `包私有 helper 在前不应错位：${JSON.stringify(parsed)}`
  );
}

// G8) 嵌套类 / 第二顶层类 / 同名不同包并集 / package-info 跳过
{
  const root = mkdtempSync(join(tmpdir(), 'primitive-gate-g8-'));
  try {
    const dir = join(root, 'services', 'demo', 'src', 'main', 'java', 'demo');
    const dir2 = join(dir, 'p2');
    mkdirSync(dir2, { recursive: true });
    writeFileSync(join(dir, 'package-info.java'), 'package demo;\n');
    writeFileSync(
      join(dir, 'Outer.java'),
      'package demo;\npublic class Outer {\n  private String s;\n  static class Inner { private long v; }\n}\n'
    );
    writeFileSync(
      join(dir, 'First.java'),
      'package demo;\nclass Helper1 { private int h; }\npublic class First { private String s; }\n'
    );
    writeFileSync(join(dir, 'Dup.java'), 'package demo;\npublic class Dup { private long z; }\n');
    writeFileSync(
      join(dir2, 'Dup.java'),
      'package demo.p2;\npublic class Dup { private String s; }\n'
    );
    const map = buildPrimitiveClassMap(root);
    assert(map.has('Inner'), `嵌套类应入表：${[...map.keys()]}`);
    assert(map.has('Helper1'), `第二顶层类应入表：${[...map.keys()]}`);
    assert(map.has('Dup'), `同名不同包应并集（任一有 primitive 即算）：${[...map.keys()]}`);
    assert(!map.has('First'), `First 自身无 primitive 字段不入表`);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
}

// G10) 三元变体：双括号/boolean/char/intValue/基本类型变量/Math.min/lambda 内嵌套 ⇒ 红
{
  const variants = [
    `Integer f(boolean flag, int x) { return flag ? (int) x : other ? null : ((int) x); }`,
    `Object f(boolean flag, boolean b) { return flag ? (boolean) b : other ? null : (boolean) b; }`,
    `Object f(boolean flag, char c) { return flag ? (char) c : other ? null : (char) c; }`,
    `Object f(boolean flag, Integer n) { return flag ? n.intValue() : other ? null : n.intValue(); }`,
    `Object f(boolean flag, int v) { return flag ? v : other ? null : v; }`,
    `Object f(boolean flag, int a, int b) { return flag ? Math.min(a, b) : other ? null : Math.min(a, b); }`,
    `void f(java.util.List<Integer> list) { list.forEach(x -> { Integer y = x != null ? (int) x : other ? null : (int) x; sink(y); }); }`
  ];
  for (const body of variants) {
    const src = `\nclass S {\n  ${body}\n}`;
    assert(
      ternaryHits(src).length === 1,
      `三元变体应命中：${body} → ${JSON.stringify(ternaryHits(src))}`
    );
  }
}

// G11) 未闭合字符字面量 ⇒ fail-closed（unparseable-source）
{
  const src = `
class S {
  char c = 'a;
  void f() {}
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(
    rule(v, 'unparseable-source').length === 1,
    `未闭合 char 应 fail-closed：${JSON.stringify(v)}`
  );
}

// ── 第五轮 C–G 点名残留销项（2027-01-02 冻结口径）─────────────────────────

// C-do) do 单句 insert 不得洗白（guardRegions 必须把 do 单句体算作不确定上下文）⇒ 红
{
  const src = `
class S {
  void f(boolean flag) {
    MoneyBill p = new MoneyBill();
    do repo.insert(p); while (flag);
    repo.updateById(p);
  }
}`;
  assert(patchHits(src).length === 1, `do 单句 insert 不得洗白：${JSON.stringify(patchHits(src))}`);
}

// C-upsert-1) upsert 条件语义：任意布尔开关的 if-insert-return 不是 upsert ⇒ 红
{
  const src = `
class S {
  void f(boolean flag) {
    MoneyBill patch = new MoneyBill();
    if (flag) {
      repo.insert(patch);
      return;
    }
    repo.updateById(patch);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `非存在性条件的 upsert 不得洗白：${JSON.stringify(patchHits(src))}`
  );
}

// C-upsert-2) upsert 条件极性反（!= null 真分支 insert）不是「记录不存在」⇒ 红
{
  const src = `
class S {
  void f(MoneyBill bill, Long id) {
    if (repo.selectById(id) != null) {
      repo.insert(bill);
      return;
    }
    repo.updateById(bill);
  }
}`;
  assert(
    unprovenHits(src).length + patchHits(src).length === 1,
    `条件极性反的 upsert 不得洗白：${JSON.stringify(violationsInSource('a.java', src, hasPrimitive))}`
  );
}

// C-upsert-3) 正例：存在性 null 检查的 upsert（if-else 与早返回）⇒ 不红
{
  const ifElse = `
class S {
  void apply(MoneyBill bill, Long id) {
    if (repo.selectById(id) == null) {
      repo.insert(bill);
    } else {
      repo.updateById(bill);
    }
  }
}`;
  assert(
    violationsInSource('a.java', ifElse, hasPrimitive).length === 0,
    `存在性检查 if-else upsert 正例不应报：${JSON.stringify(violationsInSource('a.java', ifElse, hasPrimitive))}`
  );
  const earlyReturn = `
class S {
  void apply(MoneyBill bill, Long id) {
    if (repo.selectById(id) == null) {
      repo.insert(bill);
      return;
    }
    repo.updateById(bill);
  }
}`;
  assert(
    violationsInSource('a.java', earlyReturn, hasPrimitive).length === 0,
    `存在性检查早返回 upsert 正例不应报：${JSON.stringify(violationsInSource('a.java', earlyReturn, hasPrimitive))}`
  );
}

// C-decl-new) 声明 new 各形态（final / var / 字段初始化 / 多声明符）⇒ 各红
{
  const variants = [
    `class S { void f() { final MoneyBill patch = new MoneyBill(); repo.updateById(patch); } }`,
    `class S { void f() { var patch = new MoneyBill(); repo.updateById(patch); } }`,
    `class S { private MoneyBill patch = new MoneyBill(); void f() { repo.updateById(patch); } }`,
    `class S { void f() { MoneyBill patch = new MoneyBill(), other = patch; repo.updateById(other); } }`
  ];
  for (const src of variants) {
    assert(
      patchHits(src).length === 1,
      `decl-new 形态应命中：${src} → ${JSON.stringify(patchHits(src))}`
    );
  }
}

// C-sibling) 兄弟方法同名 insert（字段形态）不得污染另一方法 ⇒ 红
{
  const src = `
class S {
  private MoneyBill patch = new MoneyBill();
  void a() {
    repo.insert(patch);
  }
  void b() {
    repo.updateById(patch);
  }
}`;
  assert(
    patchHits(src).length === 1,
    `兄弟方法字段 persist 不得洗白另一方法：${JSON.stringify(patchHits(src))}`
  );
}

// C-reassign-1) 条件/内块重赋：外层 safe 内层重赋 patch ⇒ 块外 update 红（不得回落外层安全绑定）
{
  const cond = `
class S {
  void f(boolean flag) {
    MoneyBill p = repo.findById(1L);
    if (flag) {
      p = new MoneyBill();
    }
    repo.updateById(p);
  }
}`;
  assert(
    patchHits(cond).length === 1,
    `条件内重赋 patch 后外层 update 应红：${JSON.stringify(patchHits(cond))}`
  );
  const block = `
class S {
  void f() {
    MoneyBill p = repo.findById(1L);
    {
      p = new MoneyBill();
    }
    repo.updateById(p);
  }
}`;
  assert(
    patchHits(block).length === 1,
    `内块重赋 patch 后外层 update 应红：${JSON.stringify(patchHits(block))}`
  );
}

// C-reassign-2) 条件重赋 safe 不得洗白外层 patch（条件可能不执行）⇒ 红；无条件重赋 safe 正例 ⇒ 绿
{
  const condSafe = `
class S {
  void f(boolean flag) {
    MoneyBill p = new MoneyBill();
    if (flag) {
      p = repo.findById(1L);
    }
    repo.updateById(p);
  }
}`;
  assert(
    patchHits(condSafe).length === 1,
    `条件重赋 safe 不得洗白外层 patch：${JSON.stringify(patchHits(condSafe))}`
  );
  const unconditionalSafe = `
class S {
  void f() {
    MoneyBill p = new MoneyBill();
    p = repo.findById(1L);
    repo.updateById(p);
  }
}`;
  assert(
    violationsInSource('a.java', unconditionalSafe, hasPrimitive).length === 0,
    `无条件重赋 safe 正例不应报：${JSON.stringify(violationsInSource('a.java', unconditionalSafe, hasPrimitive))}`
  );
}

// C-receiver) persist receiver 按声明类型判，不按名字后缀 ⇒ Cache billRepository 红、真 Repository/BillMapper 绿
{
  const localCache = `
class S {
  void f() {
    Cache billRepository = new Cache();
    MoneyBill p = new MoneyBill();
    billRepository.insert(p);
    repo.updateById(p);
  }
}`;
  assert(
    patchHits(localCache).length === 1,
    `局部 Cache billRepository 不得当仓储：${JSON.stringify(patchHits(localCache))}`
  );
  const paramCache = `
class S {
  void f(Cache billRepository) {
    MoneyBill p = new MoneyBill();
    billRepository.insert(p);
    repo.updateById(p);
  }
}`;
  assert(
    patchHits(paramCache).length === 1,
    `形参 Cache billRepository 不得当仓储：${JSON.stringify(patchHits(paramCache))}`
  );
  const fieldCache = `
class S {
  Cache billRepository;
  void f() {
    MoneyBill p = new MoneyBill();
    billRepository.insert(p);
    repo.updateById(p);
  }
}`;
  assert(
    patchHits(fieldCache).length === 1,
    `字段 Cache billRepository 不得当仓储：${JSON.stringify(patchHits(fieldCache))}`
  );
  const realRepo = `
class S {
  private BillRepository billRepository;
  void f() {
    MoneyBill p = new MoneyBill();
    billRepository.insert(p);
    repo.updateById(p);
  }
}`;
  assert(
    violationsInSource('a.java', realRepo, hasPrimitive).length === 0,
    `真实 BillRepository 字段 persist 正例不应报：${JSON.stringify(violationsInSource('a.java', realRepo, hasPrimitive))}`
  );
  const realMapperParam = `
class S {
  void f(BillMapper billRepository) {
    MoneyBill p = new MoneyBill();
    billRepository.insert(p);
    repo.updateById(p);
  }
}`;
  assert(
    violationsInSource('a.java', realMapperParam, hasPrimitive).length === 0,
    `真实 BillMapper 形参 persist 正例不应报：${JSON.stringify(violationsInSource('a.java', realMapperParam, hasPrimitive))}`
  );
}

// D5) 字段仓库读 safe + 同名形参 patch：形参 shadow 字段，必须进调用点解析（无调用点 ⇒ fail-closed 红）
{
  const src = `
class S {
  private MoneyBill patch = billRepository.findById(1L);
  void f(MoneyBill patch) {
    repo.updateById(patch);
  }
}`;
  const v = violationsInSource('a.java', src, hasPrimitive);
  assert(
    unprovenHits(src).length === 1 && patchHits(src).length === 0,
    `同名形参 shadow 字段仓库读应 fail-closed 红：${JSON.stringify(v)}`
  );
}

// D6) this.patch = new MoneyBill() / 裸 patch = new MoneyBill() 字段赋值必须跟踪 ⇒ 红
{
  const thisAssign = `
class S {
  private MoneyBill patch;
  void f() {
    this.patch = new MoneyBill();
    repo.updateById(patch);
  }
}`;
  assert(
    patchHits(thisAssign).length === 1,
    `this.patch = new 字段赋值应跟踪：${JSON.stringify(patchHits(thisAssign))}`
  );
  const bareAssign = `
class S {
  private MoneyBill patch;
  void f() {
    patch = new MoneyBill();
    repo.updateById(this.patch);
  }
}`;
  assert(
    patchHits(bareAssign).length === 1,
    `裸字段赋值应跟踪：${JSON.stringify(patchHits(bareAssign))}`
  );
}

// D7) 内块重赋作用域解析：外层 safe 内块重赋 patch ⇒ 外层红；内块局部 safe 遮蔽字段 patch 正例绿
{
  const innerReassign = `
class S {
  void f() {
    MoneyBill v = repo.findById(1L);
    {
      v = new MoneyBill();
    }
    repo.updateById(v);
  }
}`;
  assert(
    patchHits(innerReassign).length === 1,
    `内块重赋后外层 update 应红：${JSON.stringify(patchHits(innerReassign))}`
  );
  const legalShadow = `
class S {
  private MoneyBill patch = new MoneyBill();
  void f() {
    MoneyBill patch = billRepository.findById(1L);
    repo.updateById(patch);
  }
}`;
  assert(
    violationsInSource('a.java', legalShadow, hasPrimitive).length === 0,
    `合法局部 safe 遮蔽字段 patch 正例不应报：${JSON.stringify(violationsInSource('a.java', legalShadow, hasPrimitive))}`
  );
}

// E10) updateBatchById(batch.stream().toList()) / collect(Collectors.toList()) ⇒ 红
{
  const streamToList = `
class S {
  void f() {
    MoneyBill a = new MoneyBill();
    java.util.List<MoneyBill> batch = java.util.List.of(a);
    repo.updateBatchById(batch.stream().toList());
  }
}`;
  assert(
    patchHits(streamToList).length === 1,
    `batch.stream().toList() 应命中：${JSON.stringify(patchHits(streamToList))}`
  );
  const collect = `
class S {
  void f() {
    MoneyBill a = new MoneyBill();
    java.util.List<MoneyBill> batch = java.util.List.of(a);
    repo.updateBatchById(batch.stream().collect(java.util.stream.Collectors.toList()));
  }
}`;
  assert(
    patchHits(collect).length === 1,
    `collect(Collectors.toList()) 应命中：${JSON.stringify(patchHits(collect))}`
  );
}

// E11) add 后 stream 直参不得丢元素 ⇒ 红；安全源 stream 正例绿
{
  const addStream = `
class S {
  void f() {
    MoneyBill a = new MoneyBill();
    java.util.List<MoneyBill> list = new java.util.ArrayList<>();
    list.add(a);
    repo.updateBatchById(list.stream().toList());
  }
}`;
  assert(
    patchHits(addStream).length === 1,
    `add 后 stream 直参应命中：${JSON.stringify(patchHits(addStream))}`
  );
  const safeStream = `
class S {
  void f() {
    MoneyBill loaded = billRepository.findById(1L);
    java.util.List<MoneyBill> batch = java.util.List.of(loaded);
    repo.updateBatchById(batch.stream().toList());
  }
}`;
  assert(
    violationsInSource('a.java', safeStream, hasPrimitive).length === 0,
    `安全源 stream 正例不应报：${JSON.stringify(violationsInSource('a.java', safeStream, hasPrimitive))}`
  );
}

// E12) stream map 变换：安全源 map 成 new 实体不得被当恒等 ⇒ 红；identity patch ⇒ 红；safe→safe 正例绿
{
  const safeToNew = `
class S {
  void f() {
    MoneyBill a = repo.findById(1L);
    java.util.List<MoneyBill> batch = java.util.List.of(a);
    repo.updateBatchById(batch.stream().map(x -> new MoneyBill()).toList());
  }
}`;
  assert(
    patchHits(safeToNew).length === 1,
    `stream map 成 new 实体应命中：${JSON.stringify(patchHits(safeToNew))}`
  );
  const identityPatch = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    java.util.List<MoneyBill> batch = java.util.List.of(patch);
    repo.updateBatchById(batch.stream().map(x -> x).toList());
  }
}`;
  assert(
    patchHits(identityPatch).length === 1,
    `stream map 恒等 patch 应命中：${JSON.stringify(patchHits(identityPatch))}`
  );
  const safeToSafe = `
class S {
  void f() {
    MoneyBill a = repo.findById(1L);
    java.util.List<MoneyBill> batch = java.util.List.of(a);
    repo.updateBatchById(batch.stream().map(x -> repo.findById(x.getId())).toList());
  }
}`;
  assert(
    violationsInSource('a.java', safeToSafe, hasPrimitive).length === 0,
    `stream map safe→safe 正例不应报：${JSON.stringify(violationsInSource('a.java', safeToSafe, hasPrimitive))}`
  );
}

// E13) new ArrayList<>(map.values()) ⇒ 红
{
  const src = `
class S {
  void f() {
    java.util.Map<String, MoneyBill> m = new java.util.HashMap<>();
    MoneyBill patch = new MoneyBill();
    m.put("a", patch);
    repo.updateBatchById(new java.util.ArrayList<>(m.values()));
  }
}`;
  assert(
    patchHits(src).length === 1,
    `new ArrayList<>(map.values()) 应命中：${JSON.stringify(patchHits(src))}`
  );
}

// F17) billService.update(patch, wrapper) / this.update / 裸 update 都纳入；非 MP 第二参不误红
{
  const service = `
class S {
  void f() {
    MoneyBill patch = new MoneyBill();
    billService.update(patch, Wrappers.lambdaQuery().eq("id", 1));
  }
}`;
  assert(
    patchHits(service).length === 1,
    `billService.update(patch, wrapper) 应命中：${JSON.stringify(patchHits(service))}`
  );
  const thisUpdate = `
class S extends BaseService {
  void f() {
    MoneyBill patch = new MoneyBill();
    this.update(patch, Wrappers.lambdaUpdate().eq("id", 1));
  }
}`;
  assert(
    patchHits(thisUpdate).length === 1,
    `this.update(patch, wrapper) 应命中：${JSON.stringify(patchHits(thisUpdate))}`
  );
  const bare = `
class S extends BaseService {
  void f() {
    MoneyBill patch = new MoneyBill();
    update(patch, wrapper);
  }
}`;
  assert(
    patchHits(bare).length === 1,
    `裸 update(patch, wrapper) 应命中：${JSON.stringify(patchHits(bare))}`
  );
  const jdbc = `
class S {
  void f(MoneyBill patch) {
    jdbcTemplate.update("update t set x = ?", patch);
  }
}`;
  assert(
    violationsInSource('a.java', jdbc, hasPrimitive).length === 0,
    `非 MP 形态 update 正例不应报：${JSON.stringify(violationsInSource('a.java', jdbc, hasPrimitive))}`
  );
}

// F18) repository 读命名（by*）正例仍绿，读命名（find*）也绿；buildPatch 已在 F11 判红
{
  const byRead = `
class S {
  void f() {
    MoneyBill x = billRepository.byProduct(1L);
    repo.updateById(x);
  }
}`;
  assert(
    violationsInSource('a.java', byRead, hasPrimitive).length === 0,
    `仓储 by* 读方法正例不应报：${JSON.stringify(violationsInSource('a.java', byRead, hasPrimitive))}`
  );
}

// F19) orElseGet(() -> new MoneyBill()) 不得被 base safe 掩盖 ⇒ 红；安全回退正例绿
{
  const bad = `
class S {
  void f(Long id) {
    MoneyBill x = repo.findById(id).orElseGet(() -> new MoneyBill());
    repo.updateById(x);
  }
}`;
  assert(
    patchHits(bad).length === 1,
    `orElseGet(lambda new) 应命中：${JSON.stringify(patchHits(bad))}`
  );
  const good = `
class S {
  void f(Long id) {
    MoneyBill x = repo.findById(id).orElseGet(() -> repo.findById(2L));
    repo.updateById(x);
  }
}`;
  assert(
    violationsInSource('a.java', good, hasPrimitive).length === 0,
    `orElseGet 安全回退正例不应报：${JSON.stringify(violationsInSource('a.java', good, hasPrimitive))}`
  );
}

// F20) 跨文件同名方法：另一文件的无关安全 call site 不得洗白无真实调用点的形参（scanRepo 真跑）
{
  const root = mkdtempSync(join(tmpdir(), 'primitive-gate-cross-'));
  try {
    const dir = join(root, 'services', 'demo', 'src', 'main', 'java', 'demo');
    mkdirSync(dir, { recursive: true });
    writeFileSync(
      join(dir, 'MoneyBill.java'),
      'package demo;\npublic class MoneyBill { private long grossCents; }\n'
    );
    writeFileSync(
      join(dir, 'A.java'),
      `package demo;
class A {
  void apply(MoneyBill bill) {
    repo.updateById(bill);
  }
}
`
    );
    writeFileSync(
      join(dir, 'B.java'),
      `package demo;
class B {
  void apply(MoneyBill bill) {
    repo.updateById(bill);
  }
  void caller(Long id) {
    apply(billRepository.findById(id));
  }
}
`
    );
    const r = scanRepo(root);
    const inA = r.violations.filter((v) => v.file.endsWith('A.java'));
    assert(
      inA.length === 1 && inA[0].rule === 'primitive-entity-patch-unproven',
      `跨文件同名方法的无关安全调用点不得洗白 A：${JSON.stringify(r.violations)}`
    );
  } finally {
    rmSync(root, { recursive: true, force: true });
  }

  // 正例：方法名跨文件唯一且调用点实参为仓储整实体 ⇒ 不误红
  const root2 = mkdtempSync(join(tmpdir(), 'primitive-gate-cross-ok-'));
  try {
    const dir = join(root2, 'services', 'demo', 'src', 'main', 'java', 'demo');
    mkdirSync(dir, { recursive: true });
    writeFileSync(
      join(dir, 'MoneyBill.java'),
      'package demo;\npublic class MoneyBill { private long grossCents; }\n'
    );
    writeFileSync(
      join(dir, 'A.java'),
      `package demo;
class A {
  void applyUnique(MoneyBill bill) {
    repo.updateById(bill);
  }
}
`
    );
    writeFileSync(
      join(dir, 'B.java'),
      `package demo;
class B {
  void caller(Long id) {
    new A().applyUnique(billRepository.findById(id));
  }
}
`
    );
    const r2 = scanRepo(root2);
    assert(
      r2.violations.length === 0,
      `唯一方法名 + 安全调用点正例不应报：${JSON.stringify(r2.violations)}`
    );
  } finally {
    rmSync(root2, { recursive: true, force: true });
  }
}

console.log(`${TAG} OK: ${checks} checks`);
