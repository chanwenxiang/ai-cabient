/**
 * 经营页税档表单纯函数（debt-tracker M6c）。
 * 禁止依赖 uni / merchantApi；保存/拉取编排在 pages/tax。
 */

export type TaxProfileForm = {
  companyName: string;
  taxNo: string;
  address: string;
  phone: string;
};

export function emptyTaxProfileForm(): TaxProfileForm {
  return { companyName: '', taxNo: '', address: '', phone: '' };
}

/** 将 API 税档投影到表单（缺字段 → 空串）。 */
export function mapTaxProfileToForm(p: {
  companyName?: string | null;
  taxNo?: string | null;
  address?: string | null;
  phone?: string | null;
}): TaxProfileForm {
  return {
    companyName: p.companyName || '',
    taxNo: p.taxNo || '',
    address: p.address || '',
    phone: p.phone || ''
  };
}

/** 税号字符集：兼容 15 位老税号、18 位统一社会信用代码与 20 位新版编码。 */
const TAX_NO_RE = /^[0-9A-Z]{15,20}$/;

/** 公司名与税号均必填，税号须为 15-20 位数字或大写字母；通过返回 null。 */
export function taxProfileFormError(form: TaxProfileForm): string | null {
  if (!form.companyName.trim() || !form.taxNo.trim()) {
    return '请填写公司名与税号';
  }
  if (!TAX_NO_RE.test(form.taxNo.trim())) {
    return '税号应为 15-20 位数字或大写字母';
  }
  return null;
}

export function buildSaveTaxProfileBody(
  merchantId: string,
  form: TaxProfileForm
): {
  merchantId: string;
  companyName: string;
  taxNo: string;
  address?: string;
  phone?: string;
} {
  // M-7：空串也显式发送（不再转 undefined），让服务端能真正清空地址/电话。
  return {
    merchantId,
    companyName: form.companyName.trim(),
    taxNo: form.taxNo.trim(),
    address: form.address.trim(),
    phone: form.phone.trim()
  };
}

/**
 * 保存门闩：档案未成功加载（loadFailed / 加载的商户与当前商户不一致）时禁止保存，
 * 否则空表单会覆盖服务端已有税档；加载/保存中同样禁止。
 */
export function canSaveTaxProfile(input: {
  merchantId: string;
  loadedMerchantId: string;
  loading: boolean;
  saving: boolean;
  loadFailed: boolean;
}): boolean {
  return Boolean(
    input.merchantId &&
      input.loadedMerchantId === input.merchantId &&
      !input.loading &&
      !input.saving &&
      !input.loadFailed
  );
}
