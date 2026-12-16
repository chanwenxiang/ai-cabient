#!/usr/bin/env node
/**
 * `check-admin-write-gate-no-menu-fallback.mjs` 的负向用例。
 *
 *   node scripts/check-admin-write-gate-no-menu-fallback.test.mjs
 */
import { findMenuFallbackGates } from './check-admin-write-gate-no-menu-fallback.mjs';

const TAG = '[check-admin-write-gate-no-menu-fallback.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// 1) 旧 StockHealth 门闩（本轮修复前）必须命中
{
  const old = `
    const canOperate = computed(
      () => auth.hasPerm('ops:replenishment:edit') || canAccessPath('/replenishment')
    );
  `;
  assert(findMenuFallbackGates(old).length === 1, '写权限 || 菜单路径 必须命中');
}

// 2) 反向并列也命中
{
  assert(
    findMenuFallbackGates(`const ok = canAccessPath('/x') || auth.hasPerm('ops:x:edit');`)
      .length === 1,
    '菜单路径 || 写权限 必须命中'
  );
}

// 3) 合法的「两者缺一不可」守卫不得误伤
{
  const guard = `
    function requireWrite(perm: string, pagePath: string) {
      if (!auth.hasPerm(perm) || !canAccessPath(pagePath)) return false;
      return true;
    }
  `;
  assert(findMenuFallbackGates(guard).length === 0, '带 ! 的强化守卫不得误伤');
}

// 4) 纯写权限门闩不命中；注释里的旧写法不命中
{
  const good = `
    // 历史：auth.hasPerm('ops:x:edit') || canAccessPath('/x') 已删除
    const v = auth.hasPerm('ops:x:edit');
  `;
  assert(findMenuFallbackGates(good).length === 0, '注释与纯写权限不得命中');
}

console.log(`${TAG} OK：${checks} 项断言全过`);
