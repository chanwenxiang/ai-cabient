#!/usr/bin/env node
/**
 * 门禁：商品挂接弹窗必须按现行 V16 第七章特征识别流程给下一步引导，不得残留旧模型链文案。
 *
 * 背景：2026-12-18 用户确认现行 V16（2026-10-24）§6 为商品特征识别，识别参数由云端按
 * §7.11 补货同步自动生成并下发（§7.12），旧 69 类模型/classes.txt 不再参与；弹窗原先的
 * autoBind 逐柜复核态与「不在模型 / 重新训练模型」文案已随旧模型链移除，改为按 §7.2 状态
 * 提示下一步（NEED_PHONE → 商户小程序手机采集；READY → 同步上架 §7.11 → 参数下发 §7.12）。
 *
 * 判据链（任一处退化即红）：
 *   ① JiangyiMappingAutoBindService 仍注入并调用 mappingReviewService.isVerified（旧映射兼容面不退化）
 *   ② DeviceNote record 仍带 mappingVerified 字段
 *   ③ 前端有 stateNextStep 状态引导函数
 *   ④ 前端有 §7.11 / §7.12 引导文案与 NEED_PHONE 手机采集引导
 *   ⑤ 前端不得再出现旧模型链判定文案（不在模型 / 重新训练模型 / 柜机映射未同步 / 挂了也认不出）
 *
 * 用法：node scripts/check-jiangyi-autobind-verified-hint.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');

export const SERVICE_FILE = join(
  ROOT,
  'services/trade-service/src/main/java/com/aicabinet/trade/service/JiangyiMappingAutoBindService.java'
);
export const VIEW_FILE = join(ROOT, 'clients/admin-vue/src/views/skus/SkuJiangyiLinkDialog.vue');

/** 等长空格替换注释，保行号；本仓所有静态门禁统一口径。 */
export function maskComments(src) {
  let out = '';
  let i = 0;
  while (i < src.length) {
    if (src.startsWith('//', i)) {
      while (i < src.length && src[i] !== '\n') {
        out += ' ';
        i++;
      }
    } else if (src.startsWith('/*', i)) {
      out += '  ';
      i += 2;
      while (i < src.length && !src.startsWith('*/', i)) {
        out += src[i] === '\n' ? '\n' : ' ';
        i++;
      }
      if (i < src.length) {
        out += '  ';
        i += 2;
      }
    } else {
      out += src[i];
      i++;
    }
  }
  return out;
}

/** ① 注入 isVerified 判据，且真调用（注释不算）。 */
export function serviceProblems(source) {
  const src = maskComments(source);
  const problems = [];
  if (!/private\s+final\s+JiangyiMappingReviewService\s+mappingReviewService\s*;/.test(src)) {
    problems.push('autoBind 服务未注入 JiangyiMappingReviewService（复核态无从读取）');
  }
  if (!/mappingReviewService\.isVerified\s*\(\s*deviceId\s*\)/.test(src)) {
    problems.push('autoBind 未调用 isVerified(deviceId)：未复核柜会显示「已挂上」却不结算');
  }
  return problems;
}

/** ② record 带字段。 */
export function noteProblems(source) {
  const src = maskComments(source);
  return /record\s+DeviceNote\s*\([^)]*boolean\s+mappingVerified\s*[,)]/.test(src)
    ? []
    : ['DeviceNote record 缺 mappingVerified 字段（逐柜复核态传不到前端）'];
}

/** ③④⑤ 前端：现行 V16 第七章特征识别流程引导（不再展示旧模型 autoBind 文案）。 */
export function viewProblems(source) {
  const src = maskComments(source);
  const problems = [];
  if (!/function\s+stateNextStep\s*\(/.test(src)) {
    problems.push('弹窗缺 stateNextStep 状态引导函数（§7.2 状态 → 下一步）');
  }
  if (!/§7\.11/.test(src) || !/§7\.12/.test(src)) {
    problems.push('弹窗缺「同步上架到将邑（§7.11）→ 识别参数下发（§7.12）」引导文案');
  }
  if (!/NEED_PHONE/.test(src) || !/手机采集/.test(src)) {
    problems.push('弹窗缺 NEED_PHONE 手机采集引导');
  }
  if (/不在模型|重新训练模型|柜机映射未同步|挂了也认不出/.test(src)) {
    problems.push('弹窗仍残留旧模型链判定文案（不在模型/重新训练模型/柜机映射未同步）');
  }
  return problems;
}

export function run() {
  const problems = [
    ...serviceProblems(readFileSync(SERVICE_FILE, 'utf8')).map((p) => `service: ${p}`),
    ...noteProblems(readFileSync(SERVICE_FILE, 'utf8')).map((p) => `note: ${p}`),
    ...viewProblems(readFileSync(VIEW_FILE, 'utf8')).map((p) => `view: ${p}`)
  ];
  if (problems.length) {
    console.error('[check-jiangyi-autobind-verified-hint] FAIL:\n' + problems.join('\n'));
    process.exit(1);
  }
  console.log(
    '[check-jiangyi-autobind-verified-hint] OK：V16 特征识别流程引导齐备 + 旧模型链文案已清除'
  );
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  run();
}
