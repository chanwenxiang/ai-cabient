#!/usr/bin/env node
/**
 * `check-gateway-internal-path-contract.mjs` 的负向用例。
 *
 *   node scripts/check-gateway-internal-path-contract.test.mjs
 */
import {
  evaluate,
  extractGatewayInternalPaths,
  extractTradeMappings
} from './check-gateway-internal-path-contract.mjs';

const TAG = '[check-gateway-internal-path-contract.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// 1) 解析与归一：query 串、路径变量名不同也视为同模板
{
  const callers = extractGatewayInternalPaths(`
    post("/internal/v1/jiangyi/devices/{deviceId}/door-state", null);
    get("/internal/v1/jiangyi/restock-door-closed?deviceId={deviceId}");
    // 注释里的路径不算
    // post("/internal/v1/ghost");
  `);
  assert(callers.includes('/internal/v1/jiangyi/devices/{}/door-state'), '路径变量应归一成 {}');
  assert(callers.includes('/internal/v1/jiangyi/restock-door-closed'), 'query 应剥离');
  assert(!callers.some((p) => p.includes('ghost')), '注释里的路径不得计入');

  const trade = extractTradeMappings(`
    @RequestMapping("/internal/v1/jiangyi")
    public class X {
      @PostMapping("/devices/{id}/door-state") public void a() {}
      @GetMapping("/restock-door-closed") public void b() {}
    }
  `);
  assert(evaluate(callers, trade).length === 0, '同模板路径应全部命中');
  const bare = extractTradeMappings(`
    @RequestMapping("/internal/v1/ops-alerts")
    public class Y { @PostMapping public void c() {} }
  `);
  assert(
    evaluate(['/internal/v1/ops-alerts'], bare).length === 0,
    '无参 @PostMapping 应映射到类级前缀'
  );
}

// 2) 悬空路径必须红（MA-654 本体）
{
  const p = evaluate(
    ['/internal/v1/jiangyi/gather-finish-notify'],
    ['/internal/v1/jiangyi/devices/{}']
  );
  assert(p.length === 1 && p[0].includes('gather-finish-notify'), '悬空路径必须报出');
}

// 3) 路径变量名不一致仍算命中；多余后缀不算
{
  assert(
    evaluate(
      ['/internal/v1/jiangyi/devices/{a}/model-confirmed'],
      ['/internal/v1/jiangyi/devices/{deviceId}/model-confirmed']
    ).length === 0,
    '占位符名不同应视为同一路径模板'
  );
  assert(
    evaluate(['/internal/v1/jiangyi/devices/{id}/extra'], ['/internal/v1/jiangyi/devices/{id}'])
      .length === 1,
    '路径多一段应判悬空'
  );
}

console.log(`${TAG} OK：${checks} 项断言全过`);
