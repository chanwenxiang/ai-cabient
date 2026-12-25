#!/usr/bin/env node
/**
 * S13 diff 级并发声明门禁（check-concurrency-declaration）的正负夹具。
 * 直测 judge() 纯判定：写方法无策略=红 / 三策略（条件UPDATE/乐观锁/显式锁）或锚点=绿 /
 * 非写方法不检查。
 */
import { isMethodSignature, judge, parseDiffHunks } from './check-concurrency-declaration.mjs';

let pass = 0;
let fail = 0;
function check(name, cond, detail = '') {
  if (cond) {
    pass += 1;
    console.log(`  ✓ ${name}`);
  } else {
    fail += 1;
    console.error(`  ✗ ${name}${detail ? ' —— ' + detail : ''}`);
  }
}

// 写方法模板：含领域词 + 写操作
const WRITE_METHOD = `    public void updateStock(String deviceId) {
        inventoryMapper.save(lot);
    }`;

// 1) 写方法无策略 → 红
{
  const files = [
    {
      file: 'X.java',
      content: `class X {\n${WRITE_METHOD}\n}`,
      changedRanges: [{ start: 2, end: 4 }]
    }
  ];
  const r = judge(files);
  check('写方法无策略=红', r.problems.length === 1, r.problems.join('|'));
}

// 2) 写方法有 CONCURRENCY 锚点 → 绿
{
  const content = `class X {\n    public void updateStock(String deviceId) {\n        // CONCURRENCY: 条件UPDATE\n        inventoryMapper.save(lot);\n    }\n}`;
  const r = judge([{ file: 'X.java', content, changedRanges: [{ start: 2, end: 5 }] }]);
  check('CONCURRENCY 锚点=绿', r.problems.length === 0, r.problems.join('|'));
}

// 3) 写方法有原子方法（条件 UPDATE 策略）→ 绿
{
  const content = `class X {\n    public void updateStock(String deviceId) {\n        lotRepository.deductQuantityAtomic(lotId, 1);\n    }\n}`;
  const r = judge([{ file: 'X.java', content, changedRanges: [{ start: 2, end: 4 }] }]);
  check('原子方法（条件UPDATE）=绿', r.problems.length === 0, r.problems.join('|'));
}

// 4) 写方法有显式锁 → 绿
{
  const content = `class X {\n    public void updateStock(String deviceId) {\n        if (!distributedLockService.tryLock(lockKey, 60, 5)) return;\n        inventoryMapper.save(lot);\n    }\n}`;
  const r = judge([{ file: 'X.java', content, changedRanges: [{ start: 2, end: 5 }] }]);
  check('显式锁=绿', r.problems.length === 0, r.problems.join('|'));
}

// 4b) 写方法用 with*Lock 同族包装（withDeviceLotLock 等）→ 绿（2026-12-25 补：原判据漏识）
{
  const content = `class X {\n    public void updateStock(String deviceId) {\n        inventoryLotService.withDeviceLotLock(deviceId, () -> {\n            inventoryMapper.save(lot);\n            return null;\n        });\n    }\n}`;
  const r = judge([{ file: 'X.java', content, changedRanges: [{ start: 2, end: 7 }] }]);
  check('withDeviceLotLock 显式锁=绿', r.problems.length === 0, r.problems.join('|'));
}

// 4c) 负向：withdrawLock( 这类小写续接不得被当锁证据（防正则放宽成误伤）
{
  const content = `class X {\n    public void updateStock(String deviceId) {\n        withdrawLock(1L);\n        inventoryMapper.save(lot);\n    }\n}`;
  const r = judge([{ file: 'X.java', content, changedRanges: [{ start: 2, end: 5 }] }]);
  check('withdrawLock 不算显式锁=红', r.problems.length === 1, r.problems.join('|'));
}

// 5) 写方法有乐观锁 version → 绿
{
  const content = `class X {\n    public void updateStock(String deviceId) {\n        int version = entity.getVersion() + 1;\n        entity.setVersion(version);\n        int rows = inventoryMapper.updateById(entity);\n    }\n}`;
  const r = judge([{ file: 'X.java', content, changedRanges: [{ start: 2, end: 4 }] }]);
  check('乐观锁 version（代码证据）=绿', r.problems.length === 0, r.problems.join('|'));
}

// 6) 非写方法（无领域词）→ 不检查，绿
{
  const content = `class X {\n    public void renderPage(String deviceId) {\n        view.render(deviceId);\n    }\n}`;
  const r = judge([{ file: 'X.java', content, changedRanges: [{ start: 2, end: 4 }] }]);
  check('非写方法不检查=绿', r.problems.length === 0 && r.checked === 0, r.problems.join('|'));
}

// 7) 无变更范围 → 绿
{
  const r = judge([{ file: 'X.java', content: 'class X {}', changedRanges: [] }]);
  check('无变更范围=绿', r.problems.length === 0, r.problems.join('|'));
}

// 8) parseDiffHunks 解析 @@ 行
{
  const ranges = parseDiffHunks('@@ -1,3 +5,7 @@\n context\n-old\n+new\n');
  check(
    'parseDiffHunks 正确',
    ranges.length === 1 && ranges[0].start === 5 && ranges[0].end === 11,
    JSON.stringify(ranges)
  );
}

// 9) 方法声明判据：链式调用/赋值 lambda 不得冒充方法起点
//    （2026-11-15 实测：只读取数方法被报成「写方法 orElseGet」，根因就是旧近似谓词把
//     `DeviceSkuInventory inv = existing.orElseGet(() -> {` 当成签名行）
{
  check(
    '赋值+lambda 行不是方法声明',
    isMethodSignature('        DeviceSkuInventory inv = existing.orElseGet(() -> {') === false
  );
  check(
    '链式续行不是方法声明',
    isMethodSignature('                .map(inv -> toDto(inv))') === false
  );
  check('裸调用不是方法声明', isMethodSignature('        save(entity)') === false);
  check(
    '真声明（泛型参数+集合形参）=方法声明',
    isMethodSignature(
      '    public List<DeviceInventoryDto> listInventory(java.util.Collection<String> deviceIds, boolean low) {'
    ) === true
  );
  check(
    '真声明（private static 泛型）=方法声明',
    isMethodSignature('    private static <T> T cast(Object o) {') === true
  );
}

// 10) 方法前导归属：hunk 落在 javadoc/注解上时，不能算到「上一个方法」头上
//     （旧实现只找「签名行 ≤ 变更行」，给只读方法加 javadoc 会把变更算进上面的写方法）
{
  const content = [
    'class X {',
    '    public void updateStock(String deviceId) {',
    '        inventoryMapper.save(lot);',
    '    }',
    '',
    '    /** 只读：不碰任何写 */',
    '    public void renderInventory(String deviceId) {',
    '        view.render(deviceId);',
    '    }',
    '}'
  ].join('\n');
  // 变更行 = javadoc 那一行（6）与签名行（7）
  const r = judge([{ file: 'X.java', content, changedRanges: [{ start: 6, end: 7 }] }]);
  check(
    'javadoc 前导归给下面的方法（不误判成上面的写方法）',
    r.problems.length === 0 && r.checked === 0,
    r.problems.join('|')
  );
}

// 11) 多行签名（参数换行）：hunk 落在体内时必须归属到**它自己**，不能算到上一个方法头上
//     （2026-11-23 实测形态：改 `finalizePayout(long requestId,\n PayoutResult result)`，
//      报成「写方法 markPaying 无并发策略」——真凶没被点名，有证据的方法反而背锅）
{
  const head = [
    'class X {',
    '    public void settle(long id) {',
    '        // CONCURRENCY: 显式锁 lockKey=wallet',
    '        walletMapper.updateById(row);',
    '    }',
    '',
    '    public void payout(long requestId,'
  ];
  const tailBad = [
    '                      Result result) {',
    '        walletMapper.updateById(row);',
    '    }',
    '}'
  ];
  const bad = judge([
    {
      file: 'X.java',
      content: [...head, ...tailBad].join('\n'),
      changedRanges: [{ start: 9, end: 9 }]
    }
  ]);
  check(
    '多行签名方法被正确归属（不误报成上一个方法）',
    bad.problems.length === 1 &&
      bad.problems[0].includes('payout') &&
      !bad.problems[0].includes('settle'),
    bad.problems.join('|')
  );
  const tailGood = [
    '                      Result result) {',
    '        // CONCURRENCY: 条件 UPDATE',
    '        walletMapper.updateById(row);',
    '    }',
    '}'
  ];
  const good = judge([
    {
      file: 'X.java',
      content: [...head, ...tailGood].join('\n'),
      changedRanges: [{ start: 9, end: 9 }]
    }
  ]);
  check('多行签名方法带锚点=绿', good.problems.length === 0, good.problems.join('|'));
}

// 12) 2026-12-10：LOCK_RE 白名单改模式匹配后的回归 + 防误匹配
//     （旧硬编码白名单只认 runWithLock/runWithDeviceLotLock，漏掉 25+ 个同族包装与
//      findByIdForUpdate 悲观锁原语，WarehouseTransferService#doReceive 双层锁被误判）
{
  // 正例：runWithXxxLock 同族包装（任意变体）——锁与写操作须同处被触碰的方法体内
  const withTransferLock = `class X {\n    public void updateStock(String deviceId) {\n        return runWithTransferLock(transferId, () -> {\n            inventoryMapper.save(lot);\n        });\n    }\n}`;
  const r1 = judge([
    { file: 'X.java', content: withTransferLock, changedRanges: [{ start: 2, end: 5 }] }
  ]);
  check('runWithXxxLock 同族包装=绿', r1.problems.length === 0, r1.problems.join('|'));

  // 正例：SELECT ... FOR UPDATE 悲观锁原语
  const withForUpdate = `class X {\n    public void updateStock(String deviceId) {\n        WarehouseTransferOrder order = requireOrderForUpdate(transferId);\n        inventoryMapper.save(lot);\n    }\n}`;
  const r2 = judge([
    { file: 'X.java', content: withForUpdate, changedRanges: [{ start: 2, end: 5 }] }
  ]);
  check('ForUpdate 悲观锁原语=绿', r2.problems.length === 0, r2.problems.join('|'));

  // 负例：非 runWith 前缀的 Lock 词不得算锁证据（防放宽后误放真问题）
  const fakeLock = `class X {\n    public void updateStock(String deviceId) {\n        LockInfo info = getLockStatus(deviceId);\n        inventoryMapper.save(lot);\n    }\n}`;
  const r3 = judge([{ file: 'X.java', content: fakeLock, changedRanges: [{ start: 2, end: 5 }] }]);
  check('非 runWith 前缀的 Lock 词不算锁=红', r3.problems.length === 1, r3.problems.join('|'));

  // 负例：只 unlock 不算加锁（避开旧白名单 `distributedLock` 的固有误匹配，专注测 unlock）
  const onlyUnlock = `class X {\n    public void updateStock(String deviceId) {\n        inventoryMapper.save(lot);\n        lockService.unlock(key);\n    }\n}`;
  const r4 = judge([
    { file: 'X.java', content: onlyUnlock, changedRanges: [{ start: 2, end: 5 }] }
  ]);
  check('只 unlock 不算加锁=红', r4.problems.length === 1, r4.problems.join('|'));
}

// 13) 2026-12-12：裸 ForUpdate / 注释里的锁词不得算证据（LOCK_RE 收紧为调用形态 + 剥注释）
{
  // 负例：注释里提了一句 ForUpdate，方法体没有任何锁
  const commentOnly = `class X {\n    public void updateStock(String deviceId) {\n        // 之前用 findByIdForUpdate，这次改成普通查询\n        inventoryMapper.save(lot);\n    }\n}`;
  const r1 = judge([
    { file: 'X.java', content: commentOnly, changedRanges: [{ start: 2, end: 5 }] }
  ]);
  check('注释里的 ForUpdate 不算锁证据=红', r1.problems.length === 1, r1.problems.join('|'));

  // 负例：同名字段 setter（不是锁调用）
  const fieldLike = `class X {\n    public void updateStock(String deviceId) {\n        row.setForUpdateTime(Instant.now());\n        inventoryMapper.save(lot);\n    }\n}`;
  const r2 = judge([{ file: 'X.java', content: fieldLike, changedRanges: [{ start: 2, end: 5 }] }]);
  check('同名字段 setForUpdateTime 不算锁证据=红', r2.problems.length === 1, r2.problems.join('|'));

  // 正例：方法体内 SQL 字符串的 FOR UPDATE 仍算证据（字符串字面量不剥）
  const sqlLock = `class X {\n    public void updateStock(String deviceId) {\n        jdbc.queryForObject("SELECT * FROM warehouse_lot WHERE lot_id = ? FOR UPDATE", mapper, id);\n        inventoryMapper.save(lot);\n    }\n}`;
  const r3 = judge([{ file: 'X.java', content: sqlLock, changedRanges: [{ start: 2, end: 5 }] }]);
  check(
    '方法体内 SQL 的 FOR UPDATE 仍算锁证据=绿',
    r3.problems.length === 0,
    r3.problems.join('|')
  );

  // 负例：只有注释声明策略（version = version + 1）不算证据——声明必须走 CONCURRENCY 锚点
  const commentVersion = `class X {\n    public void updateStock(String deviceId) {\n        int rows = inventoryMapper.updateById(entity); // version = version + 1\n    }\n}`;
  const r4 = judge([
    { file: 'X.java', content: commentVersion, changedRanges: [{ start: 2, end: 4 }] }
  ]);
  check(
    '注释里的 version 声明不算证据=红（须走 CONCURRENCY 锚点）',
    r4.problems.length === 1,
    r4.problems.join('|')
  );
}

console.log(`\n[check-concurrency-declaration.test] ${pass} 通过 / ${fail} 失败`);
if (fail > 0) process.exit(1);
