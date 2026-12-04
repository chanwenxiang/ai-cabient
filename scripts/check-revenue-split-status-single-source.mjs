#!/usr/bin/env node
/**
 * 分账收益口径「单一事实源」门禁（P1-38 的防复发装置，教训 #326 第三例）。
 *
 * 背景：`order_revenue_split` 冲正（全额退款）只把 `status` 改成 `VOIDED`、**金额列保留原值**
 * （`RevenueSplitService#doVoidSplitOnFullRefund`：改状态前先 hold 原金额生成调整单，MA-487）。
 * 于是任何一条漏排冲正行的 `SUM(merchant_cents)` 都会把已退给用户的钱继续算成商户收益——
 * 隔离环境实测：无过滤 1050 分 vs 结算单 550 分，**虚高 500 = 两张全额退款单**。
 *
 * 本门禁做三件事：
 *   1. **banned 形态**：`OrderRevenueSplitMapper.xml` 里不允许再出现「不带状态谓词的收益合计」
 *      （id 以 `sum` 开头 + 语句含 `merchant_cents` ⇒ 必须出现 `status` 谓词）。
 *   2. **入口已下线**：`sumMerchantCentsByMerchantIdIn` / `sumMerchantCentsByMerchantIdInSince`
 *      这两个历史上不带状态集的入口，接口与 XML 都必须已删除（删口径必须删入口，铁律 62）。
 *   3. **单一事实源真的被用**：`RevenueSplitStatuses.EARNED` 必须存在，不得含冲正/失败/待定态，
 *      必须含已产生分成的态；且 `MerchantWorkbenchQueryService` 必须通过它取口径，
 *      不允许再出现「直接查全量 merchant_cents」的调用。
 *
 *   node scripts/check-revenue-split-status-single-source.mjs
 *   node scripts/check-revenue-split-status-single-source.mjs --self-test   # 反向用例：故意喂坏样本必须报红
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-revenue-split-status-single-source]';

const XML_PATH = 'services/trade-service/src/main/resources/mapper/OrderRevenueSplitMapper.xml';
const CONST_PATH =
  'services/trade-service/src/main/java/com/aicabinet/trade/domain/RevenueSplitStatuses.java';
const WORKBENCH_PATH =
  'services/trade-service/src/main/java/com/aicabinet/trade/service/MerchantWorkbenchQueryService.java';

const BANNED_XML_IDS = ['sumMerchantCentsByMerchantIdIn', 'sumMerchantCentsByMerchantIdInSince'];
const BANNED_CALLS = ['sumMerchantCentsByMerchantIdIn(', 'sumMerchantCentsByMerchantIdInSince('];
const MUST_EXCLUDE = ['VOIDED', 'REVERSED', 'FAILED', 'WECHAT_FAILED', 'PENDING'];
const MUST_INCLUDE = ['ACCRUED', 'LEDGER_ONLY', 'WECHAT_SUBMITTED', 'SUCCESS', 'SETTLED'];

/** 抽出 XML 里所有 <select id="..">…</select> 块。 */
function selectBlocks(xml) {
  const out = [];
  const re = /<select\s+id="([^"]+)"[\s\S]*?<\/select>/g;
  let m;
  while ((m = re.exec(xml)) !== null) out.push({ id: m[1], body: m[0] });
  return out;
}

/** 规则 1：sum* 且含 merchant_cents 的语句必须有 status 谓词。 */
export function violationsOfBlocks(xml) {
  const bad = [];
  for (const { id, body } of selectBlocks(xml)) {
    if (!id.startsWith('sum')) continue;
    if (!/merchant_cents/.test(body)) continue;
    if (!/\bstatus\b/.test(body))
      bad.push(`select id="${id}" 含 merchant_cents 聚合但没有 status 谓词`);
  }
  return bad;
}

export function runChecks({ xml, constSrc, workbench }) {
  const problems = [];

  // 规则 2：历史入口必须已下线
  for (const id of BANNED_XML_IDS) {
    if (new RegExp(`<select\\s+id="${id}"`).test(xml)) {
      problems.push(`XML 仍存在不带状态集的历史入口 id="${id}"（应已删除）`);
    }
  }

  // 规则 1
  problems.push(...violationsOfBlocks(xml));

  // 规则 3a：常量类存在且口径正确
  if (!constSrc) {
    problems.push(`缺少单一事实源 ${CONST_PATH}`);
  } else {
    const earnedBlock = constSrc.match(/EARNED\s*=\s*List\.of\(([\s\S]*?)\)/);
    if (!earnedBlock) {
      problems.push('RevenueSplitStatuses.EARNED 未找到');
    } else {
      const body = earnedBlock[1];
      for (const s of MUST_EXCLUDE) {
        if (new RegExp(`"${s}"`).test(body))
          problems.push(`EARNED 不得包含 ${s}（冲正/失败/未成立态会计入虚高收益）`);
      }
      for (const s of MUST_INCLUDE) {
        if (!new RegExp(`"${s}"`).test(body) && !new RegExp(`\\b${s}\\b`).test(body)) {
          problems.push(`EARNED 缺少 ${s}（已产生分成的状态必须计入收益）`);
        }
      }
    }
  }

  // 规则 3b：调用方必须走单一事实源，且不得再调历史入口
  if (!workbench) {
    problems.push(`缺少 ${WORKBENCH_PATH}`);
  } else {
    if (!/RevenueSplitStatuses\.EARNED/.test(workbench)) {
      problems.push('MerchantWorkbenchQueryService 未使用 RevenueSplitStatuses.EARNED');
    }
    for (const call of BANNED_CALLS) {
      // 允许出现于注释里（下线说明），只拦真实调用：排除以 // 或 * 开头的行
      const realCall = workbench
        .split('\n')
        .filter((line) => !/^\s*(\/\/|\*|\/\*)/.test(line))
        .some((line) => line.includes(call));
      if (realCall) problems.push(`MerchantWorkbenchQueryService 仍在调用已下线的 ${call}）`);
    }
  }

  return problems;
}

function main() {
  const read = (p) => (existsSync(join(root, p)) ? readFileSync(join(root, p), 'utf8') : '');
  const inputs = {
    xml: read(XML_PATH),
    constSrc: read(CONST_PATH),
    workbench: read(WORKBENCH_PATH)
  };

  if (!inputs.xml) {
    console.error(`${TAG} 找不到 ${XML_PATH}`);
    process.exit(1);
  }

  const problems = runChecks(inputs);

  if (process.argv.includes('--self-test')) {
    // 反向用例：坏样本必须被抓到，否则门禁本身是假绿。
    const badXml = `<mapper>
  <select id="sumMerchantCentsByMerchantIdInAndStatusInSince" resultType="long">
    SELECT COALESCE(SUM(s.merchant_cents), 0) FROM order_revenue_split s WHERE s.merchant_id IN (1)
  </select>
  <select id="sumMerchantCentsByMerchantIdIn" resultType="long">
    SELECT COALESCE(SUM(s.merchant_cents), 0) FROM order_revenue_split s
  </select>
</mapper>`;
    const badConst = 'public static final List<String> EARNED = List.of("VOIDED", "LEDGER_ONLY");';
    const badWorkbench = 'splitRepository.sumMerchantCentsByMerchantIdIn(merchantIds);';
    const selfTestProblems = runChecks({
      xml: badXml,
      constSrc: badConst,
      workbench: badWorkbench
    });
    if (selfTestProblems.length < 4) {
      console.error(
        `${TAG} self-test 失败：坏样本只命中 ${selfTestProblems.length} 条，门禁可能已失效`
      );
      selfTestProblems.forEach((p) => console.error(`  · ${p}`));
      process.exit(1);
    }
    console.log(`${TAG} self-test 通过（坏样本命中 ${selfTestProblems.length} 条）`);
  }

  if (problems.length) {
    console.error(`${TAG} 发现 ${problems.length} 个问题：`);
    problems.forEach((p) => console.error(`  · ${p}`));
    process.exit(1);
  }
  console.log(`${TAG} OK：收益合计均带状态谓词，历史入口已下线，口径来自 RevenueSplitStatuses`);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main();
}
