/**
 * check-merchant-daily-report 的负向自测：真树必须绿，六种典型退化必须红。
 * 门禁本身不做负向验证就是「一直绿的空转」（本仓已踩过 R7/R13 两次）。
 */
import { readFileSync } from 'node:fs';
import {
  NOTIFIER_FILE,
  SCHEDULER_FILE,
  merchantDailyReportProblems,
  settlementCopyPlaceholders
} from './check-merchant-daily-report.mjs';

const TAG = '[check-merchant-daily-report.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const copy = settlementCopyPlaceholders();
const real = {
  notifier: readFileSync(NOTIFIER_FILE, 'utf8').replace(/\r\n/g, '\n'),
  scheduler: readFileSync(SCHEDULER_FILE, 'utf8').replace(/\r\n/g, '\n'),
  placeholders: copy.placeholders
};

assert(real.notifier.length > 2000, '真实 MerchantDailyReportNotifier.java 读取失败');
assert(real.scheduler.length > 5000, '真实 MerchantDailyIncomeNotifyScheduler.java 读取失败');
assert(
  copy.file.endsWith('V499__merchant_settlement_daily_report_copy.sql'),
  '日报文案必须选中 V499，不能被 V529 月结调整迁移的文件名误命中'
);
assert(real.placeholders.includes('orders'), 'V499 文案占位符解析失败（应含 {orders}）');
assert(merchantDailyReportProblems(real).length === 0, '真实仓面必须绿');
const crlf = {
  ...real,
  notifier: real.notifier.replace(/\n/g, '\r\n'),
  scheduler: real.scheduler.replace(/\n/g, '\r\n')
};
assert(merchantDailyReportProblems(crlf).length === 0, 'CRLF 工作树不得误报 sentToday 缺失');

function inject(patch, label, expectedFragment) {
  const mutated = { ...real, ...patch };
  const problems = merchantDailyReportProblems(mutated);
  assert(problems.length > 0, `${label}：应判红但判绿了`);
  if (expectedFragment) {
    assert(
      problems.some((p) => p.includes(expectedFragment)),
      `${label}：红的原因不对，实际=${JSON.stringify(problems)}`
    );
  }
}

// ① 复用待办模板（thing 键）发金额 —— 微信 400，静默失败
const tpl = real.notifier.replace(
  'reportProperties.resolveTemplateId()',
  'weChatMiniAppProperties.subscribeTemplateId()'
);
assert(tpl !== real.notifier, '注入①锚点 resolveTemplateId 找不到');
inject({ notifier: tpl }, '注入①复用待办模板', 'subscribeTemplateId');

// ② 目标端改成消费者 —— 商户 openid 用消费者 token 必 40003
const wrongTarget = real.notifier.replace(
  'user.getWxMerchantOpenId(), templateId, page, fields, MiniAppTarget.MERCHANT)',
  'user.getWxOpenId(), templateId, page, fields, MiniAppTarget.CONSUMER)'
);
assert(wrongTarget !== real.notifier, '注入②锚点 MiniAppTarget.MERCHANT 找不到');
inject({ notifier: wrongTarget }, '注入②错端发送', 'MiniAppTarget.MERCHANT');

const wrongOfficialTarget = real.notifier.replace(
  'MiniAppTarget.MERCHANT, reportProperties.resolvePage())',
  'MiniAppTarget.CONSUMER, reportProperties.resolvePage())'
);
assert(wrongOfficialTarget !== real.notifier, '注入②b锚点服务号 MiniAppTarget.MERCHANT 找不到');
inject({ notifier: wrongOfficialTarget }, '注入②b服务号错端', '服务号日报');

// ③ 幂等丢掉 channel —— 站内信那条日志会把微信日报挡掉
const noChannel = real.notifier.replace(
  '.in(NotificationLog::getChannel, List.of(CHANNEL, OFFICIAL_CHANNEL))\n',
  ''
);
assert(noChannel !== real.notifier, '注入③锚点 channel 条件找不到');
inject({ notifier: noChannel }, '注入③幂等缺 channel', 'channel');

// ③b 幂等丢掉 merchantId —— 同一操作员管理多个商户时会互相抑制
const noMerchantId = real.notifier.replace('.eq(NotificationLog::getMerchantId, merchantId)', '');
assert(noMerchantId !== real.notifier, '注入③b锚点 merchantId 条件找不到');
inject({ notifier: noMerchantId }, '注入③b幂等缺 merchantId', 'merchantId');

// ④ 关键词名写死 —— 换模板要改代码（且与后台不一致就 400）
// 2026-12-02 金额补单位后字段值改为 wechatAmount(resolveSalesKey(), …)，锚点同步适配
const hardKey = real.notifier.replace(
  'data.put(reportProperties.resolveSalesKey(),',
  'data.put("amount1",'
);
assert(hardKey !== real.notifier, '注入④锚点 resolveSalesKey 找不到');
inject({ notifier: hardKey }, '注入④关键词写死', 'amount1');

// ⑤ 文案占位符没传参 —— 商户看到字面量 {orders}
const noOrders = real.scheduler.replace('"orders", String.valueOf(report.orderCount()),', '');
assert(noOrders !== real.scheduler, '注入⑤锚点 orders 参数找不到');
inject({ scheduler: noOrders }, '注入⑤占位符闭环', 'orders');

// ⑥ 微信日报被塞回 00:20 的日结里 —— 会在凌晨弹窗，商户直接关提醒
const midnightPush = real.scheduler.replace(
  'chargeAndCheckAllMerchants(yesterday, salesByMerchant.keySet());',
  'dailyReportNotifier.send(null);\n        chargeAndCheckAllMerchants(yesterday, salesByMerchant.keySet());'
);
assert(midnightPush !== real.scheduler, '注入⑥锚点日结方法体找不到');
inject({ scheduler: midnightPush }, '注入⑥凌晨弹微信', '凌晨弹通知');

// ⑦ 注释里的历史写法不得误判（否则删注释会假红）
const commented = real.notifier.replace(
  'Map<String, String> data = new LinkedHashMap<>();',
  '// 历史写法（错的，勿恢复）：data.put("amount1", ...); weChatMiniAppProperties.subscribeTemplateId()\n' +
    '        Map<String, String> data = new LinkedHashMap<>();'
);
assert(commented !== real.notifier, '注入⑦锚点 buildFields 找不到');
assert(
  merchantDailyReportProblems({ ...real, notifier: commented }).length === 0,
  '注释里的旧代码被误判为红'
);

// ⑧ 站内信侧把「零成交有柜商户」的扩集合摘掉 —— 商户没成交就什么都收不到
const inAppNoMerge = real.scheduler.replace(
  'Map<String, DailySales> salesByMerchant = mergeDeviceMerchants(aggregateSales(splits));\n        if (salesByMerchant.isEmpty()) {\n            // 审计 T4',
  'Map<String, DailySales> salesByMerchant = aggregateSales(splits);\n        if (salesByMerchant.isEmpty()) {\n            // 审计 T4'
);
assert(inAppNoMerge !== real.scheduler, '注入⑧锚点（00:20 扩集合）找不到');
inject({ scheduler: inAppNoMerge }, '注入⑧站内信只发有成交的', '00:20 站内信');

// ⑨ 微信侧摘掉扩集合 —— 站内信有、微信没有，两条通道又对不上
const wechatNoMerge = real.scheduler.replace(
  'Map<String, DailySales> salesByMerchant = mergeDeviceMerchants(aggregateSales(splits));\n        if (salesByMerchant.isEmpty()) {\n            return MerchantDailyReportNotifier.DeliveryResult.EMPTY;',
  'Map<String, DailySales> salesByMerchant = aggregateSales(splits);\n        if (salesByMerchant.isEmpty()) {\n            return MerchantDailyReportNotifier.DeliveryResult.EMPTY;'
);
assert(wechatNoMerge !== real.scheduler, '注入⑨锚点（07:30 扩集合）找不到');
inject({ scheduler: wechatNoMerge }, '注入⑨微信只发有成交的', '07:30 微信');

// ⑩ 「有柜机的商户」不再按设备表枚举（改成凭空造集合）—— 覆盖范围就没有依据了
const noDeviceEnum = real.scheduler.replace(
  'for (DeviceInfo d : deviceRepository.selectList(Wrappers.<DeviceInfo>lambdaQuery())) {',
  'for (DeviceInfo d : java.util.List.<DeviceInfo>of()) {'
);
assert(noDeviceEnum !== real.scheduler, '注入⑩锚点 deviceRepository.selectList 找不到');
inject({ scheduler: noDeviceEnum }, '注入⑩覆盖范围无依据', '设备表枚举');

// ⑪ 扩集合空转（还在调 mergeDeviceMerchants，但不往里补零成交商户）—— 等于白扩
const emptyMerge = real.scheduler.replace(
  'merged.putIfAbsent(merchantId, new DailySales(0L, 0));',
  'merged.remove(merchantId);'
);
assert(emptyMerge !== real.scheduler, '注入⑪锚点 putIfAbsent 找不到');
inject({ scheduler: emptyMerge }, '注入⑪扩集合空转', '空转');

// ⑫ 服务号分支绕过业务开关 —— 关停日报后仍弹微信
const bypassSwitch = real.notifier.replace(
  'boolean officialReady = reportProperties.enabled()',
  'boolean officialReady = true'
);
assert(bypassSwitch !== real.notifier, '注入⑫锚点 reportProperties.enabled() 找不到');
inject({ notifier: bypassSwitch }, '注入⑫服务号绕过开关', '业务开关');

// ⑬ 失败不落日志 —— 运营看不到“没发”与“发送失败”的区别
const noFailureLog = real.notifier.replace(
  'saveLog(userId, report, channel, clientMsgId, "FAILED");',
  'failed++;'
);
assert(noFailureLog !== real.notifier, '注入⑬锚点 FAILED 日志找不到');
inject({ notifier: noFailureLog }, '注入⑬失败无日志', 'FAILED 日志');

// ⑭ 调度忽略失败人数 —— 渠道全失败也记 SUCCESS
// 第19轮起文件内有 3 处同形表达式（日结 PROCESS / 早报 REPORT_PROCESS / 补跑 REPORT_RETRY_PROCESS），
// 必须 replaceAll 才能覆盖到 notifyYesterdayReport 方法体内的那一处，单 replace 只改首处会漏检假红。
const fakeSuccess = real.scheduler.replaceAll('failed ? "FAILED" : "SUCCESS"', '"SUCCESS"');
assert(fakeSuccess !== real.scheduler, '注入⑭锚点 outcome.failed() 找不到');
inject({ scheduler: fakeSuccess }, '注入⑭失败假成功', 'FAILED/SUCCESS');

// ⑮ 幂等把 FAILED 也算已发 —— 首次失败后永久不能补发
const failedBlocksRetry = real.notifier.replace('.eq(NotificationLog::getStatus, "SENT")', '');
assert(failedBlocksRetry !== real.notifier, '注入⑮锚点 SENT 状态过滤找不到');
inject({ notifier: failedBlocksRetry }, '注入⑮失败挡重试', 'SENT');

// ⑯ 当日补跑入口被摘掉（WA-027 回退）—— 主跑失败当日无人补发
const noRetry = real.scheduler.replace(
  'MerchantDailyReportNotifier.DeliveryResult retryFailedWechatReports(LocalDate yesterday)',
  'void retryFailedWechatReportsRemoved(LocalDate yesterday)'
);
assert(noRetry !== real.scheduler, '注入⑯锚点 retryFailedWechatReports 找不到');
inject({ scheduler: noRetry }, '注入⑯删补跑入口', '补跑');

// ⑰ 当日补跑绕过 operatorsWithFailedReports 筛选 —— 全量重扫/重发
const retryNoFilter = real.scheduler.replace(
  'dailyReportNotifier.operatorsWithFailedReports(bizId)',
  'java.util.List.of(new MerchantDailyReportNotifier.OperatorReportTarget("M-1", 101L))'
);
assert(retryNoFilter !== real.scheduler, '注入⑰锚点 operatorsWithFailedReports 找不到');
inject({ scheduler: retryNoFilter }, '注入⑰补跑无筛选', '筛选');

// ⑱ 补跑退回「只靠 FAILED 行反查」—— 主跑没跑到 / 写日志本身失败时库里无痕迹，补跑报 0/0/0 假绿
const retryNoMissing = real.scheduler.replace(
  'dailyReportNotifier.operatorsMissingReports(bizId, salesByMerchant.keySet())',
  'java.util.List.<MerchantDailyReportNotifier.OperatorReportTarget>of()'
);
assert(retryNoMissing !== real.scheduler, '注入⑱锚点 operatorsMissingReports 找不到');
inject(
  { scheduler: retryNoMissing },
  '注入⑱补跑丢掉无 SENT 判据',
  '没有叠加 operatorsMissingReports'
);

// ⑲ client_msg_id 退回明文拼接 —— 12 位商户号 + 28 位 openid = 74 字符 > varchar(64)
const plainClientMsgId = real.notifier.replace(
  'String clientMsgId = buildClientMsgId(report.merchantId(), channel, openId, report.bizId());',
  'String clientMsgId = "merchant-daily-report:" + report.merchantId() + ":" + openId + ":" + report.bizId();'
);
assert(plainClientMsgId !== real.notifier, '注入⑲锚点 buildClientMsgId 找不到');
inject({ notifier: plainClientMsgId }, '注入⑲client_msg_id 明文拼接', 'varchar(64)');

console.log(`${TAG} OK：${checks} 项断言全过（真树绿 / CRLF 绿 / 双渠道注入红 / 注释不误判）`);
