#!/usr/bin/env node
/**
 * `check-blind-stocktake-mask.mjs` 负向夹具：合成正例绿、逐条注入违规红、
 * 真实仓面绿。   node scripts/check-blind-stocktake-mask.test.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { FILES, maskStrings, problemsInSources } from './check-blind-stocktake-mask.mjs';

const TAG = '[check-blind-stocktake-mask.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const GOOD = {
  service: `
public class WarehouseStocktakeService {
  private StocktakeLineDto doUpdateLine(Long operatorId, Long stocktakeId, Long lineId, Object request) {
    return toLineDto(line, blindHidden(st));
  }
  private static boolean blindHidden(WarehouseStocktake st) {
    return "BLIND".equals(st.getMode())
        && (CabinetConstants.PROMOTION_STATUS_DRAFT.equals(st.getStatus())
        || STATUS_IN_PROGRESS.equals(st.getStatus()));
  }
  private StocktakeDto toDto(WarehouseStocktake st) {
    boolean hidden = blindHidden(st);
    return new StocktakeDto(st.getStocktakeId(), hidden ? null : st.getBookQty(),
        st.getCountedQty(), hidden ? null : st.getDiffQty(),
        hidden ? null : st.getDiffLineCount());
  }
  private StocktakeLineDto toLineDto(WarehouseStocktakeLine line, boolean hidden) {
    return new StocktakeLineDto(line.getLineId(), hidden ? null : line.getBookQty(),
        line.getCountedQty(), hidden ? null : line.getDiffQty());
  }
}
`,
  dto: `
public record StocktakeDto(
        Long stocktakeId,
        Integer bookQty,
        int countedQty,
        Integer diffQty,
        Integer diffLineCount
) {}
`,
  lineDto: `
public record StocktakeLineDto(
        Long lineId,
        Integer bookQty,
        Integer countedQty,
        Integer diffQty
) {}
`
};

assert(problemsInSources(GOOD).length === 0, `合成正例应绿：${problemsInSources(GOOD)}`);
assert(
  problemsInSources({
    service: GOOD.service.replaceAll('\n', '\r\n'),
    dto: GOOD.dto.replaceAll('\n', '\r\n'),
    lineDto: GOOD.lineDto.replaceAll('\n', '\r\n')
  }).length === 0,
  'CRLF 正例应绿（入口归一）'
);
assert(problemsInSources({}).length > 0, '缺源码必须红（fail-closed）');
assert(
  problemsInSources({ ...GOOD, service: '// hidden ? null : st.getBookQty()' }).length > 0,
  '注释里的锚点不算数'
);

const mutations = [
  [
    '汇总裸传 bookQty',
    {
      ...GOOD,
      service: GOOD.service.replace('hidden ? null : st.getBookQty()', 'st.getBookQty()')
    },
    /getBookQty/
  ],
  [
    '行裸传 diffQty',
    {
      ...GOOD,
      service: GOOD.service.replace('hidden ? null : line.getDiffQty()', 'line.getDiffQty()')
    },
    /getDiffQty/
  ],
  [
    'blindHidden 漏 IN_PROGRESS',
    { ...GOOD, service: GOOD.service.replace('STATUS_IN_PROGRESS', 'STATUS_COMPLETED') },
    /IN_PROGRESS/
  ],
  [
    '更新响应裸返回',
    {
      ...GOOD,
      service: GOOD.service.replace('toLineDto(line, blindHidden(st))', 'toLineDto(line, false)')
    },
    /doUpdateLine/
  ],
  [
    'IN_PROGRESS 只藏字符串凑数（子串假绿）',
    {
      ...GOOD,
      service: GOOD.service.replace(
        'STATUS_IN_PROGRESS.equals(st.getStatus())',
        '"IN_PROGRESS".equals(st.getMode())'
      )
    },
    /IN_PROGRESS/
  ],
  [
    'DTO bookQty 退回 int',
    { ...GOOD, dto: GOOD.dto.replace('Integer bookQty', 'int bookQty') },
    /StocktakeDto\.bookQty/
  ],
  [
    '行 DTO diffQty 退回 int',
    { ...GOOD, lineDto: GOOD.lineDto.replace('Integer diffQty', 'int diffQty') },
    /StocktakeLineDto\.diffQty/
  ],
  [
    'blindHidden 判定取反（2026-12-30 语义补）',
    { ...GOOD, service: GOOD.service.replace('return "BLIND".equals', 'return !"BLIND".equals') },
    /取反|恒假/
  ],
  [
    'blindHidden 恒假（&& false）',
    {
      ...GOOD,
      service: GOOD.service.replace(
        '|| STATUS_IN_PROGRESS.equals(st.getStatus()));',
        '|| STATUS_IN_PROGRESS.equals(st.getStatus())) && false;'
      )
    },
    /取反|恒假/
  ],
  [
    'toDto 中途 hidden=false 解除掩码',
    {
      ...GOOD,
      service: GOOD.service.replace(
        'boolean hidden = blindHidden(st);',
        'boolean hidden = blindHidden(st); hidden = false;'
      )
    },
    /hidden 重置为 false/
  ]
];
for (const [name, mutated, expect] of mutations) {
  const problems = problemsInSources(mutated);
  assert(problems.length > 0, `注入「${name}」必须红`);
  assert(
    problems.some((p) => expect.test(p)),
    `注入「${name}」须因预期原因红，实际：${problems.join('；')}`
  );
}

// 真实仓面必须绿（现存违规不放宽）。
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const real = {};
for (const [k, rel] of Object.entries(FILES)) {
  real[k] = readFileSync(join(ROOT, rel), 'utf8');
  assert(real[k].length > 200, `真实 ${rel} 过小（扫描面塌陷）`);
}
assert(problemsInSources(real).length === 0, `真实仓面应绿：${problemsInSources(real).join('；')}`);

// 2026-12-30 收紧回归：maskStrings 只保留 "BLIND" 字面量；字符串里的伪判词不得满足判据
{
  assert(maskStrings('"BLIND" + "DRAFT"').includes('"BLIND"'), 'maskStrings 必须保留 BLIND 字面量');
  assert(!maskStrings('"DRAFT"').includes('DRAFT'), 'maskStrings 必须抹掉其余字符串内容');
  const strFake = { ...GOOD, dto: GOOD.dto.replace('Integer bookQty', '"Integer bookQty"') };
  assert(strFake.dto !== GOOD.dto, 'DTO 字符串伪字段注入必须真生效');
  assert(
    problemsInSources(strFake).some((p) => p.includes('StocktakeDto.bookQty')),
    '字符串里的 Integer bookQty 不得满足可空性判据（必须判红）'
  );
}

console.log(`${TAG} OK：${checks} 项断言全过`);
