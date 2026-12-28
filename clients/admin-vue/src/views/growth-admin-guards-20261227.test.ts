import { describe, expect, it } from 'vitest';
import adAssets from './growth/AdAssetsView.vue?raw';
import skuReview from './growth/SkuReviewView.vue?raw';
import onboarding from './merchants/MerchantOnboardingView.vue?raw';
import risk from './risk/RiskView.vue?raw';
import memberLevels from './growth/MemberLevelsView.vue?raw';
import pointsRedeem from './growth/PointsRedeemView.vue?raw';

/**
 * 2026-12-27 A 路后台回归钉：素材表单/选品写权限/进件分页与支付模式/风控深链/
 * 会员批量报数/积分编辑权限门。源码 ?raw 断言，与 frontend-review-20261227 同口径。
 */
describe('素材上传不绕过表单', () => {
  it('点上传只展开表单，标题必填，编辑空标题拦截，H5 不支持明示', () => {
    expect(adAssets).toContain('uploadOpen.value = true');
    expect(adAssets).not.toContain('@click="fileInput?.click()">上传素材');
    expect(adAssets).toContain("ElMessage.warning('请填写素材标题')");
    expect(adAssets).toContain('不支持上传 H5 页面文件');
  });
});

describe('选品诊断写权限', () => {
  it('运行诊断按钮带 edit 门', () => {
    expect(skuReview).toContain('v-hasPermi="[\'ops:sku-review:edit\']"');
    expect(skuReview).toContain('运行诊断');
  });
});

describe('进件分页与支付模式', () => {
  it('服务端分页参数下发与深链单条定位，hints 失败显未知不显测试绿条', () => {
    expect(onboarding).toContain("q.set('page', String(params.page))");
    expect(onboarding).toContain("q.set('size', String(params.size))");
    expect(onboarding).toContain('hintsFailed');
    expect(onboarding).toContain('支付模式加载失败，当前模式未知');
    expect(onboarding).toContain('微信 未知');
  });
});

describe('风控深链与永久封禁', () => {
  it('loaded 不预置 events，手工加黑明示永久并二次确认', () => {
    expect(risk).toContain('const loaded = ref(new Set<string>());');
    expect(risk).not.toContain("new Set<string>(['events'])");
    expect(risk).toContain("loaded.value.add('events')");
    expect(risk).toContain('手工加入为永久封禁');
    expect(risk).toContain('永久封禁确认');
  });
});

describe('会员批量与积分编辑门', () => {
  it('批量启停 allSettled 报数，积分编辑带 edit 门且库存下限为已兑', () => {
    expect(memberLevels).toContain('Promise.allSettled');
    expect(memberLevels).toContain('failCount');
    expect(pointsRedeem).toContain("key: 'edit'");
    expect(pointsRedeem).toContain("perm: 'ops:points:edit'");
    expect(pointsRedeem).toContain(':min="editingRedeemedCount"');
    expect(pointsRedeem).toContain('每人限兑');
  });
});
