#!/usr/bin/env node
/**
 * `check-merchant-clear-session.mjs` 的负向用例。
 *
 *   node scripts/check-merchant-clear-session.test.mjs
 */
import { evaluateClearSession } from './check-merchant-clear-session.mjs';

const TAG = '[check-merchant-clear-session.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const full = `
export function clearSession() {
  uni.removeStorageSync(TOKEN_KEY);
  uni.removeStorageSync(USER_KEY);
  uni.removeStorageSync(COOKIE_AUTH_KEY);
  uni.removeStorageSync('merchant_me');
  clearDictOverrides();
  try { clearPreferredDeviceId(); } catch {}
  try { setOrgFilter(''); } catch {}
}
`;

// 1) 全量清理应绿
assert(evaluateClearSession(full).length === 0, '全量清理应放行');

// 2) 缺组织筛选必须红（P1-4 回归形态）
{
  const missingOrg = full.replace("try { setOrgFilter(''); } catch {}", '');
  const miss = evaluateClearSession(missingOrg);
  assert(miss.length === 1 && miss[0].includes('组织筛选'), '缺 setOrgFilter 必须红');
}

// 3) 直接用 storage key 清组织筛选也认
{
  const byKey = full.replace(
    "try { setOrgFilter(''); } catch {}",
    "uni.removeStorageSync('merchant_org_filter');"
  );
  assert(
    evaluateClearSession(byKey).length === 0,
    '显式 removeStorageSync(merchant_org_filter) 也应放行'
  );
}

// 4) 缺 token 清理必须红
{
  const miss = evaluateClearSession(full.replace('uni.removeStorageSync(TOKEN_KEY);', ''));
  assert(
    miss.some((m) => m === 'TOKEN_KEY'),
    '缺 TOKEN_KEY 必须红'
  );
}

// 5) 函数找不到应报解析器漂移
{
  const miss = evaluateClearSession('export function other() {}');
  assert(miss.length === 1 && miss[0].includes('找不到'), '解析器漂移应显式报错');
}

console.log(`${TAG} OK：${checks} 项断言全过`);
