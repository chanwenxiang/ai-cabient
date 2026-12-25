/**
 * 柜机详情：从柜机列表/me 解析商户 ID（settings DTO 无 merchantId；M8）。
 */
import type {
  MerchantDeviceInfo,
  MerchantMe,
  OpenApiUpdateMerchantDeviceSettingsRequest
} from '@aicabinet/shared-types';

export function resolveMerchantIdForDevice(input: {
  deviceId: string;
  devices: MerchantDeviceInfo[];
  me: MerchantMe | null;
}): string {
  const fromList = input.devices.find((d) => d.deviceId === input.deviceId)?.merchantId;
  if (fromList) return String(fromList);
  return String(input.me?.merchants?.[0]?.merchantId || '');
}

/**
 * 柜机设置保存请求（PATCH .../devices/{id}/settings）。
 * 备注/告警联系人/联系电话恒发键：清空提交空串表达「清掉」，
 * 不能用 `|| undefined` 把空串吞成「不修改」（与 mine 页编辑资料同口径）；
 * 显示名称为空仍为 undefined（后端 blank 不改名）。
 */
export function buildDeviceSettingsUpdate(input: {
  deviceName: string;
  opsRemark: string;
  alertContactName: string;
  alertContactPhone: string;
}): OpenApiUpdateMerchantDeviceSettingsRequest {
  return {
    deviceName: input.deviceName.trim() || undefined,
    opsRemark: input.opsRemark.trim(),
    alertContactName: input.alertContactName.trim(),
    alertContactPhone: input.alertContactPhone.trim()
  };
}
