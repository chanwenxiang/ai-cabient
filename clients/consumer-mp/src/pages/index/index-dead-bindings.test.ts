import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-10 §22 P3 回归钉：首页 / 购物车条 / 开通抽屉的死代码与口径修复。
 * ① `HomeCartBar` 原先声明了 `refresh` / `needHelp` 两个 emit 但从不 emit，且 `pollRefreshing`
 *    prop 声明未用；首页仍绑着 `@refresh` / `@need-help` ⇒ `onLiveNeedHelp` 永不可达，
 *    `_contactOps` 零调用方 —— 两侧残留一并删除（§3 拍板「不恢复 live 求助/刷新入口」）；
 * ② 首页公开配置改走 `loadConsumerFlags()`（不再直打 + 不再 seedConsumerFlags）；
 * ③ 开通抽屉：支付宝端签约按钮按 §15 verify.vue 同口径收窄为 `#ifdef H5`，
 *    支付宝端由 `payDesc` 给如实说明；公开配置走缓存。
 */
const index = readFileSync(new URL('./index.vue', import.meta.url), 'utf8');
const bar = readFileSync(new URL('../../components/HomeCartBar.vue', import.meta.url), 'utf8');
const drawer = readFileSync(
  new URL('../../components/open-prep-drawer.vue', import.meta.url),
  'utf8'
);

describe('HomeCartBar.vue · 不再声明从不 emit 的事件与未用 prop', () => {
  it('refresh / needHelp emit 与 pollRefreshing prop 已删', () => {
    expect(bar).not.toContain('  refresh: [];');
    expect(bar).not.toContain('  needHelp: [];');
    expect(bar).not.toContain('pollRefreshing: boolean');
  });
});

describe('index.vue · 死绑定与死函数已删，公开配置走缓存', () => {
  it('HomeCartBar 上不再绑 @refresh / @need-help / :poll-refreshing', () => {
    // 判据贴责任边界（铁律 84）：只取 <HomeCartBar> 标签切片，避免误伤 FlowOverlay 合法的
    // @refresh（手动刷新会话）与 :poll-refreshing 绑定。
    const start = index.indexOf('<HomeCartBar');
    expect(start).toBeGreaterThan(-1);
    const barTag = index.slice(start, index.indexOf('/>', start));
    expect(barTag).not.toContain('@refresh=');
    expect(barTag).not.toContain('@need-help=');
    expect(barTag).not.toContain(':poll-refreshing=');
  });

  it('onLiveNeedHelp / _contactOps / servicePhone / safeMakePhoneCall / seedConsumerFlags 已删', () => {
    expect(index).not.toContain('async function onLiveNeedHelp(');
    expect(index).not.toContain('async function _contactOps(');
    expect(index).not.toContain('const servicePhone = ref(');
    expect(index).not.toContain('  safeMakePhoneCall,');
    expect(index).not.toContain('seedConsumerFlags(cfg)');
  });

  it('公开配置走 loadConsumerFlags() 缓存', () => {
    expect(index).toContain('await loadConsumerFlags()');
    expect(index).not.toContain('consumerApi.consumerPublicConfig(');
  });
});

describe('open-prep-drawer.vue · 支付宝端签约按钮收窄 + 公开配置走缓存', () => {
  it('签约按钮块由 #ifdef H5 包住（不再是 #ifndef MP-WEIXIN）', () => {
    const at = drawer.indexOf('v-if="showAlipaySign"');
    expect(at).toBeGreaterThan(-1);
    // 该块之前最近的条件编译指令必须是 `#ifdef H5`（注释里会提到旧的 #ifndef，故比「最后一次出现」）
    const before = drawer.slice(0, at);
    expect(before.lastIndexOf('#ifdef H5')).toBeGreaterThan(
      before.lastIndexOf('#ifndef MP-WEIXIN')
    );
  });

  it('支付宝端文案如实说明「暂未开通」，不再推荐开通', () => {
    expect(drawer).toContain('支付宝免密（芝麻先享）暂未开通');
  });

  it('公开配置走 loadConsumerFlags() 缓存', () => {
    expect(drawer).toContain("import { loadConsumerFlags } from '@/utils/feature-flags'");
    expect(drawer).toContain('await loadConsumerFlags()');
    expect(drawer).not.toContain('consumerApi.consumerPublicConfig(');
  });
});
