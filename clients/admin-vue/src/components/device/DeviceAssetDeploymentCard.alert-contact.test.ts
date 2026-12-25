import { describe, expect, it } from 'vitest';
import cardSource from './DeviceAssetDeploymentCard.vue?raw';
import assetSource from '../../composables/device/useDeviceAsset.ts?raw';

describe('DeviceAssetDeploymentCard cabinet alert contact contract', () => {
  it('renders cabinet-level alert contact name/phone inputs with empty placeholders', () => {
    expect(cardSource).toContain('v-model="asset.alertContactName"');
    expect(cardSource).toContain('v-model="asset.alertContactPhone"');
    // 空时只显示占位提示回退商户级，不把商户级值回填进输入框
    expect(cardSource).toContain('placeholder="未设置（使用商户告警联系人）"');
    expect(cardSource).toContain('placeholder="未设置（使用商户告警电话）"');
  });

  it('echoes only the cabinet-level value from the device DTO', () => {
    expect(assetSource).toContain("asset.alertContactName = alertContact.alertContactName || '';");
    expect(assetSource).toContain(
      "asset.alertContactPhone = alertContact.alertContactPhone || '';"
    );
  });

  it('submits cleared values as empty string so the cabinet override can be removed', () => {
    // `?? null` 保留空串（=清除）；`|| null` 会把清空吞成 null=不改，柜级值永不可清
    expect(assetSource).toContain('alertContactName: asset.alertContactName ?? null');
    expect(assetSource).toContain('alertContactPhone: asset.alertContactPhone ?? null');
    expect(assetSource).not.toContain('alertContactName: asset.alertContactName || null');
    expect(assetSource).not.toContain('alertContactPhone: asset.alertContactPhone || null');
  });
});
