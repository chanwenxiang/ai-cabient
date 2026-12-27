#!/usr/bin/env node
/**
 * P0 不变量门禁（2026-12-04）：把报告里三条 P0 的修法钉成机制，防止后续回退。
 *
 * 每条规则都对应一次真实事故面：
 *   1. **运营登录口守卫**（P0-1）：`AuthService.loginByPassword` 不得给运营账号签发会话。
 *      运营判据是 userId >= OPERATOR_USER_ID_START，与 realm 无关；一旦漏了守卫，
 *      运营账号可绕开 `adminLogin` 的 TOTP 挑战拿到全权会话（2FA 形同虚设）。
 *   2. **资金表写守卫**（P0-2）：`AdminDataManageService.updateRow / insertRow` 必须调
 *      `requireWritable`，且该守卫必须走 `isWriteProtectedTable`（不是只有删除语义的
 *      `isFundsLedgerTable`），且写保护清单必须含 `wallet_account`。此前只有删除路径消费
 *      `isFundsLedgerTable`，写路径零守卫 ⇒ 可直接改余额主表，而巡检读同一批表、改完照样报绿。
 *   3. **钱包流水外键**（P0-4）：必须有迁移声明 `fk_wallet_ledger_account`，且必须是
 *      **复合外键 `(domain, owner_id)`** + `ON DELETE RESTRICT`。`wallet_account` 的主键是
 *      复合键（V388），单列外键根本建不出来——这是 P0-4 修法里最容易错的一点，必须钉住。
 *
 * **判据纪律（教训 #84①）**：扫源码前先 `maskJava()` / `maskSql()` 把注释与字符串字面量
 * 换成等长空格（保行号与括号结构）。不 mask 的后果已实测：把守卫注释掉，门禁仍然报绿。
 *
 *   node scripts/check-p0-invariants.mjs
 *   node scripts/check-p0-invariants.mjs --self-test   # 反例必须被抓到，否则门禁是假绿
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-p0-invariants]';

const AUTH = 'services/trade-service/src/main/java/com/aicabinet/trade/service/AuthService.java';
const DATA_MANAGE =
  'services/trade-service/src/main/java/com/aicabinet/trade/service/AdminDataManageService.java';
const MIGRATION_DIR = 'services/trade-service/src/main/resources/db/migration';
const FK_NAME = 'fk_wallet_ledger_account';

/**
 * 写保护清单里「不挡就等于 P0-2 没修」的关键表。
 *
 * <p>来源：报告 §17.3「交给修正方的验收条件」明确点名这些表必须不可经通用通道写。
 * 判据不钉「清单里有哪些表」的全部，而是钉住这几张 —— 清单可以按业务签字增减，
 * 但这几张一旦被移出就等于 P0-2 回退。</p>
 */
const MUST_BE_WRITE_PROTECTED = [
  'wallet_account',
  'platform_fund_account',
  'platform_fund_flow',
  'refund_flow',
  'finance_margin_daily_lock',
  'order_split_return_leg',
  'merchant_withdraw_request',
  'line_withdraw_request'
];

/** cabinet_order 上「不挡就等于下游口径全被改」的金额列。 */
const MUST_BE_WRITE_PROTECTED_COLUMNS = [
  'total_amount_cents',
  'paid_amount_cents',
  'refunded_cents'
];

/**
 * 只掩掉 Java 注释（保留字符串字面量）。
 *
 * <p>用于「查清单里的表名字面量」这类判据——{@link maskJava} 会把字符串也换成空格，
 * 那样 `"wallet_account"` 就查不到了。两者按判据类型分开用：
 * 找**调用/方法体**用 maskJava（防字面量假绿），找**字面量内容**用本函数（防注释假绿）。
 */
export function maskJavaComments(src) {
  const out = src.replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '));
  return out
    .split('\n')
    .map((line) => {
      const idx = line.indexOf('//');
      if (idx < 0) return line;
      const before = line.slice(0, idx);
      // 排除 URL 与「字符串还没闭合」的行，避免把字面量里的 // 当注释
      if (/https?:$/.test(before) || /["'][^"']*$/.test(before)) return line;
      return before + ' '.repeat(line.length - before.length);
    })
    .join('\n');
}

/**
 * 掩掉 Java 注释与字符串字面量，替换成等长空格（保行号、保括号结构）。
 * 不 mask 的话，`// requireWritable(table);` 这种注释会让判据假绿（已实测）。
 */
export function maskJava(src) {
  // 双引号字符串字面量：避免 "requireWritable(" 这类文本让判据假绿
  return maskJavaComments(src).replace(/"(?:\\.|[^"\\\n])*"/g, (m) => m.replace(/[^\n]/g, ' '));
}

/** 掩掉 SQL 注释（双横线行注释与块注释），同样等长空格。 */
export function maskSql(src) {
  let out = src.replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '));
  return out
    .split('\n')
    .map((line) => {
      const idx = line.indexOf('--');
      if (idx < 0) return line;
      const before = line.slice(0, idx);
      return before + ' '.repeat(line.length - before.length);
    })
    .join('\n');
}

/**
 * 抽出某个方法体：从签名后的第一个 `{` 做花括号配对，到配平为止。
 *
 * 早期版本用 `src.indexOf('\\n    }')` 找「4 空格缩进的 }」当方法结尾——依赖缩进，
 * 一旦方法末尾的 `}` 顶格就退化成「截到文件尾」，于是 `updateRow` 会被 `insertRow`
 * 的守卫掩护（判据假绿）。改为括号配平后与缩进无关；配不平则返回 null 让门禁报红，
 * 而不是悄悄放行。
 */
export function methodBody(src, signature) {
  const idx = src.indexOf(signature);
  if (idx < 0) return null;
  const open = src.indexOf('{', idx + signature.length);
  if (open < 0) return null;
  let depth = 0;
  for (let j = open; j < src.length; j++) {
    const c = src[j];
    if (c === '{') depth += 1;
    else if (c === '}') {
      depth -= 1;
      if (depth === 0) return src.slice(open + 1, j);
    }
  }
  return null; // 括号不配平：交给调用方报「找不到方法体」，绝不放行
}

export function runChecks({ auth, dataManage, migrations }) {
  const problems = [];
  const maskedAuth = auth ? maskJava(auth) : '';
  const maskedDm = dataManage ? maskJava(dataManage) : '';

  // —— 规则 1：运营登录口守卫 ——
  if (!auth) {
    problems.push(`缺少 ${AUTH}`);
  } else {
    const loginBody = methodBody(
      maskedAuth,
      'public LoginResponse loginByPassword(PasswordLoginRequest request)'
    );
    if (loginBody == null) {
      problems.push(
        'AuthService 中找不到 loginByPassword 方法体（可能被改名/删除或括号不配平，请同步本门禁）'
      );
    } else if (!/OperatorAuth\.isOperator\s*\(|requireOperator\s*\(/.test(loginBody)) {
      problems.push(
        'loginByPassword 缺少运营守卫：运营账号可绕过 adminLogin 的 TOTP 挑战直接拿到会话（P0-1）'
      );
    }
  }

  // —— 规则 2：资金表写守卫 ——
  if (!dataManage) {
    problems.push(`缺少 ${DATA_MANAGE}`);
  } else {
    for (const sig of ['public int updateRow(', 'public int insertRow(']) {
      const body = methodBody(maskedDm, sig);
      if (body == null) {
        problems.push(`AdminDataManageService 中找不到 ${sig} 的方法体（请同步本门禁）`);
      } else if (!/requireWritable\s*\(/.test(body)) {
        problems.push(`${sig} 未调用 requireWritable：资金/账本表可被通用通道直接改写（P0-2）`);
      }
    }

    // 守卫本身不能退回「只有删除语义」的判据：isFundsLedgerTable 是为删除设计的，
    // 余额主表 wallet_account 不在其中（无匹配后缀）——退回即等于 P0-2 重新敞开。
    const guardBody = methodBody(maskedDm, 'private void requireWritable(');
    if (guardBody == null) {
      problems.push('requireWritable 方法体缺失（守卫被删、被内联，或括号不配平）');
    } else {
      if (!/isWriteProtectedTable\s*\(/.test(guardBody)) {
        problems.push(
          'requireWritable 未走 isWriteProtectedTable：写闸退回到「删除语义」判据，wallet_account 等余额主表重新可写（P0-2）'
        );
      }
      if (/isFundsLedgerTable\s*\(/.test(guardBody)) {
        problems.push(
          'requireWritable 直接调用了 isFundsLedgerTable：删除判据不含余额主表，必须走 isWriteProtectedTable（P0-2）'
        );
      }
    }

    if (!/static\s+boolean\s+isWriteProtectedTable\s*\(/.test(maskedDm)) {
      problems.push('isWriteProtectedTable 方法缺失（写保护判定被删或被改名）');
    }

    // 清单内容：关键表必须在（注释里出现不算 ⇒ 用只 mask 注释的视图，保住字面量）。
    // 截取整个 Set.of(...) 声明段而不是固定长度窗口 —— 清单变长后固定窗口会漏判后面的表。
    const commentsMasked = maskJavaComments(dataManage);
    const declMatch = /WRITE_PROTECTED_TABLES\s*=\s*Set\.of\(([\s\S]*?)\)\s*;/.exec(commentsMasked);
    const decl = declMatch ? declMatch[1] : '';
    if (!decl) {
      problems.push('WRITE_PROTECTED_TABLES 声明缺失或写法变了（不再是 `= Set.of(...);`）');
    }
    for (const t of MUST_BE_WRITE_PROTECTED) {
      if (!decl.includes(`"${t}"`)) {
        problems.push(
          `WRITE_PROTECTED_TABLES 不含 ${t}：该表仍可经通用通道直改（P0-2 / 报告 §17.3）`
        );
      }
    }

    // —— 规则 2b：金额列写保护（cabinet_order「看得见、改不了」）——
    for (const sig of ['public int updateRow(', 'public int insertRow(']) {
      const body = methodBody(maskedDm, sig);
      if (body != null && !/requireColumnsWritable\s*\(/.test(body)) {
        problems.push(
          `${sig} 未调用 requireColumnsWritable：cabinet_order 的金额列仍可直改（改一格即改所有下游口径，P0-2）`
        );
      }
    }
    if (!/static\s+Set<String>\s+writeProtectedColumns\s*\(/.test(maskedDm)) {
      problems.push('writeProtectedColumns 方法缺失（列级写保护被删或被改名）');
    }
    // 列清单：同样截取整个声明段，而不是固定长度窗口 ——
    // 清单按实库盘点扩到 17 张表后，600 字符窗口只覆盖得到前几张（会假绿）。
    // Map.of / Map.ofEntries 两种写法都要认（超过 10 对后改用了 ofEntries）。
    const colDeclMatch = /WRITE_PROTECTED_COLUMNS\s*=\s*Map\.of(?:Entries)?\(([\s\S]*?)\)\s*;/.exec(
      commentsMasked
    );
    const colDecl = colDeclMatch ? colDeclMatch[1] : '';
    if (!colDecl) {
      problems.push(
        'WRITE_PROTECTED_COLUMNS 声明缺失或写法变了（不再是 `= Map.of(...);` / `= Map.ofEntries(...);`）'
      );
    }
    for (const col of MUST_BE_WRITE_PROTECTED_COLUMNS) {
      if (!colDecl.includes(`"${col}"`)) {
        problems.push(
          `WRITE_PROTECTED_COLUMNS 不含 cabinet_order.${col}：金额列仍可经通用通道直改（P0-2）`
        );
      }
    }
  }

  // —— 规则 3：钱包流水外键 ——
  if (!migrations || migrations.length === 0) {
    problems.push(`读不到迁移目录 ${MIGRATION_DIR}`);
  } else {
    const fk = migrations.find((m) => m.content.includes(FK_NAME));
    if (!fk) {
      problems.push(`没有任何迁移声明 ${FK_NAME}（wallet_ledger → wallet_account 外键缺失，P0-4）`);
    } else {
      const sql = maskSql(fk.content);
      if (!/REFERENCES\s+wallet_account/i.test(sql)) {
        problems.push(`${FK_NAME} 未引用 wallet_account`);
      }
      if (!/FOREIGN\s+KEY\s*\(\s*domain\s*,\s*owner_id\s*\)/i.test(sql)) {
        problems.push(
          `${FK_NAME} 不是复合外键 (domain, owner_id)：wallet_account 主键是复合键，单列外键建不出来（P0-4）`
        );
      }
      if (!/ON\s+DELETE\s+RESTRICT/i.test(sql)) {
        problems.push(`${FK_NAME} 未声明 ON DELETE RESTRICT（账户是流水的父事实，不允许级联删）`);
      }
    }
  }

  return problems;
}

function loadMigrations() {
  const dir = join(root, MIGRATION_DIR);
  if (!existsSync(dir)) return [];
  return readdirSync(dir)
    .filter((f) => f.endsWith('.sql'))
    .map((f) => ({ file: f, content: readFileSync(join(dir, f), 'utf8') }));
}

/**
 * 反例自检：**用真实文件做注入**，不是手写小样本。
 *
 * 手写样本测不出两类失效：① 判据命中注释（maskJava 缺失）；② methodBody 依赖缩进导致
 * 截断退化。所以这里每个反例都基于真实源码改一处，且必须同时满足
 * 「注入生效」+「门禁报出对应问题」——否则门禁就是假绿。
 */
function selfTest(inputs) {
  const cases = [];
  const add = (name, mutate, expectPattern) => {
    const mutated = mutate(inputs);
    const applied =
      mutated.auth !== inputs.auth ||
      mutated.dataManage !== inputs.dataManage ||
      JSON.stringify(mutated.migrations) !== JSON.stringify(inputs.migrations);
    if (!applied) {
      return { name, applied: false, problems: [], expectPattern };
    }
    return { name, applied: true, problems: runChecks(mutated), expectPattern };
  };

  // 反例 1：P0-1 守卫被注释掉（maskJava 缺失时会假绿）
  cases.push(
    add(
      'P0-1 守卫被注释',
      (i) => ({
        ...i,
        auth: i.auth.replace(
          /if \(OperatorAuth\.isOperator\(user\)\) \{/g,
          '// if (OperatorAuth.isOperator(user)) {'
        )
      }),
      /loginByPassword 缺少运营守卫/
    )
  );
  // 反例 2：P0-2 守卫被注释掉
  cases.push(
    add(
      'P0-2 守卫被注释',
      (i) => ({
        ...i,
        dataManage: i.dataManage.replace(
          /(requireManaged\(table\);\s*\n)(\s*)requireWritable\(table\);/,
          '$1$2// requireWritable(table);'
        )
      }),
      /未调用 requireWritable/
    )
  );
  // 反例 3：updateRow 的守卫被整行删除
  cases.push(
    add(
      'P0-2 updateRow 守卫被删',
      (i) => ({
        ...i,
        dataManage: i.dataManage.replace(
          /(requireManaged\(table\);\s*\n)(\s*)requireWritable\(table\);/,
          '$1'
        )
      }),
      /未调用 requireWritable/
    )
  );
  // 反例 4：写闸退回 isFundsLedgerTable（清单缺口复现）
  cases.push(
    add(
      'P0-2 写闸退回删除判据',
      (i) => ({
        ...i,
        dataManage: i.dataManage.replace(
          /isWriteProtectedTable\(table\)/,
          'isFundsLedgerTable(table)'
        )
      }),
      /未走 isWriteProtectedTable|直接调用了 isFundsLedgerTable/
    )
  );
  // 反例 5：wallet_account 被移出写保护清单
  cases.push(
    add(
      'P0-2 wallet_account 移出清单',
      (i) => ({ ...i, dataManage: i.dataManage.replace(/"wallet_account",\s*/, '') }),
      /不含 wallet_account/
    )
  );
  // 反例 6：外键退化成单列（最易错的一点）
  cases.push(
    add(
      'P0-4 外键退化为单列',
      (i) => ({
        ...i,
        migrations: i.migrations.map((m) =>
          m.content.includes(FK_NAME)
            ? {
                ...m,
                content: m.content.replace(
                  /FOREIGN KEY \(domain, owner_id\)/i,
                  'FOREIGN KEY (domain)'
                )
              }
            : m
        )
      }),
      /不是复合外键/
    )
  );
  // 反例 7：外键去掉 ON DELETE RESTRICT（必须全局替换——V544 注释里也有同一串，
  // 只换第一处会命中注释、SQL 语句原封不动，判据就会假绿）
  cases.push(
    add(
      'P0-4 去掉 ON DELETE RESTRICT',
      (i) => ({
        ...i,
        migrations: i.migrations.map((m) =>
          m.content.includes(FK_NAME)
            ? { ...m, content: m.content.replace(/ON DELETE RESTRICT/gi, 'ON DELETE CASCADE') }
            : m
        )
      }),
      /未声明 ON DELETE RESTRICT/
    )
  );
  // 反例 8：列级写保护调用被删（cabinet_order 金额列重新可改）
  cases.push(
    add(
      'P0-2 列级写保护被删',
      (i) => ({
        ...i,
        dataManage: i.dataManage.replace(/\s*requireColumnsWritable\(table, columns\);/g, '')
      }),
      /未调用 requireColumnsWritable/
    )
  );
  // 反例 9：金额列被移出写保护清单
  cases.push(
    add(
      'P0-2 total_amount_cents 移出清单',
      (i) => ({ ...i, dataManage: i.dataManage.replace(/"total_amount_cents",\s*/, '') }),
      /不含 cabinet_order\.total_amount_cents/
    )
  );

  const failed = [];
  for (const c of cases) {
    if (!c.applied) {
      failed.push(`「${c.name}」注入未生效——真实源码结构变了，自检失去意义，请同步本门禁`);
      continue;
    }
    if (!c.problems.some((p) => c.expectPattern.test(p))) {
      failed.push(`「${c.name}」未被判红（命中 ${c.problems.length} 条）——门禁假绿`);
    }
  }
  if (failed.length) {
    console.error(`${TAG} self-test 失败：`);
    failed.forEach((f) => console.error(`  · ${f}`));
    process.exit(1);
  }
  console.log(`${TAG} self-test 通过（真实文件注入 ${cases.length} 个反例全部判红）`);
}

function main() {
  const read = (p) => (existsSync(join(root, p)) ? readFileSync(join(root, p), 'utf8') : '');
  const inputs = { auth: read(AUTH), dataManage: read(DATA_MANAGE), migrations: loadMigrations() };

  if (process.argv.includes('--self-test')) {
    selfTest(inputs);
  }

  const problems = runChecks(inputs);
  if (problems.length) {
    console.error(`${TAG} 发现 ${problems.length} 个问题：`);
    problems.forEach((p) => console.error(`  · ${p}`));
    process.exit(1);
  }
  console.log(`${TAG} OK：运营登录守卫 / 资金表写守卫（含 wallet_account）/ 复合外键均在位`);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main();
}
