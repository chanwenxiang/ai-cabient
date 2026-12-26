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
    expect(walletPage).toContain("hasPerm(me, 'merchant:wallet:apply')");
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
