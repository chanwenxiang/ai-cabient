import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 手机验证流水脱敏回归钉：列表/CSV 不得明文，编辑不得把掩码预填后回传覆盖原值。
 * 后端 DTO 已回掩码（CompetitiveGapService.toPhoneVerifyDto），前端再过 phone-mask 兜底。
 */
const source = readFileSync(new URL('./PhoneVerifyView.vue', import.meta.url), 'utf8');

describe('PhoneVerifyView · 手机号脱敏', () => {
  it('表格与 CSV 均经 maskPhoneDisplay，不直出 row.phone', () => {
    expect(source).toContain('maskPhoneDisplay(row.phone)');
    expect(source).not.toContain("row.phone || ''");
  });

  it('编辑不预填手机号，留空回传掩码作未改号标记', () => {
    expect(source).toContain('editingMaskedPhone.value = maskPhoneDisplay(row.phone)');
    expect(source).toContain('phone: typedPhone || editingMaskedPhone.value');
    expect(source).not.toContain('form.phone = row.phone');
  });

  it('手填掩码被前端拒绝', () => {
    expect(source).toContain("typedPhone.includes('*')");
  });
});
