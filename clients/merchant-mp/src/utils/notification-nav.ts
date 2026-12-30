/**
 * 消息中心 DEVICE/ALERT 通知定位（纯函数，禁止依赖 uni / merchantApi）。
 *
 * 语义核实（2026-12-30）：后端站内信写入面（NotificationService 商户直发/
 * 模板发送、OpsExceptionService、MerchantNotifyService、
 * MerchantDeviceIncidentNotifyService）未发现 bizType=DEVICE/ALERT 的
 * 商户站内信写入点——设备离线/停售走微信订阅消息与待办，不落站内信；
 * DEVICE/ALERT 行只可能来自存量/手工/历史模板。前端中危 52 已按
 * 「bizId=柜机定位键」把该类通知交接给待办页按柜筛选，本次按跳转落
 * 当前记录规则收口为直达柜机详情：bizId 即 deviceId，详情页以 id 入参
 * 加载该柜（无权/不存在时详情页明示错误，不打开全部柜机冒充定位）。
 * 存量兼容：无 bizId 的 DEVICE/ALERT 通知无定位键，进待办并清旧筛选；
 * bizId 若不是可访问柜机，详情页报错指路柜机列表，不静默落全部数据。
 */

export type DeviceNotificationTarget =
  { kind: 'device-detail'; deviceId: string; url: string } | { kind: 'alerts' };

export function deviceNotificationTarget(
  bizType?: string | null,
  bizId?: string | number | null
): DeviceNotificationTarget {
  const type = String(bizType || '')
    .trim()
    .toUpperCase();
  const deviceId = String(bizId ?? '').trim();
  if ((type === 'DEVICE' || type === 'ALERT') && deviceId) {
    // 柜机详情页入参名为 id（device-detail onLoad 读 opts.id，兼容 deviceId 别名）
    return {
      kind: 'device-detail',
      deviceId,
      url: `/pages/device-detail/device-detail?id=${encodeURIComponent(deviceId)}`
    };
  }
  return { kind: 'alerts' };
}
