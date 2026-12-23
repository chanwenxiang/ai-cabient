---
name: gate-authoring
description: >-
  新增或修改 scripts/check-*.mjs 审计门禁、负向夹具 check-*.test.mjs、允许清单/棘轮，
  接入 package.json 的 check:audit-gates part1/part2、CI、pre-push 预检与 check:audit-gates-wiring 时触发；
  也用于排查门禁假绿/假红、接线判红、负向注入未还原、夹具未登记等问题。
---

# 新增/修改审计门禁（AI Cabinet）
唯一源：`.dsh-src/skills/gate-authoring/SKILL.md`（DSH 专有 Skill，由 `node scripts/sync-dsh-skills.mjs` 同步到 `.dsh/skills/`，请勿直接改生成物）。

> 依据：`AGENTS.md`「新增门禁/夹具文件」、`scripts/check-audit-gates-wiring.mjs`、`scripts/check-audit-gates-wiring.test.mjs`、
> `scripts/check-gate-test-coupling.mjs`、`package.json`、`.github/workflows/ci.yml`、`scripts/pre-push-ci-preflight.mjs`、`docs/PROJECT_KNOWLEDGE.md` §10.1。
> 核心：门禁必须**可失败**（负向注入能红）、**可执行接线**（真会被跑）、**可复现证据**（红/绿 + md5 零污染）。Java 测试由 Maven 自动发现，无需登记。
> 约定：文中 `<name>`/`<kebab>` 是待创建门禁的占位符（`check:<name>`、`scripts/check-<name>.mjs`），落地时替换为真实 kebab 名；其余 `check:*`、脚本路径、门禁名均为仓内真实存在。

## 1. 触发场景

- 新增 `scripts/check-*.mjs` 或 `scripts/check-*.test.mjs`、新增 devops 负向验证脚本、改判据/允许清单/锚点。
- 修完缺陷要固化机检（同轮落判据：进已有门禁或行为测试；都做不了才进留置清单）。
- `pnpm check:audit-gates-wiring` / `pnpm check:gate-runtime-hygiene` / preflight 报红。

## 2. 标准流程（按顺序）

1. **先写 gate + 夹具**：`scripts/check-<kebab>.mjs` 与 `scripts/check-<kebab>.test.mjs` 同批；导出纯函数（`evaluate*`/`*Problems`）供夹具喂变异文本；先让"缺判据/解析退化"的用例红，再实现到全绿。
2. **判据必须 fail-closed**：扫不到文件/解析不到锚点/零命中 → 红（设 `MIN_*` 下限）；异常不许被吞成 0 条 finding；匹配前剥注释与字符串字面量；整段匹配而非逐行；入口统一 `CRLF→LF`（lessons #458）。
3. **允许清单/棘轮**（若需豁免存量）：键=文件#方法 或 `文件::索引名`；每条含 `count` + 非空理由；未登记/同方法多一处/少一处/条目失效/空理由全红；清单只减不增；基线锁进 `seed*`/`max*`（参照 `scripts/inmemory-paging-allowlist.json`、`scripts/gate-fixture-registry.json`）。
4. **接入 package.json `scripts`**：`"check:<name>": "node scripts/check-<name>.test.mjs && node scripts/check-<name>.mjs"`（夹具先行；也可 `--self-test` 形态：`node scripts/check-<name>.mjs --self-test && node scripts/check-<name>.mjs`）。名称与脚本文件名一致，别只定义不调用。
5. **接入聚合链**：在 `check:audit-gates:part2` 尾部追加 `&& pnpm check:<name>`（或 `part1` 尾部；聚合链= `pnpm check:audit-gates:part1 && pnpm check:audit-gates:part2`）。**不要合并回单行**：原 8733 字符单行超过 Windows cmd 8191 上限，2026-12-11 才拆成两段。CI 的 `Audit regression gates` 步骤跑 `pnpm check:audit-gates`，接入即被 CI 覆盖。
6. **若属基线 diff 门禁**（吃 `origin/dev...HEAD` 或 push `before`，如 migration-safety/immutable/number-order、openapi-regen、gate-test-coupling）：**不进聚合链**（CI push 时基线==HEAD ⇒ 恒空假绿）。改为：`.github/workflows/ci.yml` build job 早段加 gate + self-test 独立步骤（`run: node scripts/check-<name>.mjs`）；`scripts/pre-push-ci-preflight.mjs` 第 5 段加 `run('label', node, [resolve(root, 'scripts/check-<name>.mjs')])`，夹具先跑。
7. **登记**：新门禁**禁止**加入 `scripts/gate-fixture-registry.json` 的 `exempt`（`maxExempt: 67` + `seedExempt` 双棘轮，只减不增）。有 sibling `.test.mjs` 即被规则 6 自动认；若用 `scripts/devops/verify-*.mjs` 独立验证，登记 `fixtureMap`（键=`check-<name>.mjs`，值=真实存在的脚本路径），并加 `check:<name>-negative` 可执行脚本 + 聚合链接线（参照 `check-mp-defect-classes`/`check-mp-gate-negative`）。
8. **自检**：`pnpm check:audit-gates-wiring`、`pnpm check:gate-runtime-hygiene`、`pnpm check:audit-gates`（或 `pnpm check:audit-gates:local`）、`node scripts/pre-push-ci-preflight.mjs`。

## 3. 接线地图（一个门禁要"活"必须落在哪）

| 位置 | 作用 | 要点 |
|---|---|---|
| `package.json` `scripts` | 定义 `check:<name>` | 夹具命令必须在命令串里（规则 5） |
| `check:audit-gates:part1`/`part2` | 聚合链可达 | 追加到尾部；CI 经 `pnpm check:audit-gates` 跑 |
| `.github/workflows/ci.yml` | CI 独立步骤（仅基线 diff / CI-only 门禁） | build job `Audit regression gates`（约 L769-781）跑聚合链；migration 族在约 L106-184 早于 `mvn verify` |
| `scripts/pre-push-ci-preflight.mjs` | 本机推送前 | 第 4 段跑聚合链（`run-audit-gates.mjs`）；第 5 段跑 CI-only 门禁 |
| `scripts/gate-fixture-registry.json` | 夹具登记/棘轮 | 新门禁只走 sibling test 或 `fixtureMap`，不进 `exempt` |

**`check-audit-gates-wiring` 六条规则**（改接线前先对读）：
1. 聚合链里每个 `pnpm <name>` 必须在 `package.json` 有定义；聚合链至少解析出 2 个引用。
2. 每个 `check-*.mjs` 必须有可执行接线：CI 路径形态 `scripts/check-<name>.mjs`，或被**可达**脚本链/preflight 引用（仅"文件名被某条 script 提到"不算）。
3. CI 引用的 `scripts/**` 文件必须真实存在。
4. 每个 `check:*` 必须**可达**（聚合链 / CI / 被可达脚本传递引用）；`LOCAL_ONLY` 豁免仅 `check:audit-gates:local`、`check:shared`，且 `ciAnchors` 必须在 CI 原文存在。
5. 每个 `check-*.test.mjs` 必须有可执行接线（sibling 存在 ≠ 会跑）：必须出现在可达 package script / CI / preflight 源里。
6. 每个非测试门禁必须有可执行负向夹具：sibling `.test.mjs` / `fixtureMap` 目标存在 / 自带 selfTest（剥注释后同时出现 `--self-test` 或 `--selftest` 与 `selfTest(` 或 `process.argv.includes(...)`）。注释里提到不算。

**另有 `check-gate-test-coupling.mjs`**（preflight 第 5 段，`--range origin/dev...HEAD`）：本批改了 `check-*.mjs`（非 test）就必须同批改它的夹具（sibling test 或 fixtureMap 目标）；`couplingDebt` 只许销不许增（现为 0）；`exempt` 不免除本条。

## 4. 负向红 / 正绿证据（md5 备份还原）

**首选：纯函数注入（零写盘、最快）**——gate 导出 `evaluate*`/`*Problems`，夹具读真树、断言真树绿，再对源码字符串做 `.replace(锚点, 违规)`，断言 findings 命中指定原因；结尾断言真树 md5 不变。真实范例：`scripts/check-dispute-vendor-tail.test.mjs`、`scripts/check-jiangyi-review-quantity-recovery.test.mjs`（`const md5 = (p) => createHash('md5').update(readFileSync(p)).digest('hex')`）。

**需要真 CLI/真树时：备份 → 注入 → 红 → 还原 → 绿 + md5 校验**
```js
const before = md5(FILE); const backup = readFileSync(FILE);
try {
  const next = backup.toString('utf8').replaceAll('\n', eol).replace(ANCHOR, BAD); // 锚点必须恰 1 次
  assert(next !== backup.toString('utf8'), '注入锚点未命中（0 次替换=假注入）');
  writeFileSync(FILE, next);
  const r = await runAsync(process.execPath, ['scripts/check-<name>.mjs']); // 异步 spawn，见 scripts/lib/async-spawn.mjs
  assert(r.status !== 0 && (r.stdout + r.stderr).includes('期望的失败原因'), '门禁必须红且命中原因');
} finally { writeFileSync(FILE, backup); }
assert(md5(FILE) === before, '真树未还原');           // 1) 字节还原
const green = await runAsync(process.execPath, ['scripts/check-<name>.mjs']);
assert(green.status === 0, '还原后必须复绿');          // 2) 正绿
```
- **优先沙箱化**（并发会话不互相踩）：把 gate 与目标文件拷进 `.tmp/<name>-<pid>` 或 `mkdtempSync`，在沙箱跑**该目录下的 gate 副本**（ROOT 由脚本自身位置推导，跑真实树 gate 会扫真实树、注入恒看不见）；先 `mkdirSync(..., {recursive:true})`（`check-gate-runtime-hygiene` 规则 3），结束 `rmSync`，并断言真实树 md5 零变化。范例：`scripts/devops/verify-outbound-remainder-gate.mjs`、`scripts/devops/verify-mp-payscore-authorize-params-gate.mjs`。
- **每条判据单独注入**：一次改多处只能证明"门禁会红"，证明不了每条规则各自有效；锚点 0 次或多次都按失败处理（探针失配=抛错，不静默）。
- **证据写清**：基线绿 → 注入红（命中哪条 finding）→ 还原绿 + md5 前后一致；把命令、退出码、关键输出贴进交付/台账。
- 测试里不要用 `spawnSync/execSync/execFileSync`（`check:gate-runtime-hygiene` 扫 `scripts/check-*.mjs` 含 `.test.mjs`）；统一 `scripts/lib/async-spawn.mjs` 的 `runAsync`/`gitAsync`。

## 5. 常见坑（真实事故）

| 坑 | 后果 | 正解 |
|---|---|---|
| Windows 8191 命令行上限 | 241 步单行聚合链 8733 字符，本机 pnpm 报"命令太长" | 聚合链已拆 `part1`/`part2`；新门禁追加到尾部，不合并；本机用 `pnpm check:audit-gates:local` 或 `node scripts/run-audit-gates.mjs` |
| 零命中无锚点 | 目录改名/解析退化 ⇒ 0 条 finding ⇒ 假绿 | 设 `MIN_FILES`/`MIN_PAGE_METHODS`/`MIN_ENTRIES` 下界并断言；例：`check-inmemory-paging` 分页方法 <60 判锚点失效 |
| 注释/字符串里的违规 | 注释提 `selfTest(` 被当夹具；注释里的 MySQL 片段误红 | 剥注释后再判（保留字符串/换行的剥离器）；负向夹具必须测"注释不算" |
| 同步子进程 EBUSY | `status=null` 被记成红（或放行），44 条门禁全"失败"实际没跑 | 用 `gitAsync`/`runAsync`；失败 fail-closed；不要 `tail` 后取 `$?` |
| 负向注入后没还原 | 真树被污染，下一批 CI 红/别人被坑 | `try/finally` + 备份字节写回 + md5 相等断言；优先沙箱 |
| 夹具文件只存在不接线 | sibling 在、CI 不跑；规则 5 判红 | package script 写成 `node scripts/check-<name>.test.mjs && node scripts/check-<name>.mjs`，或 `fixtureMap` + `check:<name>-negative` 进聚合链 |
| 扩豁免/改锚点放行 | `exempt` 棘轮击穿；规则 1/4 锚点被重写 | 新门禁带夹具，不进 `exempt`；不改 `LOCAL_ONLY` 与 `MIN_*` 下限来"修红" |
| 改判据不同批改夹具 | `check-gate-test-coupling` 红 | 判据与夹具同批；`couplingDebt` 只销不欠 |
| 假红：Windows CRLF | 夹具替换 0 命中或锚点失配 | 入口 `CRLF→LF`；夹具按目标文件实际行尾替换；显式构造 CRLF 对照（lessons #458） |
| 假红：注释里写了反例 | 把"说明文字"当违规 | 剥注释；注释形态用例断言不命中 |

## 6. 可复制骨架（取自现有 gate 的真实模式）

**gate 头**（参照 `scripts/check-inmemory-paging.mjs`、`scripts/check-audit-gates-wiring.mjs`）：
```js
#!/usr/bin/env node
/** 门禁：<缺陷类>。判据：<规则 1..n>。锚点：<MIN_*>。负向：node scripts/check-<name>.test.mjs */
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-<name>]';
export function evaluate(files) { /* 纯函数：返回 findings[]；零命中/解析失败 → 一条 finding */ }
function main() { /* 读真实树 → findings；非空 → console.error(TAG FAIL...) + process.exit(1)；否则 OK */ }
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) main();
```
**夹具头**（参照 `scripts/check-inmemory-paging.test.mjs`）：`assert(cond,msg)` 计数；`mkdtempSync(join(ROOT,'.tmp','<name>-'))` 建 fixture，`try { 绿/各违规方向 } finally { rmSync(fixture,{recursive:true,force:true}) }`；末尾断言真仓绿 + 锚点下限 + 无残留。
**package script**：`"check:<name>": "node scripts/check-<name>.test.mjs && node scripts/check-<name>.mjs"`；聚合链 `... && pnpm check:<name>`。
**登记**：sibling test 自动覆盖；devops 验证才写 `fixtureMap`；不改 `exempt`。

## 7. 两个落地样例（§10.1）

- **A4 `check:config-properties-binding`**：静态扫 `@ConfigurationProperties` 必绑字段 × 声明模块 `application*.yml` 键树；首跑即揪出 14 处未绑定（3 个类整段无 yml + 1 处拼写差异）；`scripts/config-env-waivers.json` 豁免理由必填、失效即红；零类/零必绑字段各设下限防解析退化；`config-properties-binding.test.mjs` 自测；已接聚合链与 CI。
- **B1 `check:inmemory-paging`**：返回 `PageResult<…>`/`*PageDto` 方法内禁 `.subList(`；`scripts/inmemory-paging-allowlist.json` 冻结 9 处（`文件#方法` + count + 理由）；未登记/多一处/少一处/条目失效/空理由全红；分页方法 <60 判锚点失效；负向注入"同方法加一处 subList"实测红并报两处行号，还原复绿。
- 补充：**B5 `check:target-orphans`** 最终进聚合链而非申请豁免（CI 干净检出天然 no-op），说明"能进链就别开豁免"。

## 8. 交付前自检

- [ ] `pnpm check:audit-gates-wiring` 输出 `OK`（含"全部已接线 / 夹具覆盖"）；`pnpm check:gate-runtime-hygiene` 绿。
- [ ] 新增/修改的 `check-*.test.mjs` 已被 package script 或 fixtureMap 可执行接线；`node scripts/check-<name>.test.mjs` 实跑绿。
- [ ] 至少一次负向注入实测红（命中指定 finding）+ 还原绿 + md5 相等/零污染；证据已记录。
- [ ] `pnpm check:audit-gates`（或 `local`）与 `node scripts/pre-push-ci-preflight.mjs` 已跑；不把 preflight 绿当 `mvn`/e2e 绿。
- [ ] 未扩 `exempt`/未降锚点/未改 wiring 豁免；判据与夹具同批。
