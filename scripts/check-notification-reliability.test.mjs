#!/usr/bin/env node
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { FILES, notificationReliabilityProblems } from './check-notification-reliability.mjs';

const TAG = '[check-notification-reliability.test]';
let checks = 0;
const assert = (condition, message) => {
  checks++;
  if (!condition) throw new Error(`${TAG} 断言失败：${message}`);
};
const md5 = (value) => createHash('md5').update(value).digest('hex');
const real = Object.fromEntries(
  Object.entries(FILES).map(([key, file]) => [key, readFileSync(file, 'utf8')])
);

assert(notificationReliabilityProblems(real).length === 0, '真实仓面必须绿');
assert(
  FILES.migration.endsWith('V521__notification_inapp_semantic_idempotency.sql'),
  '语义幂等门禁必须指向顺延后的 V521'
);
assert(
  notificationReliabilityProblems({
    ...real,
    payment: real.payment.replace(/\r\n/g, '\n'),
    orderPayment: real.orderPayment.replace(/\r\n/g, '\n')
  }).length === 0,
  'CRLF 工作树不得误报'
);

function inject(patch, label, fragment) {
  const problems = notificationReliabilityProblems({ ...real, ...patch });
  assert(problems.length > 0, `${label}：应判红但判绿了`);
  assert(
    problems.some((p) => p.includes(fragment)),
    `${label}：红的原因不对：${problems.join(';')}`
  );
}

inject(
  {
    payment: real.payment.replace('opsAlertDispatcher.sendAfterCommit(', 'opsAlertDispatcher.send(')
  },
  '事务内告警直调复活',
  '事务内 opsAlertDispatcher.send'
);
inject(
  {
    notification: real.notification.replace(
      'logRepository.insertIgnore(logEntry);',
      'logRepository.save(logEntry);'
    )
  },
  '站内信语义去重消失',
  '站内信未使用稳定语义键'
);
// 🔴 注入必须定位到 dispatchRow 方法体内：isDispatchable(current.getStatus())
// 在 dispatchRow 之前还有多处（dispatchNow/requeue 等），裸 replace 只换首个
// 出现位置，锁内判据仍在 ⇒ 负向未咬住假绿（2026-12-30 实证）。
function patchInDispatchRow(from, to) {
  const start = real.outbox.indexOf('private boolean dispatchRow(');
  assert(start >= 0, 'dispatchRow 锚点缺失，夹具与源码脱钩');
  const head = real.outbox.slice(0, start);
  const tail = real.outbox.slice(start);
  assert(tail.includes(from), `dispatchRow 内注入锚点缺失：${from}`);
  return head + tail.replace(from, to);
}
inject(
  {
    outbox: patchInDispatchRow(
      'NotificationDispatchOutbox current = outboxRepository.findById(id);',
      'NotificationDispatchOutbox current = row;'
    )
  },
  'outbox 锁内不重读',
  '拿锁后未重读并以 isDispatchable 判终态'
);
inject(
  {
    outbox: patchInDispatchRow(
      '!isDispatchable(current.getStatus())',
      'current.getStatus() == null'
    )
  },
  'outbox 锁内不判终态（DEAD 可被重放）',
  '拿锁后未重读并以 isDispatchable 判终态'
);
inject(
  {
    outbox: patchInDispatchRow(
      '!isDispatchable(current.getStatus())',
      '"SENT".equals(current.getStatus())'
    )
  },
  'outbox 锁内只判 SENT（DEAD/CLOSED 可被重放）',
  '拿锁后未重读并以 isDispatchable 判终态'
);
inject(
  {
    outbox: real.outbox.replace(
      'return "PENDING".equals(status) || "FAILED".equals(status);',
      'return "PENDING".equals(status) || "FAILED".equals(status) || "DEAD".equals(status);'
    )
  },
  'isDispatchable 放行 DEAD 终态',
  'isDispatchable 放行终态 DEAD'
);
inject(
  {
    outbox: real.outbox.replace(
      'return "PENDING".equals(status) || "FAILED".equals(status);',
      'return "PENDING".equals(status) || "FAILED".equals(status) || "CLOSED".equals(status);'
    )
  },
  'isDispatchable 放行 CLOSED 终态（消息关闭后重放）',
  'isDispatchable 放行终态 CLOSED'
);
inject(
  {
    migration: real.migration.replace(
      'uk_notification_log_inapp_semantic',
      'idx_notification_log_inapp_semantic'
    )
  },
  '唯一索引退化成普通索引',
  '语义唯一索引缺失'
);
inject(
  {
    producer: real.producer.replace(
      'future.get(ackTimeout.toMillis(), TimeUnit.MILLISECONDS);',
      'future.whenComplete((result, error) -> {});'
    )
  },
  'Kafka 生产端丢弃 ACK',
  '未等待 Broker ACK'
);
inject(
  {
    listener: real.listener.replaceAll("'|DONE'", "'DONE_LEGACY'")
  },
  'Kafka 去重槽退回单态键',
  'PROCESSING/DONE 状态机'
);
// WA-003：DLT 收口三判据的负向对照
inject(
  {
    dltListener: real.dltListener.replace(
      '@KafkaListener(topics = KafkaTopics.NOTIFY_DISPATCH_REQUEST_DLT',
      '@KafkaListener(topics = KafkaTopics.NOTIFY_DISPATCH_REQUEST'
    )
  },
  'DLT 消费者从死信主题上消失',
  '死信无消费者'
);
inject(
  {
    dltListener: real.dltListener.replace(
      'outboxRepository.requeueFromDlt(',
      'outboxRepository.markSent('
    )
  },
  'DLT 收口退回只告警不回置',
  '未回置 outbox 行'
);
inject(
  {
    dltListener: real.dltListener.replace(
      'row = findByKeyWithBoundedRetry(',
      'row = outboxRepository.findByKey('
    )
  },
  'DLT 查行退回一次直读',
  '查行未做有界重试'
);
inject(
  {
    dltListener: real.dltListener.replaceAll(
      'opsAlertDispatcher.sendAfterCommit(',
      'opsAlertDispatcher.send('
    )
  },
  'DLT 收口丢运营告警',
  '缺运营告警'
);

for (const [key, before] of Object.entries(real)) {
  assert(md5(readFileSync(FILES[key], 'utf8')) === md5(before), `${FILES[key]} 真树字节被污染`);
}
console.log(`${TAG} OK：${checks} 项断言全过`);
