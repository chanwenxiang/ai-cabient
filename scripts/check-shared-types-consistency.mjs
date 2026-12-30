#!/usr/bin/env node
/**
 * 门禁：packages/shared-types 手写源与 OpenAPI 生成源的双轨一致性（棘轮，不是一刀切收敛）。
 *
 * 背景（2026-12-24 核实）：src/index.ts 有 75 个手写 interface，其中 40 个与
 * src/generated/openapi.ts 的 components.schemas 同名；另有 OpenApi* 别名已收敛到
 * 生成源（import type / export type re-export）。同名手写类型与生成 schema 的字段
 * 已有已知漂移（手写缺字段为主，个别手写多兼容字段），且消费端引用面无法全量核实，
 * 直接删手写改 re-export 会改变必填性（生成 schema 字段多为 optional）并可能断消费端，
 * 故本门禁先把现状登记成精确基线，只拦「新漂移」与「登记册陈旧」：
 *   R0 锚点：手写 interface / schema / 生成别名 / index 导出 / 同名重复数低于下限即红
 *      （扫描面塌了不许报绿）；
 *   R1 同名重复：每个手写 interface 若与 schema 同名，handOnly/schemaOnly 字段集合
 *      必须与 KNOWN_DRIFT 登记逐字相等——新增漂移红，已修复但没同步缩小登记册也红；
 *   R2 关键字段：OrderReadModel 等关键类型的 *Cents 与主键字段必须双侧都在
 *      （登记册也不能豁免关键字段，防把钱字段漂移登记掉）；
 *   R3 别名解析：index.ts 里 import('./generated/openapi')...['X'] 的 X 必须在
 *      schemas 中；import('./generated/<file>').Name 与 export type {...} from
 *      './generated/<file>' 的名字必须在对应生成文件里真实导出；
 *   R4 生成别名浮出：generated/*-models.ts 的每个导出必须被 index.ts re-export，
 *      或登记在 KNOWN_NOT_SURFACED（新增未浮出红，登记陈旧红）；
 *      生成别名引用的 schema 名必须存在（OpenApiPageResultOf 泛型壳除外）；
 *   R5 dist 同步标记：dist 被 .gitignore，check-shared-dist-fresh 会跳过本包，
 *      故这里单独钉：dist/index.d.ts 必须存在且导出名集合、interface 字段集合
 *      与 src/index.ts 逐项相等，DEFAULT_PREAUTH_CENTS 值 src/dist 一致，
 *      dist/generated 下 openapi 与各 *-models 的 .d.ts 齐全（index.d.ts 引用它们）。
 *      dist 缺失即红（先 pnpm build:packages），不许「没构建就跳过」报绿。
 *
 * 负向夹具：scripts/check-shared-types-consistency.test.mjs（纯判据 evaluate 注入）。
 *   node scripts/check-shared-types-consistency.test.mjs
 *   node scripts/check-shared-types-consistency.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

// 中危 66：扫描根固定为仓根，不接受 GATE_ROOT 环境变量改根（CI 可被改指假树）。
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-shared-types-consistency]';

/**
 * 已知漂移登记册（2026-12-24 实测基线，只许缩小）：
 * handOnly = 手写有、生成 schema 没有（多为兼容别名字段）；
 * schemaOnly = 生成有、手写没有（后端已下发但手写漏接，消费端拿不到）。
 * 修掉一处漂移必须同批从这里删掉对应字段，否则 R1 按「登记册陈旧」报红。
 */
export const KNOWN_DRIFT = {
  MediaAssetDto: { handOnly: [], schemaOnly: ['imageHeight', 'imageWidth'] },
  SiteRentBillDto: {
    handOnly: [],
    schemaOnly: [
      'accountNameSnapshot',
      'accountNoMaskSnapshot',
      'channelSnapshot',
      'paidBy',
      'paidRemark',
      'paidVoucherNo',
      'payeeAccountId',
      'payeeId',
      'payeeNameSnapshot'
    ]
  },
  MerchantDto: { handOnly: [], schemaOnly: ['contactName', 'createdAt', 'updatedAt'] },
  OrderReadModel: {
    handOnly: ['items', 'payTime', 'updatedAt'],
    schemaOnly: ['lineSkuIds']
  },
  UpsertSkuRequest: {
    handOnly: [],
    schemaOnly: ['referenceImageUrlsJson', 'visionEnrollmentStatus', 'yoloClassName']
  },
  MerchantSettlementBillDto: {
    handOnly: [],
    schemaOnly: [
      'approvedGrossDeltaCents',
      'approvedMerchantDeltaCents',
      'approvedPlatformDeltaCents',
      'netGrossCents',
      'netMerchantCents',
      'netPlatformCents'
    ]
  },
  RechargeOrderDto: {
    handOnly: [],
    schemaOnly: ['alipayTradeNo', 'refundedAt', 'wxPrepayId', 'wxTransactionId']
  },
  BalanceRefundRequestDto: { handOnly: [], schemaOnly: ['reviewerName', 'userName'] },
  ApplyBalanceRefundRequest: { handOnly: [], schemaOnly: ['idemKey'] },
  DeviceStatusDto: { handOnly: ['busy', 'message', 'replenishmentMode'], schemaOnly: [] },
  DisputeTicketDto: {
    // 2026-12-30：新容器（含当前代码）重生成后 schema 已含 billPaid/withdrawChargeAmountCents，
    // handOnly 缩回 []。
    handOnly: [],
    schemaOnly: ['messages', 'reopenedAt', 'sessionState', 'videoPreviewUrls']
  },
  SessionDto: {
    handOnly: [
      'entryChannel',
      'failureReason',
      'preauthCents',
      'preauthStatus',
      'recognitionDurationMs',
      'sessionKind',
      'shoppingDurationMs',
      'updatedAt'
    ],
    schemaOnly: ['userId']
  }
};

/** 生成别名已存在但 index.ts 未浮出的登记册（2026-12-24 实测，只许缩小）。 */
export const KNOWN_NOT_SURFACED = [
  'OpenApiExternalChannelFlowDto',
  'OpenApiExternalImportBatchDto',
  'OpenApiExternalImportCommitRequest',
  'OpenApiExternalImportTemplateDto',
  'OpenApiExternalMappingBindRequest',
  'OpenApiExternalParsedRowDto',
  'OpenApiExternalProductDto',
  'OpenApiExternalUnmappedProductDto'
];

/** R2 关键字段：双侧都必须有，登记册不得豁免。 */
export const KEY_FIELDS = {
  OrderReadModel: ['orderId', 'status', 'totalAmountCents'],
  OrderLineDto: ['skuId', 'quantity', 'unitPriceCents'],
  SessionDto: ['sessionId', 'deviceId'],
  MerchantDto: ['merchantId', 'merchantName', 'platformRateBps']
};

const DEFAULT_ANCHORS = {
  handInterfaces: 60,
  schemas: 500,
  aliasExports: 50,
  indexExports: 150,
  duplicates: 30
};

const norm = (s) => s.replace(/\r\n/g, '\n').replace(/\r/g, '\n');

/** 去注释（保留字符串字面量，schema 引用在字符串里）；入口先归一 CRLF。 */
export function stripComments(text) {
  const src = norm(text);
  let out = '';
  let i = 0;
  let quote = null;
  while (i < src.length) {
    const c = src[i];
    const next = src[i + 1] || '';
    if (quote) {
      out += c;
      if (c === '\\') {
        out += next;
        i += 2;
        continue;
      }
      if (c === quote) quote = null;
      i++;
      continue;
    }
    if (c === "'" || c === '"' || c === '`') {
      quote = c;
      out += c;
      i++;
      continue;
    }
    if (c === '/' && next === '*') {
      const end = src.indexOf('*/', i + 2);
      const stop = end === -1 ? src.length : end + 2;
      out += src.slice(i, stop).replace(/[^\n]/g, ' ');
      i = stop;
      continue;
    }
    if (c === '/' && next === '/') {
      const end = src.indexOf('\n', i);
      const stop = end === -1 ? src.length : end;
      out += ' '.repeat(stop - i);
      i = stop;
      continue;
    }
    out += c;
    i++;
  }
  return out;
}

/** 解析 export interface 的顶层字段（fieldIndent 为字段缩进，如 src 两空格、dist 四空格）。 */
export function parseInterfaces(text, fieldIndent) {
  const src = stripComments(text);
  const out = {};
  const re =
    /export interface ([A-Za-z_$][\w$]*)(?:<[^>]*>)?(?:\s+extends[^{]*)? \{([\s\S]*?)\n\}/g;
  const fieldRe = new RegExp(`^${fieldIndent}([A-Za-z_$][\\w$]*)\\??:`, 'gm');
  for (const m of src.matchAll(re)) {
    out[m[1]] = [...m[2].matchAll(fieldRe)].map((f) => f[1]);
  }
  return out;
}

/** 字段签名（中危 64）：name -> 「?|type 归一文本」，查类型与可选性不只字段名。 */
/**
 * 类型文本归一：空白折叠 + 标点两侧去空格 + 对象类型尾随分号去除。
 * src 手写单行对象类型 `{ skuId: string; qty: number }[]` 与 tsc dist
 * 多行展开形态语义等价，归一后必须相等（2026-12-30 R5 假阳性：旧单行
 * 正则只捕获到 `{ skuId: string` / `{`，把格式化差异误报签名漂移）。
 * 只归一排版，不丢任何类型 token：字段名/类型/可选性变化仍判红。
 */
export function normalizeTypeSignature(typeText) {
  let s = String(typeText).replace(/\s+/g, ' ').trim();
  s = s.replace(/\s*([{}[\]();:,.|&<>])\s*/g, '$1');
  s = s.replace(/\s+\?/g, '?');
  while (s.includes(';}')) s = s.replace(/;}/g, '}');
  return s.replace(/;$/, '');
}

export function parseInterfaceSignatures(text, fieldIndent) {
  const src = stripComments(text);
  const out = {};
  const re =
    /export interface ([A-Za-z_$][\w$]*)(?:<[^>]*>)?(?:\s+extends[^{]*)? \{([\s\S]*?)\n\}/g;
  const fieldRe = new RegExp(`^${fieldIndent}([A-Za-z_$][\\w$]*)(\\?)?:\\s*`, 'gm');
  for (const m of src.matchAll(re)) {
    out[m[1]] = {};
    const body = m[2];
    for (const f of body.matchAll(fieldRe)) {
      // 从字段类型起始跨行累积，只在括号深度为 0 的分号处结束——对象/
      // 数组/元组/泛型嵌套类型完整捕获，不再单行截断
      let i = f.index + f[0].length;
      let depth = 0;
      let typeText = '';
      for (; i < body.length; i++) {
        const c = body[i];
        if (c === '{' || c === '[' || c === '(') depth++;
        else if (c === '}' || c === ']' || c === ')') depth--;
        if (c === ';' && depth === 0) break;
        typeText += c;
      }
      out[m[1]][f[1]] = `${f[2] ? '?' : ''}:${normalizeTypeSignature(typeText)}`;
    }
  }
  return out;
}

/** 解析 index 的全部导出名（直声明 + export type {...} from re-export）。 */
export function parseIndexExports(text) {
  const src = stripComments(text);
  const names = new Set();
  for (const m of src.matchAll(
    /export\s+(?:declare\s+)?(?:interface|type|const|enum|class)\s+([A-Za-z_$][\w$]*)/g
  )) {
    names.add(m[1]);
  }
  for (const m of src.matchAll(/export\s+type\s*\{([^}]+)\}\s*from\s*'[^']+'/g)) {
    for (const part of m[1].split(',')) {
      const name = part
        .trim()
        .split(/\s+as\s+/)
        .pop()
        ?.trim();
      if (name) names.add(name);
    }
  }
  return names;
}

/** 解析 openapi.ts 的 components.schemas：名字 -> 顶层字段（非对象 schema 字段为空数组）。 */
export function parseSchemas(text) {
  const src = stripComments(text);
  const compAt = src.indexOf('export interface components');
  if (compAt === -1) return null;
  const schemasAt = src.indexOf('schemas: {', compAt);
  if (schemasAt === -1) return null;
  const close = src.indexOf('\n    };', schemasAt);
  if (close === -1) return null;
  const seg = src.slice(schemasAt, close);
  const out = {};
  for (const m of seg.matchAll(/^        ([A-Za-z_$][\w$]*): \{([\s\S]*?)^        \};/gm)) {
    out[m[1]] = [...m[2].matchAll(/^            ([A-Za-z_$][\w$]*)\??:/gm)].map((f) => f[1]);
  }
  // 非对象 schema（如枚举联合）也要登记名字，否则 R3 会误报引用不存在
  for (const m of seg.matchAll(/^        ([A-Za-z_$][\w$]*):/gm)) {
    if (!(m[1] in out)) out[m[1]] = [];
  }
  return out;
}

/** 解析一个生成别名文件：导出名 -> 引用的 schema 名（泛型壳等无引用为 null）。 */
export function parseAliasFile(text) {
  const src = stripComments(text);
  const out = {};
  for (const m of src.matchAll(
    /export type ([A-Za-z_$][\w$]*)(?:<[^>]*>)?\s*=\s*(?:components\['schemas'\]\['([^']+)'\])?/g
  )) {
    out[m[1]] = m[2] || null;
  }
  return out;
}

const sorted = (arr) => [...arr].sort();
const eqSet = (a, b) => {
  const x = sorted(a);
  const y = sorted(b);
  return x.length === y.length && x.every((v, i) => v === y[i]);
};
const diff = (a, b) => sorted(a.filter((v) => !b.includes(v)));

/**
 * 纯判据。model 见 main() 组装；opts 可注入登记册/锚点供负向夹具用。
 * 返回错误字符串数组，空数组 = 绿。
 */
export function evaluate(model, opts = {}) {
  const knownDrift = opts.knownDrift ?? KNOWN_DRIFT;
  const knownNotSurfaced = opts.knownNotSurfaced ?? KNOWN_NOT_SURFACED;
  const keyFields = opts.keyFields ?? KEY_FIELDS;
  const anchors = { ...DEFAULT_ANCHORS, ...(opts.anchors || {}) };
  const errors = [];

  const handNames = Object.keys(model.handInterfaces || {});
  const schemaNames = Object.keys(model.schemas || {});
  const aliasFiles = model.aliasFiles || {};
  const aliasExportCount = Object.values(aliasFiles).reduce((n, f) => n + Object.keys(f).length, 0);
  const indexExports = new Set(model.indexExports || []);
  const duplicates = handNames.filter((n) => n in (model.schemas || {}));

  // R0 锚点（fail closed）
  if (handNames.length < anchors.handInterfaces)
    errors.push(
      `R0 手写 interface 只识别到 ${handNames.length} 个（<${anchors.handInterfaces}）——扫描面塌了`
    );
  if (schemaNames.length < anchors.schemas)
    errors.push(
      `R0 生成 schema 只识别到 ${schemaNames.length} 个（<${anchors.schemas}）——openapi.ts 解析塌了`
    );
  if (aliasExportCount < anchors.aliasExports)
    errors.push(
      `R0 生成别名导出只识别到 ${aliasExportCount} 个（<${anchors.aliasExports}）——别名文件扫描塌了`
    );
  if (indexExports.size < anchors.indexExports)
    errors.push(
      `R0 index 导出只识别到 ${indexExports.size} 个（<${anchors.indexExports}）——index 解析塌了`
    );
  if (duplicates.length < anchors.duplicates)
    errors.push(
      `R0 手写/生成同名类型只识别到 ${duplicates.length} 个（<${anchors.duplicates}）——双轨面塌了`
    );

  // R1 同名重复漂移与登记册逐字相等
  for (const name of duplicates) {
    const hand = model.handInterfaces[name] || [];
    const schema = model.schemas[name] || [];
    const handOnly = diff(hand, schema);
    const schemaOnly = diff(schema, hand);
    const reg = knownDrift[name] || { handOnly: [], schemaOnly: [] };
    if (!eqSet(handOnly, reg.handOnly) || !eqSet(schemaOnly, reg.schemaOnly)) {
      errors.push(
        `R1 ${name} 手写/生成字段漂移与登记册不一致：` +
          `handOnly 实测[${handOnly.join(',')}] 登记[${sorted(reg.handOnly).join(',')}]；` +
          `schemaOnly 实测[${schemaOnly.join(',')}] 登记[${sorted(reg.schemaOnly).join(',')}]。` +
          `新漂移须先对齐字段（优先手写补齐或收敛到生成源），` +
          `已修复须同批缩小 KNOWN_DRIFT，不许把新漂移直接登记掉`
      );
    }
  }
  for (const name of Object.keys(knownDrift)) {
    if (!duplicates.includes(name)) {
      errors.push(
        `R1 KNOWN_DRIFT 登记了 ${name}，但它已不是手写/生成同名类型——登记册陈旧，删掉该条`
      );
    }
  }

  // R2 关键字段双侧都在（登记册不豁免）
  for (const [name, fields] of Object.entries(keyFields)) {
    const hand = model.handInterfaces[name];
    const schema = model.schemas[name];
    if (!hand || !schema) {
      errors.push(`R2 关键类型 ${name} 在手写或生成源缺失（手写=${!!hand} 生成=${!!schema}）`);
      continue;
    }
    for (const f of fields) {
      if (!hand.includes(f)) errors.push(`R2 ${name}.${f} 手写缺关键字段`);
      if (!schema.includes(f)) errors.push(`R2 ${name}.${f} 生成 schema 缺关键字段`);
    }
  }

  // R3 别名解析
  for (const schemaName of model.directSchemaRefs || []) {
    if (!(schemaName in (model.schemas || {}))) {
      errors.push(
        `R3 index.ts 引用 components['schemas']['${schemaName}']，但生成 schema 不存在（regen 后改名/删除？）`
      );
    }
  }
  for (const ref of model.generatedImports || []) {
    const file = aliasFiles[ref.file];
    if (!file) {
      errors.push(`R3 index.ts import('./generated/${ref.file}') 指向不存在的生成文件`);
    } else if (!(ref.name in file)) {
      errors.push(
        `R3 index.ts import('./generated/${ref.file}').${ref.name} 在该生成文件里没有导出`
      );
    }
  }
  for (const ref of model.reexports || []) {
    const file = aliasFiles[ref.file];
    if (!file) {
      errors.push(
        `R3 index.ts export type {...} from './generated/${ref.file}' 指向不存在的生成文件`
      );
      continue;
    }
    for (const name of ref.names) {
      if (!(name in file)) {
        errors.push(`R3 index.ts re-export ${name}，但 generated/${ref.file}.ts 没有这个导出`);
      }
    }
  }

  // R4 生成别名浮出 + 别名引用的 schema 存在
  const surfaced = new Set();
  for (const ref of model.reexports || []) for (const n of ref.names) surfaced.add(n);
  const notSurfaced = [];
  for (const [file, exportsMap] of Object.entries(aliasFiles)) {
    for (const [name, schemaName] of Object.entries(exportsMap)) {
      if (schemaName && !(schemaName in (model.schemas || {}))) {
        errors.push(`R4 generated/${file}.ts 的 ${name} 引用不存在的 schema ${schemaName}`);
      }
      if (!surfaced.has(name)) notSurfaced.push(name);
    }
  }
  if (!eqSet(notSurfaced, knownNotSurfaced)) {
    errors.push(
      `R4 生成别名未被 index 浮出的集合与登记册不一致：实测[${sorted(notSurfaced).join(',')}] ` +
        `登记[${sorted(knownNotSurfaced).join(',')}]。新别名须在 index.ts re-export，` +
        `已浮出的须同批从 KNOWN_NOT_SURFACED 删除`
    );
  }

  // R5 dist 同步标记
  if (!model.dist) {
    errors.push(
      'R5 packages/shared-types/dist 缺失或不完整——先 pnpm build:packages 再跑本门禁，不许跳过 dist 比对报绿'
    );
  } else {
    const distExports = new Set(model.dist.exports || []);
    const missingInDist = diff([...indexExports], [...distExports]);
    const extraInDist = diff([...distExports], [...indexExports]);
    if (missingInDist.length || extraInDist.length) {
      errors.push(
        `R5 dist/index.d.ts 导出名与 src/index.ts 不一致：dist 缺[${missingInDist.join(',')}] ` +
          `dist 多[${extraInDist.join(',')}]——重跑 pnpm build:packages`
      );
    }
    for (const [name, fields] of Object.entries(model.handInterfaces || {})) {
      const distFields = (model.dist.interfaces || {})[name];
      if (!distFields) {
        errors.push(
          `R5 dist/index.d.ts 缺 interface ${name}——dist 落后于 src，重跑 pnpm build:packages`
        );
      } else if (!eqSet(fields, distFields)) {
        errors.push(
          `R5 ${name} 字段 src/dist 不一致：src 独有[${diff(fields, distFields).join(',')}] ` +
            `dist 独有[${diff(distFields, fields).join(',')}]——重跑 pnpm build:packages`
        );
      }
    }
    for (const [name, sig] of Object.entries(model.handSignatures || {})) {
      const distSig = (model.dist.signatures || {})[name];
      if (!distSig) continue;
      const drift = Object.keys(sig).filter((f) => distSig[f] !== sig[f]);
      if (drift.length) {
        errors.push(
          `R5 ${name} 字段签名 src/dist 不一致（类型/可选性）：${drift.join(',')}——重跑 pnpm build:packages`
        );
      }
    }
    if (model.srcConstValue == null || model.dist.constValue == null) {
      errors.push('R5 DEFAULT_PREAUTH_CENTS 在 src 或 dist 里解析不到——同步标记锚点失效');
    } else if (model.srcConstValue !== model.dist.constValue) {
      errors.push(
        `R5 DEFAULT_PREAUTH_CENTS src=${model.srcConstValue} dist=${model.dist.constValue} 不一致——重跑 pnpm build:packages`
      );
    }
    const expectedGenerated = ['openapi', ...Object.keys(aliasFiles)].sort();
    const actualGenerated = sorted(model.dist.generatedDts || []);
    if (!eqSet(expectedGenerated, actualGenerated)) {
      errors.push(
        `R5 dist/generated/*.d.ts 集合与 src/generated 不一致：期望[${expectedGenerated.join(',')}] ` +
          `实测[${actualGenerated.join(',')}]——dist/index.d.ts 引用 ./generated/*，缺件会让消费端类型解析断裂`
      );
    }
  }

  return errors;
}

function readRequired(path, label) {
  if (!existsSync(path)) {
    console.error(`${TAG} FAIL: 缺 ${label}（${path}）`);
    process.exit(1);
  }
  return readFileSync(path, 'utf8');
}

function main() {
  const pkgDir = join(ROOT, 'packages', 'shared-types');
  const indexText = readRequired(join(pkgDir, 'src', 'index.ts'), 'src/index.ts');
  const generatedDir = join(pkgDir, 'src', 'generated');
  const openapiText = readRequired(join(generatedDir, 'openapi.ts'), 'src/generated/openapi.ts');

  const schemas = parseSchemas(openapiText);
  if (!schemas) {
    console.error(
      `${TAG} FAIL: openapi.ts 里解析不到 components.schemas——生成物形态变了，先修解析器再谈绿`
    );
    process.exit(1);
  }

  const aliasFiles = {};
  for (const entry of readdirSync(generatedDir)) {
    if (!entry.endsWith('-models.ts')) continue;
    aliasFiles[entry.replace(/\.ts$/, '')] = parseAliasFile(
      readFileSync(join(generatedDir, entry), 'utf8')
    );
  }
  if (Object.keys(aliasFiles).length === 0) {
    console.error(`${TAG} FAIL: src/generated 下没有任何 *-models.ts——扫描面塌了`);
    process.exit(1);
  }

  const indexClean = stripComments(indexText);
  const directSchemaRefs = [
    ...indexClean.matchAll(
      /import\('\.\/generated\/openapi'\)\.components\['schemas'\]\['([^']+)'\]/g
    )
  ].map((m) => m[1]);
  const generatedImports = [
    ...indexClean.matchAll(/import\('\.\/generated\/([\w-]+)'\)\.([A-Za-z_$][\w$]*)/g)
  ]
    .map((m) => ({ file: m[1], name: m[2] }))
    // openapi 本体走 directSchemaRefs 校验 schema 名，不按别名文件处理
    .filter((ref) => ref.file !== 'openapi');
  const reexports = [
    ...indexClean.matchAll(/export\s+type\s*\{([^}]+)\}\s*from\s*'\.\/generated\/([\w-]+)'/g)
  ].map((m) => ({
    file: m[2],
    names: m[1]
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean)
  }));

  const constMatch = indexClean.match(/export const DEFAULT_PREAUTH_CENTS\s*=\s*(\d+)/);
  const srcConstValue = constMatch ? Number(constMatch[1]) : null;

  let dist = null;
  const distDts = join(pkgDir, 'dist', 'index.d.ts');
  const distJs = join(pkgDir, 'dist', 'index.js');
  if (existsSync(distDts) && existsSync(distJs)) {
    const distDtsText = readFileSync(distDts, 'utf8');
    const distJsText = readFileSync(distJs, 'utf8');
    const distConst = distJsText.match(/DEFAULT_PREAUTH_CENTS\s*=\s*(\d+)/);
    const distGeneratedDir = join(pkgDir, 'dist', 'generated');
    const generatedDts = existsSync(distGeneratedDir)
      ? readdirSync(distGeneratedDir)
          .filter((f) => f.endsWith('.d.ts'))
          .map((f) => f.replace(/\.d\.ts$/, ''))
      : [];
    dist = {
      exports: [...parseIndexExports(distDtsText)],
      interfaces: parseInterfaces(distDtsText, '    '),
      signatures: parseInterfaceSignatures(distDtsText, '    '),
      constValue: distConst ? Number(distConst[1]) : null,
      generatedDts
    };
  }

  const model = {
    handInterfaces: parseInterfaces(indexText, '  '),
    handSignatures: parseInterfaceSignatures(indexText, '  '),
    schemas,
    aliasFiles,
    indexExports: [...parseIndexExports(indexText)],
    directSchemaRefs,
    generatedImports,
    reexports,
    srcConstValue,
    dist
  };

  const errors = evaluate(model);
  if (errors.length) {
    console.error(`${TAG} FAIL：${errors.length} 项不一致：`);
    for (const e of errors) console.error(`  - ${e}`);
    process.exit(1);
  }
  const duplicates = Object.keys(model.handInterfaces).filter((n) => n in schemas).length;
  console.log(
    `${TAG} OK：手写 interface ${Object.keys(model.handInterfaces).length} 个（与生成同名 ${duplicates} 个，` +
      `已知漂移登记 ${Object.keys(KNOWN_DRIFT).length} 类）、schema ${Object.keys(schemas).length} 个、` +
      `index 导出 ${model.indexExports.length} 个、dist 与 src 同步`
  );
}

const invokedDirectly =
  process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (invokedDirectly) main();
