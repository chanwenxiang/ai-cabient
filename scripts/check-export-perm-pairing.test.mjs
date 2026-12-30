#!/usr/bin/env node
/**
 * `check-export-perm-pairing.mjs` 的自测：全用**合成夹具**喂纯判据，不依赖真实树的状态。
 *
 *   node scripts/check-export-perm-pairing.test.mjs
 */
import assert from 'node:assert/strict';
import { parseJavaFile } from './check-scope-gate-coverage.mjs';
import {
  collectPermissionCodes,
  isExportEndpoint,
  judgeExportPairing,
  parseRegistry
} from './check-export-perm-pairing.mjs';

const TAG = '[check-export-perm-pairing.test]';
const PATH = 'services/demo/src/main/java/demo/OpsRiskController.java';
const KEY = `${PATH}::exportRiskEvents`;
let checks = 0;

function check(name, fn) {
  fn();
  checks += 1;
  console.log(`  ✓ ${name}`);
}

const HEAD = `package demo;

import com.aicabinet.trade.auth.RequiresPermissions;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v2/ops/admin")
public class OpsRiskController {

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
`;

const TAIL = '\n}\n';
const file = (body) => ({ path: PATH, source: HEAD + body + TAIL });

const DUAL = `    @RequiresPermissions(value = {"ops:risk:export", "ops:risk:list"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/risk/events/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportRiskEvents(HttpServletRequest request) {
        byte[] csv = csvExportService.exportRiskEventsCsv(operatorId(request));
        return ResponseEntity.ok().body(csv);
    }`;

const EXPORT_ONLY = `    @RequiresPermissions("ops:risk:export")
    @GetMapping(value = "/risk/events/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportRiskEvents(HttpServletRequest request) {
        byte[] csv = csvExportService.exportRiskEventsCsv(operatorId(request));
        return ResponseEntity.ok().body(csv);
    }`;

/* ① 合规样例：双码 AND + 登记 listCodes ⇒ 绿 */
check('合规样例（双码 AND + 登记列表码）⇒ 绿', () => {
  const v = judgeExportPairing({
    files: [file(DUAL)],
    registry: { [KEY]: { listCodes: ['ops:risk:list'], why: '夹具：MA-624 已修' } }
  });
  assert.equal(v.ok, true, `应判绿，实际：${v.problems.join(' | ')}`);
  assert.equal(v.stats.exportEndpoints, 1);
  assert.equal(v.stats.registered, 1);
});

/* ② 违规样例：未登记 ⇒ 红，且报错点准确 */
check('违规样例（只查导出码且未登记）⇒ 红且点名文件/行/方法', () => {
  const src = file(EXPORT_ONLY);
  const v = judgeExportPairing({ files: [src], registry: {} });
  assert.equal(v.ok, false, '应判红');
  assert.equal(v.problems.length, 1, `应恰好 1 处，实际 ${v.problems.length}`);
  const p = v.problems[0];
  const expectedLine =
    1 + src.source.slice(0, src.source.indexOf('exportRiskEvents(')).split('\n').length - 1;
  assert.ok(p.includes(`${PATH}:${expectedLine}`), `报错应带文件:行（实际：${p}）`);
  assert.ok(p.includes('exportRiskEvents'), '报错应点名方法');
  assert.ok(p.includes('未登记应配对的列表码'), '报错应说明缺什么');
  assert.ok(p.includes('ops:risk:export'), '报错应带出该端点的权限集合');
});

/* ③ 登记了但端点权限集合里没有列表码 ⇒ 红，点名缺的码 */
check('登记了列表码但端点没带 ⇒ 红并点名缺哪个码', () => {
  const v = judgeExportPairing({
    files: [file(EXPORT_ONLY)],
    registry: { [KEY]: { listCodes: ['ops:risk:list'], why: '夹具' } }
  });
  assert.equal(v.ok, false, '应判红');
  assert.ok(v.problems[0].includes('缺列表码 [ops:risk:list]'), `实际：${v.problems[0]}`);
});

/* ④ 方法体 / 本文件私有方法里的 requirePermission 字面量计入权限集合 ⇒ 绿 */
check('本文件私有方法里的 requirePermission 字面量计入 ⇒ 绿', () => {
  const src = file(`    @RequiresPermissions("ops:risk:export")
    @GetMapping(value = "/risk/events/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportRiskEvents(HttpServletRequest request) {
        requireBoth(operatorId(request));
        return ResponseEntity.ok().body(new byte[0]);
    }

    private void requireBoth(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:risk:export");
        permissionService.requirePermission(operatorId, "ops:risk:list");
    }`);
  const v = judgeExportPairing({
    files: [src],
    registry: { [KEY]: { listCodes: ['ops:risk:list'], why: '夹具' } }
  });
  assert.equal(v.ok, true, `应判绿，实际：${v.problems.join(' | ')}`);
});

/* ⑤ exemptions 登记生效 ⇒ 绿 + 提示 */
check('exemptions 登记生效 ⇒ 绿（并打印提示）', () => {
  const v = judgeExportPairing({
    files: [file(EXPORT_ONLY)],
    registry: { exemptions: { [KEY]: { why: '夹具：导出的是与列表无关的独立资源' } } }
  });
  assert.equal(v.ok, true, `应判绿，实际：${v.problems.join(' | ')}`);
  assert.equal(v.stats.exempted, 1);
  assert.ok(v.hints.some((h) => h.includes('按 exemptions 登记放行')));
});

/* ⑥ 条目漂移（登记的端点已不是导出端点）⇒ 红 */
check('登记条目漂移 ⇒ 红', () => {
  const src = file(`    @RequiresPermissions("ops:risk:list")
    @GetMapping("/risk/events")
    public ApiResponse<PageResult<RiskEventDto>> riskEvents(HttpServletRequest request) {
        return ApiResponse.ok(service.list(operatorId(request)));
    }`);
  const v = judgeExportPairing({
    files: [src],
    registry: { [KEY]: { listCodes: ['ops:risk:list'], why: '夹具：过期条目' } }
  });
  assert.equal(v.ok, false, '漂移应判红');
  assert.ok(v.problems.some((p) => p.includes('登记条目漂移') && p.includes('exportRiskEvents')));
});

/* ⑦ 登记表形状非法 ⇒ 红（fail-closed） */
check('登记表形状非法（非对象 / listCodes 空 / 缺 why / 键格式错）⇒ 红', () => {
  assert.ok(parseRegistry([]).problems.length > 0);
  assert.ok(parseRegistry({ [KEY]: { listCodes: [], why: 'x' } }).problems.length > 0);
  assert.ok(parseRegistry({ [KEY]: { listCodes: ['ops:risk:list'] } }).problems.length > 0);
  assert.ok(parseRegistry({ 'bad-key': { listCodes: ['a'], why: 'x' } }).problems.length > 0);
  const v = judgeExportPairing({ files: [file(DUAL)], registry: [] });
  assert.equal(v.ok, false);
});

/* ⑧ 配对与豁免同时登记 ⇒ 红（防静默放行） */
check('同一条目既配对又豁免 ⇒ 红', () => {
  const v = judgeExportPairing({
    files: [file(DUAL)],
    registry: {
      [KEY]: { listCodes: ['ops:risk:list'], why: '夹具' },
      exemptions: { [KEY]: { why: '夹具' } }
    }
  });
  assert.equal(v.ok, false);
  assert.ok(v.problems.some((p) => p.includes('登记冲突')));
});

/* ⑨ fail-closed：解析失败 / 0 方法 / 0 导出端点 ⇒ 红 */
check('fail-closed：花括号不配平 / 0 方法 / 0 导出端点 ⇒ 红', () => {
  const unbalanced = judgeExportPairing({
    files: [{ path: PATH, source: HEAD + EXPORT_ONLY }],
    registry: { [KEY]: { listCodes: ['ops:risk:list'], why: '夹具' } }
  });
  assert.equal(unbalanced.ok, false);
  assert.ok(unbalanced.problems.some((p) => p.includes('花括号不配平')));

  const noMethods = judgeExportPairing({
    files: [{ path: PATH, source: 'package demo;\npublic class Empty {\n}\n' }],
    registry: {}
  });
  assert.equal(noMethods.ok, false);
  assert.ok(noMethods.problems.some((p) => p.includes('解析退化')));

  const noExport = judgeExportPairing({
    files: [
      file(`    @RequiresPermissions("ops:risk:list")
    @GetMapping("/risk/events")
    public ApiResponse<PageResult<RiskEventDto>> riskEvents(HttpServletRequest request) {
        return ApiResponse.ok(service.list(operatorId(request)));
    }`)
    ],
    registry: {}
  });
  assert.equal(noExport.ok, false);
  assert.ok(noExport.problems.some((p) => p.includes('一个导出端点都没扫到')));
});

/* ⑩ 回归：限定调用（x.foo(...)）不得把本文件同名方法的权限码算进来 */
check('回归：限定调用不串码（不因本文件同名方法而假绿）', () => {
  const src = file(`    @RequiresPermissions("ops:risk:export")
    @GetMapping(value = "/risk/events/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportRiskEvents(HttpServletRequest request) {
        return ResponseEntity.ok().body(helper.riskEvents(operatorId(request)));
    }

    @RequiresPermissions("ops:risk:list")
    @GetMapping("/risk/events")
    public ApiResponse<PageResult<RiskEventDto>> riskEvents(HttpServletRequest request) {
        return ApiResponse.ok(service.list(operatorId(request)));
    }`);
  const parsed = parseJavaFile(src.source);
  const byName = new Map(parsed.methods.map((m) => [m.name, m]));
  const exp = parsed.methods.find((m) => m.name === 'exportRiskEvents');
  const codes = collectPermissionCodes(exp, byName);
  assert.equal(
    codes.includes('ops:risk:list'),
    false,
    `限定调用 helper.riskEvents(...) 不应把本文件 riskEvents 的注解码算进来（实际：${codes.join(', ')}）`
  );
  const v = judgeExportPairing({
    files: [src],
    registry: { [KEY]: { listCodes: ['ops:risk:list'], why: '夹具' } }
  });
  assert.equal(v.ok, false, '应判红（权限集合里确实没有列表码）');
});

/* ⑪ 识别面：方法名不含 export 但路径含 export 也算导出端点；非导出端点不进判定面 */
check('识别面：路径含 export 也算；非导出端点不进判定面', () => {
  const parsed = parseJavaFile(
    HEAD +
      `    @RequiresPermissions("ops:sales-report:list")
    @GetMapping(value = "/sales-reports/export", produces = "text/csv")
    public ResponseEntity<byte[]> salesReportsExport(HttpServletRequest request) {
        return ResponseEntity.ok().body(new byte[0]);
    }

    @RequiresPermissions("ops:sales-report:list")
    @GetMapping("/sales-reports")
    public ApiResponse<SalesReportPageDto> salesReports(HttpServletRequest request) {
        return ApiResponse.ok(service.page(operatorId(request)));
    }` +
      TAIL
  );
  const byName = new Map(parsed.methods.map((m) => [m.name, m]));
  assert.equal(isExportEndpoint(byName.get('salesReportsExport')), true);
  assert.equal(isExportEndpoint(byName.get('salesReports')), false);
  assert.equal(isExportEndpoint(byName.get('operatorId')), false, '无映射注解的不是端点');

  const v = judgeExportPairing({
    files: [
      file(`    @RequiresPermissions("ops:sales-report:list")
    @GetMapping(value = "/sales-reports/export", produces = "text/csv")
    public ResponseEntity<byte[]> salesReportsExport(HttpServletRequest request) {
        return ResponseEntity.ok().body(new byte[0]);
    }

    @RequiresPermissions("ops:sales-report:list")
    @GetMapping("/sales-reports")
    public ApiResponse<SalesReportPageDto> salesReports(HttpServletRequest request) {
        return ApiResponse.ok(service.page(operatorId(request)));
    }`)
    ],
    registry: {
      [`${PATH}::salesReportsExport`]: {
        listCodes: ['ops:sales-report:list'],
        why: '夹具：导出端点本身就挂在列表码上'
      }
    }
  });
  assert.equal(v.ok, true, `应判绿，实际：${v.problems.join(' | ')}`);
  assert.equal(v.stats.exportEndpoints, 1, '只应把 1 个导出端点计入判定面');
});

// 2026-12-30 gate-root-env-ban 负向：旧 EXPORT_PERM_ROOT 指空树 + 降锚点 env 不得洗绿
{
  const { runAsync } = await import('./lib/async-spawn.mjs');
  const { dirname, join, resolve } = await import('node:path');
  const { fileURLToPath } = await import('node:url');
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  const envR = await runAsync(
    process.execPath,
    [join(root, 'scripts', 'check-export-perm-pairing.mjs')],
    {
      env: {
        ...process.env,
        EXPORT_PERM_ROOT: join(root, '__decoy_missing__'),
        EXPORT_PERM_MIN_CONTROLLERS: '0',
        EXPORT_PERM_MIN_ENDPOINTS: '0'
      }
    }
  );
  assert.equal(
    envR.status,
    0,
    `旧 EXPORT_PERM_ROOT 改根不得生效（应仍绿）：${(envR.stderr || '').slice(-200)}`
  );
}

console.log(
  `${TAG} OK（${checks} 例：合规绿 / 未登记红且报错点准确 / 缺码红 / 豁免生效 / 漂移红 / ` +
    `形状非法红 / fail-closed / 回归）`
);
