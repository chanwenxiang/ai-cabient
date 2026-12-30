#!/usr/bin/env node
/**
 * `check-scope-gate-coverage.mjs` 的自测：全用**合成夹具**喂纯判据，不依赖真实树的状态。
 *
 *   node scripts/check-scope-gate-coverage.test.mjs
 */
import assert from 'node:assert/strict';
import {
  dimensionParams,
  judgeScopeGate,
  parseJavaFile,
  validateExemptions
} from './check-scope-gate-coverage.mjs';

const TAG = '[check-scope-gate-coverage.test]';
const PATH = 'services/demo/src/main/java/demo/OpsWarehouseController.java';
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
public class OpsWarehouseController {

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
`;

const TAIL = '\n}\n';
const file = (body, path = PATH) => ({ path, source: HEAD + body + TAIL });

/* ① 合规样例：形参带范围维度，方法体调了范围判据 ⇒ 绿 */
check('合规样例（方法体调 requireWarehouseInScope）⇒ 绿', () => {
  const src = file(`    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/close-sheets")
    public ApiResponse<PageResult<SheetDto>> closeSheets(
            HttpServletRequest request,
            @RequestParam(required = false) String warehouseId) {
        Long operatorId = operatorId(request);
        warehouseAdminService.requireWarehouseInScope(operatorId, warehouseId);
        return ApiResponse.ok(sheetService.list(warehouseId));
    }`);
  const v = judgeScopeGate({ files: [src], exemptions: {} });
  assert.equal(v.ok, true, `应判绿，实际：${v.problems.join(' | ')}`);
  assert.equal(v.stats.dimensionMethods, 1);
  assert.equal(v.stats.withScopeCall, 1);
});

/* ② 违规样例：MA-621 形态（身份在 controller 层被丢掉）⇒ 红，且报错点准确 */
check('违规样例（不传 operatorId、不判范围）⇒ 红且点名文件/行/方法', () => {
  const src = file(`    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/close-sheets")
    public ApiResponse<PageResult<SheetDto>> closeSheets(
            HttpServletRequest request,
            @RequestParam(required = false) String warehouseId) {
        return ApiResponse.ok(sheetService.listSheets(warehouseId, 0, 20));
    }`);
  const v = judgeScopeGate({ files: [src], exemptions: {} });
  assert.equal(v.ok, false, '应判红');
  assert.equal(v.problems.length, 1, `应恰好 1 处，实际 ${v.problems.length}`);
  const p = v.problems[0];
  const expectedLine =
    1 + src.source.slice(0, src.source.indexOf('closeSheets(')).split('\n').length - 1;
  assert.ok(
    p.includes(`${PATH}:${expectedLine}`),
    `报错应带文件:行 ${PATH}:${expectedLine}（实际：${p}）`
  );
  assert.ok(p.includes('closeSheets'), '报错应点名方法');
  assert.ok(p.includes('warehouseId'), '报错应点名缺的范围维度');
  assert.ok(p.includes('范围判据'), '报错应说明缺什么');
});

/* ③ 豁免登记生效 ⇒ 绿 + 提示 */
check('豁免登记生效 ⇒ 绿（并打印提示）', () => {
  const src = file(`    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/close-sheets")
    public ApiResponse<PageResult<SheetDto>> closeSheets(
            HttpServletRequest request,
            @RequestParam(required = false) String warehouseId) {
        return ApiResponse.ok(sheetService.listSheets(warehouseId, 0, 20));
    }`);
  const v = judgeScopeGate({
    files: [src],
    exemptions: { [`${PATH}::closeSheets`]: { why: '夹具：service 层已下推范围' } }
  });
  assert.equal(v.ok, true, `登记后应绿，实际：${v.problems.join(' | ')}`);
  assert.equal(v.stats.exempted, 1);
  assert.ok(
    v.hints.some((h) => h.includes('按登记豁免')),
    '应打印豁免提示'
  );
});

/* ④ 条目漂移（登记的方法已不存在）⇒ 红 */
check('豁免条目漂移（方法已不在源码）⇒ 红', () => {
  const src = file(`    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/list")
    public ApiResponse<List<WarehouseDto>> warehouses(HttpServletRequest request) {
        return ApiResponse.ok(warehouseAdminService.list(operatorId(request)));
    }`);
  const v = judgeScopeGate({
    files: [src],
    exemptions: { [`${PATH}::closeSheets`]: { why: '夹具：过期条目' } }
  });
  assert.equal(v.ok, false, '漂移应判红');
  assert.ok(v.problems.some((p) => p.includes('漂移') && p.includes('closeSheets')));
});

/* ⑤ 私有方法递归：范围判据在本文件私有方法里 ⇒ 绿 */
check('范围判据在本文件私有方法里（递归生效）⇒ 绿', () => {
  const src = file(`    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/close-sheets/{closeId}")
    public ApiResponse<SheetDto> detail(
            HttpServletRequest request,
            @PathVariable Long closeId,
            @RequestParam String warehouseId) {
        requireInScope(operatorId(request), warehouseId);
        return ApiResponse.ok(sheetService.getSheet(closeId));
    }

    private void requireInScope(Long operatorId, String warehouseId) {
        warehouseAdminService.requireWarehouseInScope(operatorId, warehouseId);
    }`);
  const v = judgeScopeGate({ files: [src], exemptions: {} });
  assert.equal(v.ok, true, `应判绿，实际：${v.problems.join(' | ')}`);
});

/* ⑥ 身份已下传 service（既有约定）⇒ 不判红 */
check('身份已下传 service（operatorId 交给下游）⇒ 绿', () => {
  const src = file(`    @RequiresPermissions("ops:merchant-withdraw:list")
    @GetMapping("/merchant-fee-ledgers")
    public ApiResponse<List<Ledger>> list(
            HttpServletRequest request,
            @RequestParam(required = false) String merchantId) {
        return ApiResponse.ok(feeLedgerService.list(operatorId(request), merchantId));
    }`);
  const v = judgeScopeGate({ files: [src], exemptions: {} });
  assert.equal(v.ok, true, `应判绿，实际：${v.problems.join(' | ')}`);
  assert.equal(v.stats.delegated, 1);
});

/* ⑦ 运营后台 {deviceId} 路径变量由 OpsDeviceScopeInterceptor 兜底 ⇒ 不判红 */
check('路径变量 {deviceId} + /api/v2/ops 前缀（拦截器兜底）⇒ 绿', () => {
  const src = file(`    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi")
    public ApiResponse<BindingDto> view(@PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(onboardingService.findByDeviceId(deviceId));
    }`);
  const v = judgeScopeGate({ files: [src], exemptions: {} });
  assert.equal(v.ok, true, `应判绿，实际：${v.problems.join(' | ')}`);
  assert.equal(v.stats.interceptorCovered, 1);
});

/* ⑧ 无范围维度形参（只读详情）⇒ 只提示不判红 */
check('无范围维度形参（只读详情）⇒ 绿', () => {
  const src = file(`    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/close-sheets/{closeId}")
    public ApiResponse<SheetDto> detail(HttpServletRequest request, @PathVariable Long closeId) {
        return ApiResponse.ok(sheetService.getSheet(closeId));
    }`);
  const v = judgeScopeGate({ files: [src], exemptions: {} });
  assert.equal(v.ok, true, `应判绿，实际：${v.problems.join(' | ')}`);
  assert.equal(v.stats.dimensionMethods, 0);
});

/* ⑨ 消费者端控制器（无权限码体系）⇒ 整类不判 */
check('消费者端控制器（无 @RequiresPermissions）⇒ 绿', () => {
  const src = {
    path: 'services/demo/src/main/java/demo/DeviceController.java',
    source: `package demo;

@RestController
@RequestMapping("/api/v2/devices")
public class DeviceController {
    @GetMapping("/{deviceId}/status")
    public ApiResponse<StatusDto> status(@PathVariable String deviceId) {
        return ApiResponse.ok(validationService.getDeviceStatus(deviceId));
    }
}
`
  };
  const v = judgeScopeGate({ files: [src], exemptions: {} });
  assert.equal(v.ok, true, `应判绿，实际：${v.problems.join(' | ')}`);
  assert.equal(v.stats.dimensionMethods, 0);
});

/* ⑩ 显式命名的 @RequestParam 也算范围维度 ⇒ 红 */
check('@RequestParam(name = "deviceId") 显式命名 ⇒ 红', () => {
  const src = file(`    @RequiresPermissions("ops:device:list")
    @GetMapping("/device-ops/events")
    public ApiResponse<PageResult<EventDto>> events(
            HttpServletRequest request,
            @RequestParam(name = "deviceId", required = false) String dev) {
        return ApiResponse.ok(gapService.listEvents(dev));
    }`);
  const v = judgeScopeGate({ files: [src], exemptions: {} });
  assert.equal(v.ok, false, '应判红');
  assert.ok(v.problems[0].includes('deviceId'));
});

/* ⑪ 未带 @RequestParam/@PathVariable 的同名字段不算（判据窄）⇒ 绿 */
check('形参未带请求注解 ⇒ 不进判定面', () => {
  const src = file(`    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/list")
    public ApiResponse<List<WarehouseDto>> warehouses(String warehouseId) {
        return ApiResponse.ok(warehouseService.list(warehouseId));
    }`);
  const v = judgeScopeGate({ files: [src], exemptions: {} });
  assert.equal(v.ok, true, `应判绿，实际：${v.problems.join(' | ')}`);
  assert.equal(v.stats.dimensionMethods, 0);
});

/* ⑫ fail-closed：花括号不配平 ⇒ 红 */
check('fail-closed：花括号不配平 ⇒ 红', () => {
  const src = file(`    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/list")
    public ApiResponse<List<WarehouseDto>> warehouses(HttpServletRequest request) {
        return ApiResponse.ok(warehouseService.list(operatorId(request)));
    `);
  const v = judgeScopeGate({ files: [src], exemptions: {} });
  assert.equal(v.ok, false);
  assert.ok(v.problems.some((p) => p.includes('花括号不配平')));
});

/* ⑬ fail-closed：一个方法都解析不出来 ⇒ 红 */
check('fail-closed：解析出 0 个方法 ⇒ 红', () => {
  const v = judgeScopeGate({
    files: [{ path: PATH, source: 'package demo;\npublic class Empty {\n}\n' }],
    exemptions: {}
  });
  assert.equal(v.ok, false);
  assert.ok(v.problems.some((p) => p.includes('解析退化')));
});

/* ⑭ fail-closed：豁免表形状不对 ⇒ 红 */
check('fail-closed：豁免表不是对象 / 缺 why ⇒ 红', () => {
  assert.equal(validateExemptions([]).length > 0, true);
  assert.equal(validateExemptions({ 'a::b': {} }).length > 0, true);
  const src = file(`    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/list")
    public ApiResponse<List<WarehouseDto>> warehouses(HttpServletRequest request) {
        return ApiResponse.ok(warehouseAdminService.list(operatorId(request)));
    }`);
  const v = judgeScopeGate({ files: [src], exemptions: [] });
  assert.equal(v.ok, false);
});

/* ⑮ 解析器回归：无参注解后面紧跟另一个注解时，方法不能被静默跳过 */
check('解析器回归：@GetMapping 后跟 @RequiresPermissions 仍能解析出方法', () => {
  const parsed = parseJavaFile(
    HEAD +
      `    @GetMapping
    @RequiresPermissions("ops:warehouse:list")
    public ApiResponse<List<WarehouseDto>> warehouses(HttpServletRequest request) {
        return ApiResponse.ok(warehouseAdminService.list(operatorId(request)));
    }` +
      TAIL
  );
  assert.equal(parsed.balanced, true);
  assert.equal(parsed.methods.length, 2, `应解析出 2 个方法（operatorId + warehouses）`);
  const m = parsed.methods.find((x) => x.name === 'warehouses');
  assert.ok(m, 'warehouses 必须被解析出来');
  assert.equal(m.visibility, 'public');
  assert.deepEqual(dimensionParams(m.params, m.paramsFully), []);
});

// 2026-12-30 gate-root-env-ban 负向：旧 SCOPE_GATE_ROOT 指空树 + 降锚点 env 不得洗绿
{
  const { runAsync } = await import('./lib/async-spawn.mjs');
  const { dirname, join, resolve } = await import('node:path');
  const { fileURLToPath } = await import('node:url');
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  const envR = await runAsync(
    process.execPath,
    [join(root, 'scripts', 'check-scope-gate-coverage.mjs')],
    {
      env: {
        ...process.env,
        SCOPE_GATE_ROOT: join(root, '__decoy_missing__'),
        SCOPE_GATE_EXEMPTIONS: join(root, '__decoy_missing__.json'),
        SCOPE_GATE_MIN_CONTROLLERS: '0',
        SCOPE_GATE_MIN_METHODS: '0'
      }
    }
  );
  assert.equal(
    envR.status,
    0,
    `旧 SCOPE_GATE_ROOT 改根不得生效（应仍绿）：${(envR.stderr || '').slice(-200)}`
  );
}

console.log(
  `${TAG} OK（${checks} 例：合规绿 / 违规红且报错点准确 / 豁免生效 / 漂移红 / 递归 / 拦截器兜底 / fail-closed）`
);
