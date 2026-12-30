#!/usr/bin/env node
/**
 * `check-unsafe-html-sql-injection.mjs` 的负向夹具（第13轮）。
 * 沙箱内造最小扫描面（门禁复制进沙箱 scripts/ 后 spawn，扫描根=沙箱；
 * 转义锚点在沙箱内摆同路径干净桩同口径判，2026-12-30 gate-root-env-ban）：
 *  A 干净前端/后端 → 绿（且扫描计数非零，防空扫假绿的下限逻辑另由 C 覆盖）
 *  B v-html / innerHTML 赋值 / mapper XML ${} / Java SQL 行 ${} → 逐个红
 *  C 扫描面塌陷（文件数低于下限）→ 红
 *  D @Value("${...}") 合法占位符 → 不误报
 *
 *   node scripts/check-unsafe-html-sql-injection.test.mjs
 */
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { runAsync } from './lib/async-spawn.mjs';

const ROOT = process.cwd();
const sandbox = fs.mkdtempSync(path.join(os.tmpdir(), 'aicabinet-injection-gate-'));
// 门禁本体复制进沙箱 scripts/ 后 spawn 副本（副本仓根即沙箱）
const script = path.join(sandbox, 'scripts/check-unsafe-html-sql-injection.mjs');
fs.mkdirSync(path.dirname(script), { recursive: true });
fs.copyFileSync(path.join(ROOT, 'scripts/check-unsafe-html-sql-injection.mjs'), script);

function write(rel, content) {
  const abs = path.join(sandbox, rel);
  fs.mkdirSync(path.dirname(abs), { recursive: true });
  fs.writeFileSync(abs, content, 'utf8');
  return abs;
}

// 最小扫描面：前端/后端各凑满下限 100 个干净文件
for (let i = 0; i < 100; i++) {
  write(`clients/admin-vue/src/views/Probe${i}.vue`, '<template><div>{{ title }}</div></template>');
  write(
    `services/trade-service/src/main/java/com/x/Probe${i}.java`,
    'class Probe { @Value("${app.name}") String name; }'
  );
}
write(
  'services/trade-service/src/main/resources/mapper/ProbeMapper.xml',
  '<mapper><select id="q">SELECT * FROM t WHERE id = #{id}</select></mapper>'
);
// 转义锚点桩（门禁恒查锚点，沙箱内摆同路径干净文件，判据同口径）
write(
  'clients/admin-vue/src/utils/echarts.ts',
  'export const fmt = (q) => escapeChartHtml(q.name);'
);
write(
  'clients/admin-vue/src/views/dashboard/BigScreenView.vue',
  '<template><div /></template><script>const x = escapeHtml(m.p.deviceName);</script>'
);

let checks = 0;
async function runGate() {
  const r = await runAsync(process.execPath, [script], { cwd: ROOT });
  checks++;
  return { exit: r.status ?? 1, out: (r.stdout || '') + (r.stderr || '') };
}

try {
  // A：干净面（含 @Value 占位符 D）→ 绿
  let r = await runGate();
  if (r.exit !== 0) throw new Error(`干净扫描面应绿，exit=${r.exit}\n${r.out}`);
  // 100 探针 + 2 锚点桩（echarts.ts / BigScreenView.vue）= 102
  if (!/前端 102 文件/.test(r.out)) throw new Error(`应真扫到 102 个前端文件：${r.out}`);
  checks++;

  // B1：v-html → 红
  const probeVue = write(
    'clients/admin-vue/src/views/Probe0.vue',
    '<template><div v-html="content" /></template>'
  );
  r = await runGate();
  if (r.exit !== 1 || !/v-html/.test(r.out)) throw new Error(`v-html 应红：${r.out}`);
  fs.writeFileSync(probeVue, '<template><div>{{ content }}</div></template>', 'utf8');

  // B2：innerHTML 赋值 → 红
  const probeTs = write('clients/admin-vue/src/utils/probe.ts', 'el.innerHTML = userText;');
  r = await runGate();
  if (r.exit !== 1 || !/innerHTML-assign/.test(r.out)) {
    throw new Error(`innerHTML 赋值应红：${r.out}`);
  }
  if (fs.existsSync(probeTs)) fs.renameSync(probeTs, `${probeTs}.aside-1`);

  // B3：mapper XML ${} → 红
  const probeXml = write(
    'services/trade-service/src/main/resources/mapper/ProbeMapper.xml',
    '<mapper><select id="q">SELECT * FROM t ORDER BY ${sort}</select></mapper>'
  );
  r = await runGate();
  if (r.exit !== 1 || !/mybatis-dollar-brace/.test(r.out)) {
    throw new Error(`mapper XML \${} 应红：${r.out}`);
  }
  fs.writeFileSync(
    probeXml,
    '<mapper><select id="q">SELECT * FROM t WHERE id = #{id}</select></mapper>',
    'utf8'
  );

  // B4：Java SQL 行 ${} → 红
  const probeJava = write(
    'services/trade-service/src/main/java/com/x/Probe0.java',
    'class Probe { @Select("SELECT * FROM t WHERE name = \'${name}\'") void q(); }'
  );
  r = await runGate();
  if (r.exit !== 1 || !/mybatis-dollar-brace/.test(r.out)) {
    throw new Error(`Java SQL \${} 应红：${r.out}`);
  }
  if (fs.existsSync(probeJava)) fs.renameSync(probeJava, `${probeJava}.aside-2`);

  // C：扫描面塌陷 → 红（删掉大半前端文件后下限守卫触发）
  for (let i = 1; i < 60; i++) {
    const probePath = path.join(sandbox, `clients/admin-vue/src/views/Probe${i}.vue`);
    if (fs.existsSync(probePath)) fs.renameSync(probePath, `${probePath}.aside-${i}`);
  }
  r = await runGate();
  if (r.exit !== 1 || !/扫描面塌陷/.test(r.out)) {
    throw new Error(`扫描面塌陷应红：${r.out}`);
  }

  // 锚点：真实文件转义约定在位（与门禁正文同口径，此处静态钉住防夹具绕过）
  const echarts = fs.readFileSync(
    path.join(ROOT, 'clients/admin-vue/src/utils/echarts.ts'),
    'utf8'
  );
  if (!/escapeChartHtml\(q\.name/.test(echarts)) {
    throw new Error('echarts donut tooltip 必须经 escapeChartHtml 转义标签');
  }
  checks++;

  // 2026-12-29 锚点：CabinetMonthlyPnlMapper 的 ${alias} 豁免必须仍逐行命中 ALLOWLIST
  // （alias 由 <include><property name="alias" value="o|s|b|w|t|d"/> 静态传入，非用户输入；
  //  设备集合走 <foreach> #{item} 绑定。改行文本若破了 allowlist pattern 须同步更新）
  const pnlMapper = fs.readFileSync(
    path.join(ROOT, 'services/trade-service/src/main/resources/mapper/CabinetMonthlyPnlMapper.xml'),
    'utf8'
  );
  if (!/AND \$\{alias\}\.device_id IN/.test(pnlMapper)) {
    throw new Error('CabinetMonthlyPnlMapper ${alias} 行已变——须同步 ALLOWLIST.pattern 或改写 SQL');
  }
  checks++;
} finally {
  try {
    fs.rmSync(sandbox, { recursive: true, force: true });
  } catch (e) {
    console.warn(
      `[check-unsafe-html-sql-injection.test] WARN 沙箱清理失败（best-effort，不改变已定版结果）：${sandbox}（${e?.message ?? e}）`
    );
  }
}

console.log(
  `[check-unsafe-html-sql-injection.test] OK：${checks} 例（干净绿/v-html 红/innerHTML 红/XML \${} 红/Java \${} 红/塌陷红/锚点）`
);
