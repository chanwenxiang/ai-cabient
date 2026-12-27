import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 发票红冲入口回归钉：后端 POST /invoices/{id}/red-flush（ops:invoice:edit）
 * 此前前端无入口，RED_FLUSH_PENDING 行无任何操作、RED_FLUSHED 不可筛且显「未知状态」。
 */
const source = readFileSync(new URL('./InvoiceListView.vue', import.meta.url), 'utf8');
const endpoints = readFileSync(new URL('../../api/endpoints.ts', import.meta.url), 'utf8');

describe('InvoiceListView · 红冲入口', () => {
  it('endpoints 定义 invoiceRedFlush 指向后端 red-flush', () => {
    expect(endpoints).toContain('invoiceRedFlush');
    expect(endpoints).toContain('/red-flush`');
  });

  it('待红冲行有确认红冲操作且权限门与后端一致', () => {
    expect(source).toContain("row.status === 'RED_FLUSH_PENDING'");
    expect(source).toContain("key: 'redFlush'");
    expect(source).toContain("label: '确认红冲完成'");
    expect(source).toContain("perm: 'ops:invoice:edit'");
  });

  it('确认文案明示税控未接入、只登记终态、不动资金', () => {
    expect(source).toContain('税控通道未接入');
    expect(source).toContain('不自动向税控发起红冲、不动资金');
    expect(source).toContain('AdminEndpoints.invoiceRedFlush(row.invoiceId)');
  });

  it('防双击：进行中禁用该行且单飞守卫', () => {
    expect(source).toContain('disabled: redFlushingId.value === row.invoiceId');
    expect(source).toContain('if (redFlushingId.value != null) return;');
  });

  it('已红冲/已撤回状态可筛选且有中文文案', () => {
    expect(source).toContain("{ value: 'RED_FLUSHED', label: '已红冲' }");
    expect(source).toContain("case 'RED_FLUSHED':");
    expect(source).toContain("{ value: 'WITHDRAWN', label: '已撤回' }");
  });
});
