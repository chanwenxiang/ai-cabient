/**
 * 进件工作台空态口径（可单测）。
 * 加载失败由 CrudTable 显示「加载失败」+重试，不走本模块；
 * 真空须分深链定位 / 筛选无结果 / 全量无记录，并明示数据范围过滤的可能，
 * 否则「共 0 条」会被误读为全平台无进件或新建入口不存在。
 */
export interface OnboardingEmptyInput {
  /** 深链定位单条（onboardingId） */
  highlight: boolean;
  /** 商户编号 / 渠道 / 状态任一筛选生效 */
  hasFilters: boolean;
  /** 是否有新建进件权限（ops:merchant:onboard:edit） */
  canEdit: boolean;
}

export function onboardingEmptyText(input: OnboardingEmptyInput): string {
  if (input.highlight) return '未找到该进件记录';
  return input.hasFilters ? '当前筛选下暂无进件记录' : '暂无进件记录';
}

export function onboardingEmptyHint(input: OnboardingEmptyInput): string {
  if (input.highlight) {
    return '该进件可能不存在、不在您的数据范围内或已被删除；可查看全部进件确认。';
  }
  if (input.hasFilters) {
    return '列表仅显示您数据范围内的商户进件；可调整商户编号、渠道或状态，或清空筛选查看全部。';
  }
  const create = input.canEdit
    ? '点「新建进件」登记（商户须先在「商户与分账」创建）'
    : '新建进件需进件编辑权限，如需登记请联系有权限的运营';
  return `当前数据范围内还没有进件登记。${create}；本页仅登记外部商户号与状态，不调用微信/支付宝真实进件，审批通过不代表渠道已开通。`;
}
