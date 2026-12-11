#!/usr/bin/env node
/**
 * check-frontend-backend-perm-alignment.mjs — 前后端权限码差集校验
 *
 * 背景：后端 Controller 用 @RequiresPermissions("xxx:xxx:xxx") 做权限守卫，
 * 前端 admin-vue 用 v-hasPermi="['xxx:xxx:xxx']" 做按钮可见性控制。
 * 历史上出现过前端按钮配了权限但后端没声明 → 点了直接 403 的尴尬场景。
 * 本门禁扫两边权限码做差集：
 *   - 前端有但后端没声明 → FAIL（按钮亮了但点不通）
 *   - 后端有但前端没用到 → WARN（可能是 Service 内部校验，不强制）
 *
 * node scripts/check-frontend-backend-perm-alignment.mjs
 * node scripts/check-frontend-backend-perm-alignment.mjs --self-test
 */
import { existsSync, mkdirSync, writeFileSync, rmSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-frontend-backend-perm-alignment]';

const BACKEND_DIR = join(root, 'services', 'trade-service', 'src', 'main', 'java');
const FRONTEND_DIR = join(root, 'clients', 'admin-vue', 'src', 'views');

function walk(dir, depth = 0) {
  if (depth > 8) return [];
  const out = [];
  let entries;
  try {
    entries = readdirSync(dir, { withFileTypes: true });
  } catch {
    return out;
  }
  for (const e of entries) {
    const p = join(dir, e.name);
    if (e.isDirectory()) out.push(...walk(p, depth + 1));
    else if (e.name.endsWith('.java') || e.name.endsWith('.vue')) out.push(p);
  }
  return out;
}

function maskComments(content) {
  return content
    .replace(/\/\*[\s\S]*?\*\//g, (m) => ' '.repeat(m.length))
    .replace(/\/\/.*$/gm, (m) => ' '.repeat(m.length))
    .replace(/<!--[\s\S]*?-->/g, (m) => ' '.repeat(m.length));
}

/** 提取后端 @RequiresPermissions 里的权限码 */
function extractBackendPerms(content) {
  const masked = maskComments(content);
  const perms = new Set();

  // 匹配 @RequiresPermissions("a:b:c") 或 @RequiresPermissions({"a:b:c", "d:e:f"})
  const RE = /@RequiresPermissions\s*\(([^)]+)\)/g;
  for (const m of masked.matchAll(RE)) {
    const arg = m[1];
    // 提取引号里的所有字符串
    const STRING_RE = /["']([^"']+)["']/g;
    for (const sm of arg.matchAll(STRING_RE)) {
      const p = sm[1].trim();
      // 过滤明显不是权限码的（纯英文单词，不含冒号）
      if (p.includes(':') || /^[a-zA-Z]+$/.test(p) === false) {
        perms.add(p);
      }
    }
  }

  return perms;
}

/** 提取前端 v-hasPermi 指令里的权限码 */
function extractFrontendPerms(content) {
  const masked = maskComments(content);
  const perms = new Set();

  // 匹配 v-hasPermi="['a:b:c', 'd:e:f']" 或 v-hasPermi="['a:b:c']"
  const RE = /v-hasPermi\s*=\s*["']\s*\[([^\]]*)\]\s*["']/g;
  for (const m of masked.matchAll(RE)) {
    const arrContent = m[1];
    const STRING_RE = /['"]([^'"]+)['"]/g;
    for (const sm of arrContent.matchAll(STRING_RE)) {
      const p = sm[1].trim();
      perms.add(p);
    }
  }

  return perms;
}

function run() {
  let backendPerms = new Set();
  let frontendPerms = new Set();

  // 扫后端
  if (existsSync(BACKEND_DIR)) {
    const files = walk(BACKEND_DIR);
    for (const f of files) {
      if (!f.endsWith('Controller.java')) continue;
      const content = readFileSync(f, 'utf-8');
      const perms = extractBackendPerms(content);
      for (const p of perms) backendPerms.add(p);
    }
  }

  // 扫前端
  if (existsSync(FRONTEND_DIR)) {
    const files = walk(FRONTEND_DIR);
    for (const f of files) {
      if (!f.endsWith('.vue')) continue;
      const content = readFileSync(f, 'utf-8');
      const perms = extractFrontendPerms(content);
      for (const p of perms) frontendPerms.add(p);
    }
  }

  console.log(`${TAG} 后端权限码 ${backendPerms.size} 个，前端 ${frontendPerms.size} 个`);

  // 差集
  const backendOnly = [...backendPerms].filter((p) => !frontendPerms.has(p)).sort();
  const frontendOnly = [...frontendPerms].filter((p) => !backendPerms.has(p)).sort();

  // merchant:* 前缀是 merchant-mp 小程序用的（路由守卫不是 v-hasPermi），
  // 不算 WARN——merchant 前端有后端校验即可。其他前缀（ops:/admin:）后端独有才值得关注。
  const backendOnlyWorthy = backendOnly.filter((p) => !p.startsWith('merchant:'));
  const backendOnlyMerchant = backendOnly.filter((p) => p.startsWith('merchant:'));

  if (backendOnlyMerchant.length > 0) {
    console.log(
      `${TAG} INFO：merchant:* 权限码 ${backendOnlyMerchant.length} 个，merchant-mp 用路由守卫（非 v-hasPermi），跳过`
    );
  }

  if (backendOnlyWorthy.length > 0) {
    console.warn(
      `${TAG} WARN：后端有 ${backendOnlyWorthy.length} 个非 merchant:* 权限码前端未用到（可能是 Service 内部校验）：`
    );
    for (const p of backendOnlyWorthy.slice(0, 15)) console.warn(`  - ${p}`);
    if (backendOnlyWorthy.length > 15)
      console.warn(`  ... 还有 ${backendOnlyWorthy.length - 15} 个`);
  }

  if (frontendOnly.length > 0) {
    console.error(
      `${TAG} FAIL：前端有 ${frontendOnly.length} 个权限码后端未声明（按钮亮了但会 403）：`
    );
    for (const p of frontendOnly) console.error(`  - ${p}`);
    process.exit(1);
  }

  if (backendOnlyWorthy.length === 0 && frontendOnly.length === 0) {
    console.log(`${TAG} OK：前后端权限码对齐（merchant:* 跳过）`);
  } else {
    console.log(`${TAG} OK（仅 merchant:* 跳过或非 merchant 后端独有为 WARN，未阻断）`);
  }
}

// -- Self-Test -------------------------------------------------------------
function selfTest() {
  console.log(`${TAG} 自检开始…`);
  const tmpDir = join(root, '.tmp', 'selftest-perm-alignment');
  mkdirSync(tmpDir, { recursive: true });

  // 后端有 ops:a:view, ops:b:edit, ops:c:delete
  // 前端用 ops:a:view, ops:b:edit, ops:d:create（d 后端没声明 → FAIL）
  const backendFile = join(tmpDir, 'MockController.java');
  writeFileSync(
    backendFile,
    [
      'public class MockController {',
      '  @RequiresPermissions("ops:a:view")',
      '  public void a() {}',
      '  @RequiresPermissions({"ops:b:edit", "ops:c:delete"})',
      '  public void b() {}',
      '}'
    ].join('\n')
  );

  const frontendFile = join(tmpDir, 'MockView.vue');
  writeFileSync(
    frontendFile,
    [
      '<template>',
      '  <button v-hasPermi="[\'ops:a:view\']">A</button>',
      '  <button v-hasPermi="[\'ops:b:edit\']">B</button>',
      '  <button v-hasPermi="[\'ops:d:create\']">D</button>',
      '</template>'
    ].join('\n')
  );

  const beContent = readFileSync(backendFile, 'utf-8');
  const feContent = readFileSync(frontendFile, 'utf-8');

  const bePerms = extractBackendPerms(beContent);
  const fePerms = extractFrontendPerms(feContent);

  const beOnly = [...bePerms].filter((p) => !fePerms.has(p));
  const feOnly = [...fePerms].filter((p) => !bePerms.has(p));

  let pass = 0,
    fail = 0;

  if (feOnly.length === 1 && feOnly[0] === 'ops:d:create') {
    console.log('  ✓ 前端独有权限 ops:d:create 被正确检测');
    pass++;
  } else {
    console.error(
      `  ✗ 前端独有权限检测失败 — expected ['ops:d:create'], got [${feOnly.join(', ')}]`
    );
    fail++;
  }

  if (beOnly.length === 1 && beOnly[0] === 'ops:c:delete') {
    console.log('  ✓ 后端独有权限 ops:c:delete 被正确检测');
    pass++;
  } else {
    console.error(
      `  ✗ 后端独有权限检测失败 — expected ['ops:c:delete'], got [${beOnly.join(', ')}]`
    );
    fail++;
  }

  try {
    rmSync(tmpDir, { recursive: true, force: true });
  } catch {}
  console.log(`${TAG} 自检结束：${pass}/${pass + fail} 通过`);
  process.exit(fail === 0 ? 0 : 1);
}

// 仅在直接执行时跑主链：被夹具 import 时不得顺手扫全树
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  if (process.argv.includes('--self-test') || process.argv.includes('--selftest')) {
    selfTest();
  } else {
    run();
  }
}

export { run as checkFrontendBackendPermAlignment, extractBackendPerms, extractFrontendPerms };
