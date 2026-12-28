import type { ComputedRef, Ref } from 'vue';
import { safeScanCode } from '@aicabinet/shared-uni/safe-uni-call';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { merchantApi } from '@/utils/merchant-api';
import { scanCabinetDeviceId } from '@/utils/scan-cabinet';
import { promptText } from '@/utils/text-prompt';
import type { MerchantDeviceInfo, MerchantSkuPricing } from '@aicabinet/shared-types';

type Task = import('@aicabinet/shared-types').OpenApiReplenishmentTaskDto;
type Line = import('@aicabinet/shared-types').OpenApiReplenishmentTaskLineDto;

type AskConfirm = (opts: {
  title: string;
  content: string;
  confirmText?: string;
  cancelText?: string;
  tone?: 'default' | 'danger';
}) => Promise<boolean>;

/**
 * 补货扫柜 / 扫商品条码。
 */
export function useReplenishmentScan(opts: {
  devices: Ref<MerchantDeviceInfo[]>;
  skus: Ref<MerchantSkuPricing[]>;
  allTasks: Ref<Task[]>;
  selected: Ref<Task | null>;
  lines: Ref<Line[]>;
  linesConfirmed: Ref<boolean>;
  scanning: Ref<boolean>;
  filterDeviceId: Ref<string>;
  status: Ref<string>;
  canRequest: ComputedRef<boolean>;
  askConfirm: AskConfirm;
  openTask: (task: Task) => Promise<void>;
  /** 第四轮 B3：扫码命中任务后自动签到（服务端定位/任务校验不变，失败仍可手动签到） */
  autoCheckIn?: () => Promise<void>;
  /** 扫到无系统任务的柜机时，直接进入该柜的临时补货页 */
  openSelfReplenish?: (deviceId: string) => void;
  adjustQty: (line: Line, delta: number) => boolean;
  ensureSkuCatalog?: () => Promise<void>;
}) {
  async function assertScannedDeviceAllowed(deviceId: string): Promise<boolean> {
    const id = String(deviceId || '')
      .trim()
      .toUpperCase();
    if (!id) return false;
    const localHit = opts.devices.value.some(
      (d) =>
        String(d.deviceId || '')
          .trim()
          .toUpperCase() === id
    );
    if (localHit) return true;
    try {
      await merchantApi.assertReplenishmentDeviceAccess(id);
      return true;
    } catch (e) {
      showLongError(e, '柜机不在您的管辖范围', 3200);
      return false;
    }
  }

  async function verifyCabinetScan() {
    if (opts.scanning.value) return;
    opts.scanning.value = true;
    try {
      const id = await scanCabinetDeviceId();
      if (!id) return;
      if (!(await assertScannedDeviceAllowed(id))) return;
      const expected = String(opts.selected.value?.deviceId || '')
        .trim()
        .toUpperCase();
      const scanned = id.trim().toUpperCase();
      if (!expected) return;
      if (scanned !== expected) {
        await opts.askConfirm({
          title: '柜机不符',
          content: `扫到 ${scanned}，本任务柜机为 ${expected}。请确认是否找错柜。`,
          confirmText: '知道了',
          cancelText: '关闭'
        });
        return;
      }
      showSuccess('柜机核对一致');
      // B3：核对一致即自动签到，省掉再点「现场签到」
      if (!opts.selected.value?.checkInAt) await opts.autoCheckIn?.();
    } finally {
      opts.scanning.value = false;
    }
  }

  function findActiveTaskForDevice(deviceKey: string): Task | undefined {
    return opts.allTasks.value.find(
      (t) =>
        String(t.deviceId || '')
          .trim()
          .toUpperCase() === deviceKey &&
        t.status !== 'COMPLETED' &&
        t.status !== 'CANCELLED'
    );
  }

  async function onScan() {
    if (opts.scanning.value) return;
    opts.scanning.value = true;
    try {
      const id = await scanCabinetDeviceId();
      if (!id) return;
      if (!(await assertScannedDeviceAllowed(id))) return;
      const key = id.trim().toUpperCase();
      opts.filterDeviceId.value = key;
      opts.status.value = '';
      let open = findActiveTaskForDevice(key);
      if (!open && opts.allTasks.value.length >= 100) {
        // allTasks 首屏只有 100 条：该柜进行中任务可能在后续页，只看首屏就转临时补货
        // 会重复建单（与深链定位的翻页扫描同口径）。扫描失败/截断未命中时不转临时补货。
        let scanTruncated = false;
        try {
          for (let p = 1; p <= 10 && !open; p++) {
            const rows = (await merchantApi.replenishmentTasks(undefined, p, 100)) as Task[];
            open = (rows || []).find(
              (t) =>
                String(t.deviceId || '')
                  .trim()
                  .toUpperCase() === key &&
                t.status !== 'COMPLETED' &&
                t.status !== 'CANCELLED'
            );
            if (!rows || rows.length < 100) break;
            if (p === 10) scanTruncated = true;
          }
        } catch {
          showError('任务核对失败，已筛选该柜列表，请下拉刷新确认后再补货');
          return;
        }
        if (!open && scanTruncated) {
          showError('任务较多未核对完，已筛选该柜列表，请翻页确认无进行中任务后再补货');
          return;
        }
      }
      if (open) {
        await opts.openTask(open);
        // B3：扫码到柜即自动签到（定位/距离仍由服务端校验，失败保留手动签到按钮）
        if (!open.checkInAt && !opts.selected.value?.checkInAt) await opts.autoCheckIn?.();
        return;
      }
      // 无系统派发任务≠不能补货：有权限时直接转入该柜的临时补货，避免扫码后只剩一句「没有任务」
      if (opts.canRequest.value && opts.openSelfReplenish) {
        uni.showToast({ title: '该柜暂无任务，已转入临时补货', icon: 'none', duration: 1500 });
        opts.openSelfReplenish(key);
      } else {
        showError(
          opts.canRequest.value ? '该柜暂无任务，已筛选列表' : '该柜暂无任务，当前账号无补货权限'
        );
      }
    } finally {
      opts.scanning.value = false;
    }
  }

  async function readProductBarcode(): Promise<string | null> {
    try {
      // C9：无扫码实现（H5）返回 null，走既有「手输条码」降级
      const res = await safeScanCode();
      return res?.trim() || null;
    } catch (err) {
      const msg = String((err as { errMsg?: string })?.errMsg || '');
      if (/cancel|取消/i.test(msg)) return null;
      return (
        String(
          (await promptText({
            title: '输入商品条码',
            placeholder: '扫描商品包装条码',
            required: true,
            requiredMessage: '条码无效',
            maxLength: 64,
            singleLine: true,
            testId: 'product-barcode-prompt'
          })) || ''
        ).trim() || null
      );
    }
  }

  function findSkuByBarcode(code: string) {
    const key = code.trim().toUpperCase();
    return opts.skus.value.find(
      (s) =>
        String(s.barcode || '')
          .trim()
          .toUpperCase() === key ||
        String(s.skuId || '')
          .trim()
          .toUpperCase() === key
    );
  }

  function findMatchingTaskLine(skuId: string): Line | undefined {
    return opts.lines.value.find(
      (l) => !l.applied && String(l.skuId).toUpperCase() === String(skuId).toUpperCase()
    );
  }

  /** 扫商品条码自动匹配任务明细并 +1；浏览器无法调起扫码时手输条码 */
  async function scanProduct(line: Line) {
    if (
      !opts.canRequest.value ||
      opts.linesConfirmed.value ||
      line.applied ||
      opts.scanning.value
    ) {
      return;
    }
    opts.scanning.value = true;
    try {
      await opts.ensureSkuCatalog?.();
      const code = await readProductBarcode();
      if (!code) return;
      const sku = findSkuByBarcode(code);
      if (!sku?.skuId) {
        showError('未匹配到商品条码');
        return;
      }
      const target = findMatchingTaskLine(sku.skuId);
      if (!target) {
        showError('本次任务不含该商品');
        return;
      }
      // 同 SKU 多行（不同批次/效期）时自动 +1 到第一行会记错批次，必须让操作员在对应行手动调整
      const sameSkuLines = opts.lines.value.filter(
        (l) => !l.applied && String(l.skuId).toUpperCase() === String(sku.skuId).toUpperCase()
      );
      if (sameSkuLines.length > 1) {
        showError('该商品有多个批次行，请在对应批次行手动调整数量');
        return;
      }
      // R-14：门禁拦截/已达上限时 adjustQty 返回 false，不能仍提示「已扫」成功。
      const applied = opts.adjustQty(target, 1);
      if (!applied) {
        showError('请先签到并开门后再扫码，或该商品已达可补上限');
        return;
      }
      showSuccess(`已扫 ${sku.skuName || target.skuId}`);
    } finally {
      opts.scanning.value = false;
    }
  }

  return {
    verifyCabinetScan,
    onScan,
    scanProduct
  };
}
