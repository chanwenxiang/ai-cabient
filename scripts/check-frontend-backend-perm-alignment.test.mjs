#!/usr/bin/env node
/**
 * `check-frontend-backend-perm-alignment.mjs` 的负向夹具（S8③：判据改动必须同批给可执行用例）。
 * 门禁尾部有 main 守卫，import 不会扫真实树。
 *
 *   node scripts/check-frontend-backend-perm-alignment.test.mjs
 */
import {
  extractBackendPerms,
  extractFrontendPerms
} from './check-frontend-backend-perm-alignment.mjs';

const TAG = '[check-frontend-backend-perm-alignment.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}
function sameSet(actual, expected) {
  const a = [...actual].sort();
  const e = [...expected].sort();
  return a.length === e.length && a.every((v, i) => v === e[i]);
}

// 1) 后端单值 + 多值注解都要提取
{
  const perms = extractBackendPerms(
    [
      'public class C {',
      '  @RequiresPermissions("ops:a:view")',
      '  public void a() {}',
      '  @RequiresPermissions({"ops:b:edit", "ops:c:delete"})',
      '  public void b() {}',
      '}'
    ].join('\n')
  );
  assert(
    sameSet(perms, ['ops:a:view', 'ops:b:edit', 'ops:c:delete']),
    `后端提取错误：${[...perms]}`
  );
}

// 2) 注释掉的注解不提取
{
  const perms = extractBackendPerms(
    ['public class C {', '  // @RequiresPermissions("ops:ghost:view")', '}'].join('\n')
  );
  assert(perms.size === 0, `注释不应提取：${[...perms]}`);
}

// 3) 纯字母参数（非权限码形态）不算权限码
{
  const perms = extractBackendPerms(
    ['public class C {', '  @RequiresPermissions("view")', '}'].join('\n')
  );
  assert(perms.size === 0, `纯字母不应算权限码：${[...perms]}`);
}

// 4) 前端 v-hasPermi 数组提取
{
  const perms = extractFrontendPerms(
    [
      '<template>',
      "  <button v-hasPermi=\"['ops:a:view', 'ops:b:edit']\">X</button>",
      '</template>'
    ].join('\n')
  );
  assert(sameSet(perms, ['ops:a:view', 'ops:b:edit']), `前端提取错误：${[...perms]}`);
}

// 5) HTML 注释里的指令不提取
{
  const perms = extractFrontendPerms(
    [
      '<template>',
      '  <!-- <button v-hasPermi="[\'ops:ghost:view\']">G</button> -->',
      '</template>'
    ].join('\n')
  );
  assert(perms.size === 0, `HTML 注释不应提取：${[...perms]}`);
}

// 6) 前后端差集：前端独有必须能被算出来（门禁 FAIL 判据本体）
{
  const be = extractBackendPerms('@RequiresPermissions("ops:a:view")');
  const fe = extractFrontendPerms("<i v-hasPermi=\"['ops:a:view', 'ops:d:create']\"></i>");
  const frontendOnly = [...fe].filter((p) => !be.has(p));
  assert(sameSet(frontendOnly, ['ops:d:create']), `前端独有应只含 ops:d:create：${frontendOnly}`);
}

console.log(`${TAG} OK：${checks} 条断言通过`);
