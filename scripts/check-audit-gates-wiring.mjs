#!/usr/bin/env node
/**
 * 防回归门禁自身的「接线」门禁 —— 守着看门人。
 *
 * 背景（第十轮续，CI 实测红）：`check:audit-gates` 是一串 `pnpm a && pnpm b && …`。
 * 把新门禁**只写进聚合链、忘了在 package.json 里定义它自己的 script** 时：
 *
 *   ERR_PNPM_RECURSIVE_EXEC_FIRST_FAIL  Command "check:xxl-job-wiring" not found
 *   ELIFECYCLE  Command failed with exit code 254.
 *
 * 两个后果：① CI 直接红；② 断点**之后**的门禁在 CI 里从未执行过 ——
 * 「已接入 CI」只停留在纸面（与 R1「新门禁没接 CI = 等于没有」同源，只是断点位置不同）。
 * 本机因为 `pnpm` 包装器坏、只能逐个 `node scripts/xxx.mjs` 跑，反而看不出聚合链是断的，
 * 所以必须静态校验。
 *
 * 四条规则：
 *   1. 聚合链里出现的每个 `pnpm <name>` 都必须在 package.json scripts 里定义。
 *   2. 每个 scripts/check-*.mjs 都必须被接线：出现在某条 script 命令里，或被 CI 工作流直接调用。
 *   3. CI 工作流里 `node scripts/xxx.mjs` 引用的文件必须真实存在。
 *   4. 每个 `check:*` 脚本都必须**可达**（聚合链 / CI / 被可达脚本传递引用）。
 *      规则 2 只证明「文件名被某条 script 命令提到过」——而定义 `check:foo` 的那条命令
 *      自己就提到了它，所以规则 2 对「定义了却无人调用」是恒真的（与规则 1 同源）。
 *      第九轮的 P0 就是这一形态的高阶版：门禁写进了聚合链，但聚合链在 CI 里断了，
 *      后续门禁「已接入」只停留在纸面。规则 4 用可达性闭包把它钉死。
 *
 *   5. 每个 `check-*.test.mjs` 必须有可执行接线；sibling 文件存在不等于 CI 会跑它。
 *
 *   node scripts/check-audit-gates-wiring.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-audit-gates-wiring]';

function fail(msg) {
  console.error(`${TAG} FAIL: ${msg}`);
  process.exit(1);
}

// ── 规则 6（S8④）：每个 check-*.mjs 必须有可执行负向夹具，豁免走棘轮 ──────────
// 「114 条门禁只有 13 条带反例」（结构化收口档 §八）的后果：判据被人拆成空壳时，
// 没有任何用例会红。覆盖形态三者其一：sibling .test.mjs / fixtureMap 登记的 devops
// 验证脚本（文件必须真实存在）/ 门禁源码自带自测（**剥注释后**同时出现自测参数
// `--self-test` 或 `--selftest` 与可执行入口 `selfTest(` 或 `process.argv.includes(...)`；
// compose-image-tags / nginx-gateway-parity / seq-success-path-guard 是前一种样本，
// check-admin-artifact-pairing / check-stocktake-chain 是后一种）。
// 豁免 = 2026-11-12 切线时的存量（seedExempt 子集锁定 + maxExempt
// 双保险：只许减不许增）；已获得覆盖的豁免条目=陈旧必须移出。
/**
 * MA-291：可达性传递闭包（原地扩充 reached）。
 *
 * 旧实现写的是 `reached.add(name)` —— 把「引用者」自己又加一遍，被 `pnpm check:xxx`
 * 引用的那个脚本永远进不了集合 ⇒ 规则 4 的「间接接线」判据整体 no-op。
 * 抽成纯函数是为了让 sibling .test.mjs 能用合成脚本图验这条链真的会传递。
 */
export function extendReachability(reached, scripts, checkScriptNames) {
  for (let guard = 0; guard < 20; guard++) {
    const before = reached.size;
    for (const name of [...reached]) {
      for (const m of (scripts[name] || '').matchAll(
        /pnpm\s+(?:run\s+)?(check:[A-Za-z0-9:_-]+)/g
      )) {
        if (checkScriptNames.includes(m[1])) reached.add(m[1]);
      }
    }
    if (reached.size === before) break;
  }
  return reached;
}

/**
 * 剥 JS 注释（判据只认代码）：workflow/preflight 原文里注释提到的门禁名、
 * `pnpm check:xxx`、CI 锚点命令串都不算接线——注释掉的 CI 步骤若仍能满足
 * 可达性/豁免锚点，等于「删步骤不红」（2026-12-26 第18轮审查）。
 */
export function stripJsComments(src) {
  return String(src)
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/(^|[^:])\/\/[^\n]*/g, '$1 ');
}

/** 剥 YAML 注释：整行注释与「空白+#」行尾注释。URL fragment（无空白前缀）不受影响。 */
export function stripYamlComments(src) {
  return String(src)
    .split(/\r?\n/)
    .map((line) => (/^\s*#/.test(line) ? '' : line.replace(/\s+#.*$/, '')))
    .join('\n');
}

export function findUnwiredGateTests(testFiles, executableSources) {
  const wired = new Set(
    [...executableSources.matchAll(/check-[A-Za-z0-9_.-]+\.test\.mjs/g)].map((m) => m[0])
  );
  return testFiles.filter((rel) => !wired.has(rel.split(/[\\/]/).pop()));
}

export function evaluateFixtureCoverage({
  gateNames,
  registry,
  testExists,
  sourceOf,
  existsFn,
  executableSources
}) {
  const problems = [];
  const fixtureMap = registry.fixtureMap || {};
  const exempt = new Set(registry.exempt || []);
  const seedExempt = new Set(registry.seedExempt || exempt);
  const maxExempt = typeof registry.maxExempt === 'number' ? registry.maxExempt : exempt.size;

  for (const name of gateNames) {
    const hasTest = testExists(name.replace(/\.mjs$/, '.test.mjs'));
    const mapped = fixtureMap[name];
    const mappedOk = Boolean(mapped) && existsFn(mapped);
    const src = sourceOf(name) || '';
    // MA-282：原判据只认 `--self-test` + `selfTest(` 这一种写法，5 个门禁用的是
    // `--selftest` + `if (process.argv.includes('--selftest'))` 内联自测块 ⇒ 被误判成
    // 「无夹具」而长期挂在 exempt 里。两种参数拼法与两种自测入口形态都要认。
    // src 已由调用方 stripJsComments ⇒ 注释里提到不算覆盖。
    // 字符串字面量里的标记不算覆盖：`const s = "--self-test selfTest("` 此前能假绿。
    // argv.includes('--self-test') 是真入口形态，单独在原文上认；其余标记只认剥字符串后的代码。
    const argvSelfTest = /process\.argv\.includes\(\s*['"](?:--self-test|--selftest)['"]\s*\)/.test(
      src
    );
    const codeNoStrings = src.replace(
      /'(?:\\.|[^'\\\n])*'|"(?:\\.|[^"\\\n])*"|`(?:\\.|[^`\\])*`/g,
      '""'
    );
    const selfTestArg = argvSelfTest || /(?:--self-test|--selftest)\b/.test(codeNoStrings);
    const selfTestEntry = argvSelfTest || /\bselfTest\s*\(/.test(codeNoStrings);
    const selfTest = selfTestArg && selfTestEntry;
    if (hasTest || mappedOk || selfTest) {
      if (exempt.has(name)) {
        problems.push(
          `豁免陈旧：${name} 已带可执行负向夹具（${
            hasTest ? 'sibling .test.mjs' : mappedOk ? 'fixtureMap 验证脚本' : '自带 selfTest'
          }），必须移出 exempt（棘轮只减不增）`
        );
      }
      continue;
    }
    if (!exempt.has(name)) {
      problems.push(
        `门禁没有可执行负向夹具（sibling .test.mjs / fixtureMap / 自带 selfTest 三者其一）` +
          `= 判据坏了没人知道（S8④）：${name}——新门禁必须带夹具入库；存量走 exempt（只减不增）`
      );
    }
  }
  const known = new Set(gateNames);
  for (const name of exempt) {
    if (!known.has(name)) {
      problems.push(`豁免陈旧：exempt 里的 ${name} 已不存在于 scripts/（删门禁要同步删豁免）`);
    }
  }
  for (const name of exempt) {
    if (!seedExempt.has(name)) {
      problems.push(`豁免棘轮击穿：${name} 不在切线基线 seedExempt 里（豁免只许减不许增）`);
    }
  }
  if (exempt.size > maxExempt) {
    problems.push(
      `豁免棘轮击穿：exempt ${exempt.size} > maxExempt ${maxExempt}（新门禁必须带夹具，不得扩豁免）`
    );
  }
  // maxExempt 必须与当前 exempt 等值：此前 maxExempt=67 > seedExempt 62 > exempt 46，
  // 「双保险」第二重是空的，且已移出的豁免可凭 seed 子集悄悄加回（2026-12-26 第18轮）。
  // 移出豁免的同批必须把 maxExempt 同步下调，棘轮才真的只减不增。
  if (typeof registry.maxExempt === 'number' && maxExempt > exempt.size) {
    problems.push(
      `豁免棘轮松动：maxExempt ${maxExempt} > exempt ${exempt.size}，须同批下调 maxExempt 至 ${exempt.size}（否则已移出豁免可加回）`
    );
  }
  for (const [gate, target] of Object.entries(fixtureMap)) {
    if (!existsFn(target)) {
      problems.push(`fixtureMap 假覆盖：${gate} 指向的验证脚本不存在：${target}`);
    }
    if (!known.has(gate)) {
      problems.push(`fixtureMap 陈旧：${gate} 已不存在于 scripts/`);
    }
    if (exempt.has(gate)) {
      problems.push(`登记冲突：${gate} 同时在 fixtureMap 与 exempt`);
    }
  }
  // fixtureMap 覆盖 ≠ 夹具会被执行：第18轮实证 5 个 verify-*-drift.py 只登记在
  // fixtureMap、package.json/CI/preflight 全无引用，锚点漂移无人发现。2026-12-26
  // 已全部接线销账（债务 5→0，max 锁 0）；判据保留：新登记的 fixtureMap 目标必须
  // 有可执行接线，已接线的债务条目必须移出。接线只认**全相对路径**引用
  // （scripts/devops/verify-…），光提 basename（如 echo 一句）不算会跑。
  if (typeof executableSources === 'string') {
    const debt = new Set(registry.fixtureMapUnwiredDebt || []);
    const debtMax = registry.fixtureMapUnwiredDebtMax;
    if (typeof debtMax !== 'number') {
      problems.push(
        'fixtureMap 未接线债务棘轮缺失：fixtureMapUnwiredDebtMax 必须是数字（删掉 max 等于拆棘轮，fail-closed）'
      );
    } else if (debt.size !== debtMax) {
      problems.push(
        `fixtureMap 未接线债务棘轮：debt ${debt.size} ≠ fixtureMapUnwiredDebtMax ${debtMax}（接线销账须同批下调 max，不得新增债务）`
      );
    }
    const targets = new Set(Object.values(fixtureMap));
    for (const target of targets) {
      const wired = executableSources.includes(target);
      if (!wired && !debt.has(target)) {
        problems.push(
          `fixtureMap 假覆盖：${target} 未被 package script/CI/preflight 可执行引用（登记不等于会跑）；接线它，或显式入 fixtureMapUnwiredDebt 并说明`
        );
      }
      if (wired && debt.has(target)) {
        problems.push(
          `fixtureMap 债务陈旧：${target} 已接线，必须移出 fixtureMapUnwiredDebt 并下调 max`
        );
      }
    }
    for (const target of debt) {
      if (!targets.has(target)) {
        problems.push(
          `fixtureMap 债务陈旧：${target} 已不在 fixtureMap，必须移出 fixtureMapUnwiredDebt 并下调 max`
        );
      }
    }
  }
  return {
    problems,
    stats: {
      exempt: exempt.size,
      maxExempt,
      fixtureMapDebt: (registry.fixtureMapUnwiredDebt || []).length,
      fixtureMapDebtMax: registry.fixtureMapUnwiredDebtMax
    }
  };
}

/**
 * 解析聚合链定义（规则 1 与可达性入口共用，纯函数供 sibling test 用合成脚本图验证）。
 *
 * 2026-12-24 门禁并行化：`check:audit-gates` 改走并行执行器
 * （`node scripts/run-audit-gates.mjs`），链定义事实源移到旧串行入口
 * `check:audit-gates:serial`（part1 && part2 原样保留）。判据不变：
 * 链引用必须 ≥2 且全部有定义；执行器形态下 serial 本身是被执行器解析执行的
 * 入口，计入可达种子（否则 part1/part2 与全部叶子会被误判不可达）。
 * 执行器形态但 serial 缺失 = 链已断，fail-closed 返回 problem，不回退猜测。
 */
export function resolveAggregateChain(scripts) {
  const aggregate = scripts?.['check:audit-gates'];
  if (!aggregate) {
    return {
      chainName: 'check:audit-gates',
      refs: [],
      seeds: [],
      problems: ['package.json 里没有 check:audit-gates 脚本']
    };
  }
  const runnerMode = /scripts\/run-audit-gates\.mjs/.test(aggregate);
  const chainName = runnerMode ? 'check:audit-gates:serial' : 'check:audit-gates';
  const chain = scripts[chainName];
  if (!chain) {
    return {
      chainName,
      refs: [],
      seeds: [],
      problems: [`check:audit-gates 走并行执行器，但链定义 ${chainName} 不存在（聚合链已断）`]
    };
  }
  const refs = [...chain.matchAll(/pnpm\s+([A-Za-z0-9:_-]+)/g)].map((m) => m[1]);
  return { chainName, refs, seeds: runnerMode ? [chainName, ...refs] : refs, problems: [] };
}

function main() {
  const pkgPath = join(root, 'package.json');
  if (!existsSync(pkgPath)) fail('找不到 package.json');
  const pkgRaw = readFileSync(pkgPath, 'utf8');
  const pkg = JSON.parse(pkgRaw);
  const scripts = pkg.scripts || {};

  const workflowDir = join(root, '.github', 'workflows');
  const workflows = existsSync(workflowDir)
    ? readdirSync(workflowDir).filter((f) => /\.ya?ml$/.test(f))
    : [];
  if (workflows.length === 0) fail('.github/workflows 下没有工作流文件，门禁已失效');
  // 注释不算接线：注释掉的 CI 步骤不得满足可达性/豁免锚点/脚本存在性判据。
  const workflowRaw = stripYamlComments(
    workflows.map((f) => readFileSync(join(workflowDir, f), 'utf8')).join('\n')
  );

  // pre-push 预检直调形态：diff 级门禁（如判据改动↔夹具同批耦合）只在本地有 git range，
  // 不进 CI 聚合链——接线证据=真实出现在 preflight 源里（与 CI 锚点同哲学：锚内容不锚行号）。
  const preflightPath = join(root, 'scripts', 'pre-push-ci-preflight.mjs');
  if (!existsSync(preflightPath))
    fail('找不到 scripts/pre-push-ci-preflight.mjs（预检直调锚点失效）');
  const preflightRaw = stripJsComments(readFileSync(preflightPath, 'utf8'));

  // S8④ 夹具棘轮登记表：exempt 只许减不许增（见 evaluateFixtureCoverage 注释）
  const registryPath = join(root, 'scripts', 'gate-fixture-registry.json');
  if (!existsSync(registryPath))
    fail('找不到 scripts/gate-fixture-registry.json（夹具棘轮登记表缺失）');
  const fixtureRegistry = JSON.parse(readFileSync(registryPath, 'utf8'));

  const problems = [];

  // ── 规则 1：聚合链引用的脚本必须存在 ───────────────────────────────────────
  // 2026-12-11：聚合链已从「241 步单行」拆成 part1/part2 两段（单行 8733 字符超过
  // Windows cmd 8191 上限，本机 pnpm 直接「命令太长」⇒ 本机无法验证聚合链）。
  // 因此聚合链本身只剩 2 个引用；「没被拆空/没被重写成无引用」由下限 2 + 规则 4 的
  // 可达性闭包共同保证（叶子门禁仍必须全部可达）。
  // 2026-12-24：聚合入口改走并行执行器，链定义在 check:audit-gates:serial（见
  // resolveAggregateChain）；判据不变，仍要求链引用 ≥2 且全部有定义。
  const { chainName, refs, seeds, problems: chainProblems } = resolveAggregateChain(scripts);
  if (chainProblems.length) fail(chainProblems.join('；'));
  if (refs.length < 2) {
    fail(`从 ${chainName} 只解析出 ${refs.length} 个 pnpm 引用，锚点可能已被重写`);
  }
  const undefinedRefs = refs.filter((name) => !scripts[name]);
  if (undefinedRefs.length) {
    problems.push(
      `聚合链引用了 package.json 里不存在的 script（CI 会 ERR_PNPM_RECURSIVE_EXEC_FIRST_FAIL，` +
        `且断点之后的门禁在 CI 从未执行）：${undefinedRefs.join(', ')}`
    );
  }

  // ── 可达性闭包（规则 2 与规则 4 共用；先于规则 2 计算以便共享） ─────────────
  const scriptsDir = join(root, 'scripts');
  const checkScriptNames = Object.keys(scripts).filter((k) => k.startsWith('check:'));
  if (checkScriptNames.length < 5) {
    fail(`package.json 里只有 ${checkScriptNames.length} 个 check:* 脚本，锚点可能已被重写`);
  }

  // 入口 1：聚合链显式引用
  const reached = new Set(seeds.filter((n) => checkScriptNames.includes(n)));
  // 入口 2：CI 里 `pnpm [run] check:xxx`
  for (const m of workflowRaw.matchAll(/pnpm\s+(?:run\s+)?(check:[A-Za-z0-9:_-]+)/g)) {
    if (checkScriptNames.includes(m[1])) reached.add(m[1]);
  }
  // 入口 3：CI 里 `node scripts/check-xxx.mjs`（不经过 pnpm 的直接调用）
  for (const m of workflowRaw.matchAll(/scripts\/(check-[A-Za-z0-9_.-]+\.mjs)/g)) {
    for (const name of checkScriptNames) {
      if ((scripts[name] || '').includes(m[1])) reached.add(name);
    }
  }
  // 传递闭包：被可达脚本内部 `pnpm <name>` 引用的脚本同样算已接线
  extendReachability(reached, scripts, checkScriptNames);

  // ── 规则 2：每个 check-*.mjs 必须被「可执行接线」 ────────────────────────────
  // R15-H6 收紧三点：
  //   ① scripts **递归**扫描——旧写法 readdirSync 只看顶层，子目录门禁漏扫；
  //   ② 「提及即接线」→ 只认调用形态（CI 里带 scripts/ 路径前缀，或被**可达**脚本链
  //      引用）——被一条无人调用的 script 字符串提及不再算接线（与规则 4 同源）；
  //   ③ 递归收集到的文件按 basename 与调用形态比对。
  const collectGateFiles = (dir) => {
    const out = [];
    for (const f of readdirSync(dir, { withFileTypes: true })) {
      const p = join(dir, f.name);
      if (f.isDirectory()) out.push(...collectGateFiles(p));
      else if (/^check-.*\.mjs$/.test(f.name)) out.push(p);
    }
    return out;
  };
  const gateFiles = collectGateFiles(scriptsDir);
  if (gateFiles.length === 0) fail('scripts/ 下没有 check-*.mjs，门禁已失效');

  const reachedBodies = [...reached].map((n) => scripts[n] || '').join('\n');
  const wiredNames = new Set();
  for (const m of (workflowRaw + '\n' + reachedBodies + '\n' + preflightRaw).matchAll(
    /check-[A-Za-z0-9_.-]+\.mjs/g
  )) {
    wiredNames.add(m[0]);
  }
  const unwired = gateFiles
    .map((p) => p.slice(scriptsDir.length + 1))
    .filter((rel) => {
      const base = rel.split(/[\\/]/).pop();
      if (workflowRaw.includes(`scripts/${base}`)) return false; // CI 直接调用（路径形态）
      return !wiredNames.has(base);
    });
  if (unwired.length) {
    problems.push(
      `门禁脚本没有任何**可执行接线**（CI 调用形态或被可达脚本链引用——旧「提及即接线」已收紧，R15-H6）= 等于没有：\n    - ` +
        unwired.join('\n    - ')
    );
  }

  const gateTestFiles = gateFiles
    .map((p) => p.slice(scriptsDir.length + 1))
    .filter((rel) => rel.endsWith('.test.mjs'));
  const unwiredGateTests = findUnwiredGateTests(
    gateTestFiles,
    workflowRaw + '\n' + reachedBodies + '\n' + preflightRaw
  );
  if (unwiredGateTests.length) {
    problems.push(
      `门禁夹具文件没有可执行接线（sibling 存在不等于会跑，必须被 package script/可达链/CI/preflight 引用）：\n    - ` +
        unwiredGateTests.join('\n    - ')
    );
  }

  // ── 规则 4：每个 check:* 脚本必须可达（「定义了」≠「有人调」） ──────────────
  // 豁免名单 = **本地/手工入口**，其等价步骤已由 CI 用内联步骤覆盖。
  // 豁免本身是有代价的：「CI 里到底还有没有那一步」如果没人管，某天 CI 删掉它、
  // 这里照样豁免 ⇒ 豁免退化成假绿。所以豁免必须**自带可验证锚点**：
  // ciAnchors 必须是 CI 工作流原文里真实存在的命令串，由规则 5 逐条校验。
  // 🔴 锚点一律用**命令串**，不用行号 —— 早期版本写成 `ci.yml:297` 这类硬编码行号，
  // 只要在它之前插入任何一行就会悄悄过期并指向无关内容（实测已漂到 147 行之外），
  // 那是「信号在骗读者」，比没有锚点更坏。
  const LOCAL_ONLY = new Map([
    // 2026-12-11 更正：本机跑不了聚合链的真因是**单行命令 8733 字符 > Windows cmd
    // 8191 上限**（「命令太长」），不是 corepack 路径问题；corepack 只影响 pnpm 装/启。
    // 聚合链已拆成 part1/part2，本地 entry 仍用这个 runner（它递归展开子链逐条跑）。
    [
      'check:audit-gates:local',
      {
        why: '本地聚合 runner；CI 用 pnpm check:audit-gates',
        ciAnchors: ['pnpm check:audit-gates']
      }
    ],
    // 本地「一把梭」别名；CI 把它的三个组成部分拆成独立步骤，未跑这个别名本身。
    [
      'check:shared',
      {
        why: '本地别名；CI 已内联其三个步骤',
        ciAnchors: [
          'pnpm build:packages',
          'pnpm --filter @aicabinet/shared-rbac test',
          'pnpm check:nav-perms'
        ]
      }
    ]
  ]);

  // （checkScriptNames / reached 闭包已在规则 2 之前计算，此处直接复用）

  const unreachable = checkScriptNames.filter((n) => !reached.has(n) && !LOCAL_ONLY.has(n));
  if (unreachable.length) {
    problems.push(
      `check:* 脚本已定义但**无人调用**（聚合链、CI、以及被调用脚本里都找不到）= 等于没有：\n    - ` +
        unreachable.map((n) => `${n}  (${scripts[n]})`).join('\n    - ')
    );
  }

  // ── 规则 5：豁免条目的 CI 锚点必须真实存在 ────────────────────────────────
  // 豁免 = 「本地专用，等价步骤已在 CI 覆盖」。锚点若在 CI 里消失，该脚本就既没人调、
  // 也无 CI 替代 —— 豁免退化成假绿。逐条在**工作流原文**里查命令串（不是查行号）。
  for (const [name, { why, ciAnchors }] of LOCAL_ONLY) {
    const gone = ciAnchors.filter((a) => !workflowRaw.includes(a));
    if (gone.length) {
      problems.push(
        `豁免 ${name}（${why}）的 CI 替代步骤已不存在（豁免变假绿：要么把步骤补回 CI，要么去掉豁免）：\n    - ` +
          gone.join('\n    - ')
      );
    }
  }

  // ── 规则 3：CI 直接调用的脚本文件必须存在 ─────────────────────────────────
  const missingFiles = new Set();
  // R15-H6：路径段允许子目录（scripts/lib/xxx.mjs 形态此前漏检）
  for (const m of workflowRaw.matchAll(/scripts\/([A-Za-z0-9_./-]+\.(?:mjs|ps1|py|sh))/g)) {
    const rel = join('scripts', m[1]);
    if (!existsSync(join(root, rel.replace(/\\/g, '/')))) {
      missingFiles.add(rel);
    }
  }
  if (missingFiles.size) {
    problems.push(
      `CI 工作流引用了不存在的脚本文件（步骤会直接报 ModulNotFound）：\n    - ` +
        [...missingFiles].join('\n    - ')
    );
  }

  // ── 规则 6 实跑 ──
  // selfTest 识别必须剥注释：本门禁自己的规则注释里就写着「selfTest(」，不剥会自报假覆盖
  // （实测第一版就红在这——注释形态把 check-audit-gates-wiring 自己判成已带夹具）。
  // 子目录门禁按相对路径读源码（旧实现只 join basename：子目录 check-*.mjs 会读错文件或崩）。
  const gateRelByBase = new Map();
  for (const p of gateFiles) {
    const rel = p.slice(scriptsDir.length + 1);
    const base = rel.split(/[\\/]/).pop();
    if (gateRelByBase.has(base) && gateRelByBase.get(base) !== rel) {
      problems.push(
        `门禁 basename 冲突：${gateRelByBase.get(base)} 与 ${rel} 同名，接线判据按 basename 比对会串话，须改名`
      );
    }
    gateRelByBase.set(base, rel);
  }
  const nonTestGateNames = [...gateRelByBase.keys()].filter((n) => !n.endsWith('.test.mjs'));
  const coverage = evaluateFixtureCoverage({
    gateNames: nonTestGateNames,
    registry: fixtureRegistry,
    testExists: (name) => gateRelByBase.has(name) || existsSync(join(scriptsDir, name)),
    sourceOf: (name) =>
      stripJsComments(readFileSync(join(scriptsDir, gateRelByBase.get(name) || name), 'utf8')),
    existsFn: (rel) => existsSync(join(root, rel)),
    executableSources: workflowRaw + '\n' + reachedBodies + '\n' + preflightRaw
  });
  problems.push(...coverage.problems);

  if (problems.length) {
    fail(`\n  ${problems.join('\n  ')}\n`);
  }

  const fixtureCovered = nonTestGateNames.length - coverage.stats.exempt;
  console.log(
    `${TAG} OK：聚合链 ${refs.length} 个引用全部有定义，${gateFiles.length} 个 check-*.mjs 全部已接线，` +
      `CI 引用的脚本文件均存在，${checkScriptNames.length} 个 check:* 脚本中 ${reached.size} 个可达` +
      `${LOCAL_ONLY.size ? `，另 ${LOCAL_ONLY.size} 个豁免本地专用（${[...LOCAL_ONLY.keys()].join(', ')}，CI 锚点均已存在）` : ''}` +
      `；夹具覆盖（S8④）：非测试门禁 ${fixtureCovered}/${nonTestGateNames.length} 带可执行夹具，` +
      `豁免 ${coverage.stats.exempt}/${coverage.stats.maxExempt}（只减不增），` +
      `fixtureMap 未接线债务 ${coverage.stats.fixtureMapDebt}/${coverage.stats.fixtureMapDebtMax}`
  );
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  main();
}
