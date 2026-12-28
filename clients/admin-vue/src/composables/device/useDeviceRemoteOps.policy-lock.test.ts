import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ref } from 'vue';
import cardSource from '../../components/device/DeviceRemoteOpsCard.vue?raw';
import detailSource from '../../views/devices/DeviceDetailView.vue?raw';
import {
  useDeviceRemoteOps,
  type DeviceRemoteOpsDevice,
  type DeviceRemoteOpsPolicy
} from './useDeviceRemoteOps';

/**
 * 营业锁机开关 / 解锁营业按钮同字段（sales_locked）前端契约：
 * - 策略 GET 乱序或与保存/指令竞态时，旧基线不得盖回本地（整份 PUT 会把
 *   已解除的锁机/禁售静默写回服务端）；
 * - 保存/指令已成功但刷新失败，不得误报保存/指令失败；
 * - UNLOCK 成功先本地同步开关（含清禁售），不等刷新；
 * - 禁售开启时营业锁机开关不可单独关闭（后端 wantLocked=salesLocked||saleForbidden，
 *   单关只会回包弹回），禁售打开本地联动锁机，保存中开关与锁机按钮禁用。
 */
const hoisted = vi.hoisted(() => ({
  request: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
  warning: vi.fn(),
  prompt: vi.fn()
}));

vi.mock('@/api/client', () => ({ api: { request: hoisted.request } }));
vi.mock('element-plus', () => ({
  ElMessage: { success: hoisted.success, error: hoisted.error, warning: hoisted.warning },
  ElMessageBox: { prompt: hoisted.prompt }
}));

function policy(over: Partial<DeviceRemoteOpsPolicy> = {}): DeviceRemoteOpsPolicy {
  return {
    deviceId: 'DEV-1',
    salesLocked: false,
    priceLocked: false,
    skuEditForbidden: false,
    saleForbidden: false,
    ...over
  };
}

function deferred<T>() {
  let resolve!: (v: T) => void;
  let reject!: (e: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function makeOps(loadDetail: () => Promise<void> = async () => {}) {
  return useDeviceRemoteOps({
    deviceId: 'DEV-1',
    device: ref<DeviceRemoteOpsDevice | null>(null),
    canEditDevice: ref(true),
    cmdLoading: ref(''),
    loadDetail
  });
}

beforeEach(() => {
  vi.clearAllMocks();
  hoisted.prompt.mockResolvedValue({ value: '运营原因' });
});

describe('useDeviceRemoteOps 营业锁机竞态与回写', () => {
  it('策略 GET 乱序：慢的旧响应不得覆盖新响应', async () => {
    const slow = deferred<DeviceRemoteOpsPolicy>();
    hoisted.request
      .mockReturnValueOnce(slow.promise)
      .mockResolvedValueOnce(policy({ salesLocked: false }));
    const ops = makeOps();
    const first = ops.loadPolicy(true);
    await ops.loadPolicy(false);
    slow.resolve(policy({ salesLocked: true, saleForbidden: true }));
    await first;
    expect(ops.policy.value?.salesLocked).toBe(false);
    expect(ops.policy.value?.saleForbidden).toBe(false);
    expect(ops.policyLoadFailed.value).toBe(false);
  });

  it('保存前发出的策略 GET 晚到，不得盖回已保存策略', async () => {
    const staleGet = deferred<DeviceRemoteOpsPolicy>();
    hoisted.request
      .mockReturnValueOnce(staleGet.promise) // loadPolicy GET（保存前状态）
      .mockResolvedValueOnce(policy({ salesLocked: false, saleForbidden: false })); // PUT 回包
    const ops = makeOps();
    ops.policy.value = policy({ salesLocked: false, saleForbidden: false });
    const loading = ops.loadPolicy(true);
    await ops.savePolicy();
    staleGet.resolve(policy({ salesLocked: true, saleForbidden: true }));
    await loading;
    expect(ops.policy.value?.salesLocked).toBe(false);
    expect(ops.policy.value?.saleForbidden).toBe(false);
  });

  it('策略保存成功但刷新失败：报已保存+刷新失败，不误报保存失败', async () => {
    hoisted.request.mockResolvedValueOnce(policy({ salesLocked: true }));
    const ops = makeOps(async () => {
      throw new Error('detail down');
    });
    ops.policy.value = policy({ salesLocked: true });
    await ops.savePolicy();
    expect(ops.policy.value?.salesLocked).toBe(true);
    expect(hoisted.success).toHaveBeenCalledWith('策略已更新');
    expect(hoisted.warning).toHaveBeenCalledWith('策略已保存，但页面刷新失败，请手动刷新确认');
    expect(hoisted.error).not.toHaveBeenCalled();
  });

  it('UNLOCK 成功先本地同步开关并清禁售，刷新失败不误报指令失败', async () => {
    hoisted.request.mockResolvedValueOnce({ message: '已解锁，恢复营业', salesLocked: false });
    const ops = makeOps(async () => {
      throw new Error('detail down');
    });
    ops.policy.value = policy({ salesLocked: true, saleForbidden: true });
    await ops.sendCommand('UNLOCK');
    expect(ops.policy.value?.salesLocked).toBe(false);
    expect(ops.policy.value?.saleForbidden).toBe(false);
    expect(hoisted.warning).toHaveBeenCalledWith('指令已下发，但页面刷新失败，请手动刷新确认');
    expect(hoisted.error).not.toHaveBeenCalled();
  });

  it('策略保存中下发 LOCK/UNLOCK 被拒，防整份 PUT 写回锁态', async () => {
    const put = deferred<DeviceRemoteOpsPolicy>();
    hoisted.request.mockReturnValueOnce(put.promise);
    const ops = makeOps();
    ops.policy.value = policy({ priceLocked: true });
    const saving = ops.savePolicy();
    expect(ops.policySaving.value).toBe(true);
    await ops.sendCommand('UNLOCK');
    expect(hoisted.prompt).not.toHaveBeenCalled();
    expect(hoisted.warning).toHaveBeenCalledWith('策略保存中，请稍后再下发锁机指令');
    put.resolve(policy({ priceLocked: true }));
    await saving;
    expect(ops.policySaving.value).toBe(false);
  });
});

describe('远程运维卡片/详情页接线契约', () => {
  it('按钮与开关同读 policy.salesLocked，策略未加载才回退 metrics', () => {
    expect(detailSource).toContain(
      ':sales-locked="policy ? policy.salesLocked : !!metrics?.salesLocked"'
    );
    expect(detailSource).toContain(':policy-saving="policySaving"');
  });

  it('保存中/指令中禁用开关与锁机按钮，禁售时锁机开关不可单独关闭', () => {
    expect(cardSource).toContain('const policySwitchDisabled = computed(');
    expect(cardSource).toContain(':disabled="policySwitchDisabled || policy.saleForbidden"');
    expect(cardSource).toContain('@change="onSaleForbiddenChange"');
    expect(cardSource).toContain('policy.value.salesLocked = true;');
    expect(cardSource.match(/:disabled="policySaving"/g)).toHaveLength(2);
  });
});
