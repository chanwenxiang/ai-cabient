import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-27 前端逐文件审查回归钉（商户端）：
 * 提现撤回权限显隐、上传 401 包装还原。
 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const walletPage = read('../components/WalletPage.vue');
const merchantApi = read('./merchant-api.ts');

describe('商户钱包提现撤回', () => {
  it('按钮显隐与 handler 同权限码，不靠点击后 toast 拦截', () => {
    // 实现为按 role 分流的多行三元（商户 wallet:apply / 线长 line-wallet:withdraw），
    // 模板显隐（me）与 handler 拦截（me.value）两处同码；me 未就绪 hasPerm 恒 false，fail-closed。
    expect(walletPage).toContain(
      "hasPerm(\n                  me,\n                  props.role === 'line' ? 'merchant:line-wallet:withdraw' : 'merchant:wallet:apply'"
    );
    expect(walletPage).toContain(
      "!hasPerm(\n      me.value,\n      props.role === 'line' ? 'merchant:line-wallet:withdraw' : 'merchant:wallet:apply'"
    );
    expect(walletPage).toContain('canWithdrawMerchantWithdraw(props.role, w.status)');
  });
});

describe('商户上传 401 还原', () => {
  it('两处上传都认 body.code===401 为刷新哨兵（X-Error-Mode 包装后 HTTP 恒 200）', () => {
    const hits = merchantApi.match(/body\?\.code === 401/g) || [];
    expect(hits.length).toBeGreaterThanOrEqual(2);
    expect(merchantApi).toContain(
      "res.statusCode === 401 ? 'UPLOAD_AUTH_EXPIRED' : '上传响应解析失败'"
    );
  });
});
