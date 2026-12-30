#!/usr/bin/env node
/** 通知可靠性：事务边界、语义幂等与渠道重试不得退化。 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JAVA = join(ROOT, 'services/trade-service/src/main/java/com/aicabinet/trade');
export const FILES = {
  dispatcher: join(JAVA, 'service/OpsAlertDispatcher.java'),
  payment: join(JAVA, 'service/PaymentService.java'),
  orderPayment: join(JAVA, 'service/OrderPaymentService.java'),
  notification: join(JAVA, 'service/NotificationService.java'),
  outbox: join(JAVA, 'service/NotificationDispatchOutboxService.java'),
  producer: join(JAVA, 'messaging/NotificationDispatchProducer.java'),
  listener: join(JAVA, 'messaging/NotificationDispatchListener.java'),
  dltListener: join(JAVA, 'messaging/NotificationDispatchDltListener.java'),
  migration: join(
    ROOT,
    'services/trade-service/src/main/resources/db/migration/V521__notification_inapp_semantic_idempotency.sql'
  )
};

export function maskComments(source) {
  return source
    .replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '))
    .replace(/^(\s*)\/\/[^\n]*$/gm, (m, lead) => lead + ' '.repeat(m.length - lead.length));
}

function methodBody(source, signature) {
  const start = source.indexOf(signature);
  if (start < 0) return null;
  const rel = source.slice(start + 1).search(/\n {4}(?=[^\s}])/);
  return source.slice(start, rel < 0 ? source.length : start + 1 + rel);
}

export function notificationReliabilityProblems(src) {
  const dispatcher = maskComments(src.dispatcher.replace(/\r\n/g, '\n'));
  const payment = maskComments(src.payment.replace(/\r\n/g, '\n'));
  const orderPayment = maskComments(src.orderPayment.replace(/\r\n/g, '\n'));
  const notification = maskComments(src.notification.replace(/\r\n/g, '\n'));
  const outbox = maskComments(src.outbox.replace(/\r\n/g, '\n'));
  const producer = maskComments(src.producer.replace(/\r\n/g, '\n'));
  const listener = maskComments(src.listener.replace(/\r\n/g, '\n'));
  const dltListener = maskComments(src.dltListener.replace(/\r\n/g, '\n'));
  const migration = maskComments(src.migration.replace(/\r\n/g, '\n'));
  const problems = [];

  const alertBody = methodBody(
    dispatcher,
    'public void sendAfterCommit(String type, String title, String message,\n                                Map<String, Object> extra, String... extraUrls)'
  );
  if (alertBody === null) {
    problems.push('OpsAlertDispatcher 缺 sendAfterCommit：业务事务仍可能同步外呼');
  } else if (
    !alertBody.includes('registerSynchronization') ||
    !alertBody.includes('afterCommit()')
  ) {
    problems.push('sendAfterCommit 未注册 afterCommit：回滚前会误发告警');
  } else if (!/catch\s*\(RuntimeException/.test(alertBody)) {
    problems.push('sendAfterCommit 回调异常未隔离：已提交业务可能被报成失败');
  }

  for (const [name, source] of [
    ['PaymentService', payment],
    ['OrderPaymentService', orderPayment]
  ]) {
    if (/opsAlertDispatcher\s*\.\s*send\s*\(/.test(source)) {
      problems.push(`${name} 仍有事务内 opsAlertDispatcher.send 直调`);
    }
  }

  if (
    !notification.includes('"inapp:" + clientMsgId') ||
    !notification.includes('logRepository.insertIgnore')
  ) {
    problems.push('站内信未使用稳定语义键 + INSERT ON CONFLICT：重放会重复落库');
  }
  if (!outbox.includes('message.bizId() == null || message.bizId().isBlank()')) {
    problems.push('outbox 幂等键未按业务事件收敛：文案变化会生成新键');
  }
  const dispatchBody = methodBody(outbox, 'private boolean dispatchRow(');
  if (dispatchBody === null) {
    problems.push('outbox dispatchRow 方法缺失，锁内重读判据无法验证');
  } else if (
    !dispatchBody.includes('outboxRepository.findById(id)') ||
    !dispatchBody.includes('isDispatchable(current.getStatus())')
  ) {
    // 2026-12-30 收紧：旧判据接受 SENT-only 备选（只挡 SENT、放过 DEAD/CLOSED
    // 重放——消息关闭停 outbox 后 CLOSED 行会被重新投递）。锁内必须走
    // isDispatchable 全终态吸收判据，不接受只判单个终态的写法。
    problems.push('outbox 拿锁后未重读并以 isDispatchable 判终态：SENT/DEAD/CLOSED 可能被重放双发');
  }
  // isDispatchable 定义本身：仅 PENDING/FAILED 可投递，终态一律吸收。
  // 定义里混入任一终态 = 该终态可被重放（锁内判据再对也白搭）。
  const dispatchableBody = methodBody(outbox, 'boolean isDispatchable(');
  if (dispatchableBody === null) {
    problems.push('outbox isDispatchable 定义缺失，终态吸收判据无法验证');
  } else {
    if (!dispatchableBody.includes('"PENDING"') || !dispatchableBody.includes('"FAILED"')) {
      problems.push('isDispatchable 未同时放行 PENDING/FAILED：待投递行会被误吸收');
    }
    for (const terminal of ['SENT', 'DEAD', 'CLOSED']) {
      if (dispatchableBody.includes(`"${terminal}"`)) {
        problems.push(`isDispatchable 放行终态 ${terminal}：终态行可被重放`);
      }
    }
  }
  if (
    !migration.includes('uk_notification_log_inapp_semantic') ||
    !migration.includes("client_msg_id LIKE 'inapp:%'")
  ) {
    problems.push('V521 站内信语义唯一索引缺失');
  }
  if (!producer.includes('future.get(ackTimeout.toMillis()')) {
    problems.push('Kafka 生产端未等待 Broker ACK：异步失败仍可能假成功');
  }
  if (
    !listener.includes("'|PROCESSING'") ||
    !listener.includes("'|DONE'") ||
    !listener.includes("ARGV[1] .. '|PROCESSING'") ||
    !listener.includes('return 2')
  ) {
    problems.push('Kafka 去重槽缺 owner PROCESSING/DONE 状态机：崩溃或释放失败会永久抑制重投');
  }
  // WA-003：DLT 必须有消费者收口（此前死信无人订阅 ⇒ markSent 后渠道级失败通知永久丢失）。
  // 判据钉三件事：@KafkaListener 挂在 DLT 主题、失败行回置 outbox、每条死信发运营告警。
  if (
    !dltListener.includes('@KafkaListener') ||
    !dltListener.includes('KafkaTopics.NOTIFY_DISPATCH_REQUEST_DLT')
  ) {
    problems.push('通知分发死信无消费者（WA-003 回退）：DLT 主题没有任何 @KafkaListener 收口');
  }
  if (!dltListener.includes('requeueFromDlt(')) {
    problems.push('DLT 收口未回置 outbox 行：markSent 后渠道级失败的通知依然永久丢失');
  }
  if (
    !dltListener.includes('row = findByKeyWithBoundedRetry(') ||
    !dltListener.includes('NOTIFICATION_DISPATCH_DLT_LOOKUP_FAIL')
  ) {
    problems.push('DLT 查行未做有界重试与独立告警：一次 DB 抖动就会丢掉回置机会');
  }
  if (!dltListener.includes('sendAfterCommit(')) {
    problems.push('DLT 收口缺运营告警：死信只能靠翻日志发现');
  }
  return problems;
}

export function run() {
  const source = Object.fromEntries(
    Object.entries(FILES).map(([key, file]) => [key, readFileSync(file, 'utf8')])
  );
  const problems = notificationReliabilityProblems(source);
  if (problems.length) {
    console.error('[check-notification-reliability] FAIL:\n' + problems.join('\n'));
    process.exit(1);
  }
  console.log(
    '[check-notification-reliability] OK：告警提交后发、站内信语义幂等、outbox 锁内重读、Kafka ACK 与去重状态机均在位'
  );
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  run();
}
