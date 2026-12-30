/**
 * 运营工作台「今日需处理」顶部带的分类清单。
 *
 * 不变量：顶部总数 = 顶部全部分类 chip 之和。旧实现只取优先级前四类
 * （`.slice(0, 4)`），总数 30 时 chip 只列 23（分账 9 + 争议 1 + 异常 10
 * + 投放柜离线 3），其余 7 条所属分类在顶部无处可查，看起来像总数算错。
 * 因此这里按分类动态全量渲染（仅滤掉 0 待办），不写死条数上限；
 * 新增分类只要进 quickLinks 就会自动出现在顶部带，未登记优先级的排最后。
 */
export interface TodayBandLink {
  label: string;
  count: number;
  /** 数据源失败/域受限未统计：count 为占位 0，分区显「未统计」，顶部带不计入合计 */
  unknown?: boolean;
  path: string;
  query?: Record<string, string | undefined>;
}

/** 今日需处理优先级：先资金与争议（动钱/客诉），再异常与设备，最后库存与补货 */
export const TODAY_BAND_PRIORITY_ORDER = [
  '对账差异',
  '分账异常',
  '审批待办',
  '待审提现',
  '线长待审提现',
  '待审余额退款',
  '待审争议',
  '待回复反馈',
  '进件待办',
  '超时待支付',
  '待开票',
  '待红冲发票',
  '设备租金逾期',
  '场地租金逾期',
  '月结草稿',
  '异常中心',
  '异常会话',
  '商户维修申请',
  // 与 DashboardView chip 标签同源：离线只算投放柜，勿写「离线设备」
  // （标签对不上会落到未登记优先级排最后）
  '投放柜离线',
  '停售货柜',
  '未上柜超时',
  '缺货柜/SKU',
  '临期批次',
  '待下架任务',
  'SKU诊断待评审',
  '补货任务'
];

function priorityRank(label: string): number {
  const idx = TODAY_BAND_PRIORITY_ORDER.indexOf(label);
  // 未登记的新分类排在已登记分类之后（indexOf 为 -1 时不能排到最前）
  return idx === -1 ? TODAY_BAND_PRIORITY_ORDER.length : idx;
}

/**
 * 组装顶部带 chip：全部 count > 0 的分类（进件待办由调用方按权限决定是否传入），
 * 按处置优先级排序；同级（含未登记分类之间）保持传入顺序。
 */
export function buildTodayBandLinks(
  links: TodayBandLink[],
  onboardLink: TodayBandLink | null
): TodayBandLink[] {
  const all = onboardLink ? [...links, onboardLink] : [...links];
  return all
    .filter((item) => item.count > 0)
    .sort((a, b) => priorityRank(a.label) - priorityRank(b.label));
}

/** 顶部总数与 chip 同源求和，保证「总数 = chip 合计」恒成立。 */
export function sumTodayBandLinks(links: TodayBandLink[]): number {
  return links.reduce((sum, item) => sum + item.count, 0);
}
