/**
 * 临期 KPI 预拉节流回归：切页签/翻页不连发，焦点变/失败重试不被 TTL 误挡。
 */
import { describe, expect, it } from 'vitest';
import {
  EXPIRY_KPI_PRELOAD_RETRY_MS,
  EXPIRY_KPI_PRELOAD_TTL_MS,
  shouldPreloadExpiryKpi,
  type ExpiryKpiPreloadState
} from './expiry-kpi-preload';

const NOW = 1_000_000;

function state(patch: Partial<ExpiryKpiPreloadState> = {}): ExpiryKpiPreloadState {
  return {
    focus: '',
    lastLoadedAt: null,
    lastLoadedFocus: null,
    lastAttemptAt: null,
    lastAttemptFocus: null,
    failed: false,
    inflightFocus: null,
    ...patch
  };
}

describe('shouldPreloadExpiryKpi', () => {
  it('从未拉过：预拉', () => {
    expect(shouldPreloadExpiryKpi(state(), NOW)).toBe(true);
  });

  it('TTL 内同焦点成功过：不重拉（切页签/翻页不连发）', () => {
    expect(
      shouldPreloadExpiryKpi(state({ lastLoadedAt: NOW - 1_000, lastLoadedFocus: '' }), NOW)
    ).toBe(false);
  });

  it('超过 TTL：重拉保新鲜', () => {
    expect(
      shouldPreloadExpiryKpi(
        state({ lastLoadedAt: NOW - EXPIRY_KPI_PRELOAD_TTL_MS, lastLoadedFocus: '' }),
        NOW
      )
    ).toBe(true);
  });

  it('焦点变了（口径变）：TTL 内也重拉', () => {
    expect(
      shouldPreloadExpiryKpi(
        state({ focus: 'DEV-1', lastLoadedAt: NOW - 1_000, lastLoadedFocus: '' }),
        NOW
      )
    ).toBe(true);
  });

  it('同焦点预拉在途：不重复发', () => {
    expect(shouldPreloadExpiryKpi(state({ inflightFocus: '' }), NOW)).toBe(false);
  });

  it('失败后过重试间隔：可重试；间隔内不连发', () => {
    expect(
      shouldPreloadExpiryKpi(
        state({
          failed: true,
          lastAttemptAt: NOW - EXPIRY_KPI_PRELOAD_RETRY_MS,
          lastAttemptFocus: ''
        }),
        NOW
      )
    ).toBe(true);
    expect(
      shouldPreloadExpiryKpi(
        state({ failed: true, lastAttemptAt: NOW - 1_000, lastAttemptFocus: '' }),
        NOW
      )
    ).toBe(false);
  });

  it('失败且焦点已变：立即按新口径重试', () => {
    expect(
      shouldPreloadExpiryKpi(
        state({
          focus: 'DEV-2',
          failed: true,
          lastAttemptAt: NOW - 1_000,
          lastAttemptFocus: ''
        }),
        NOW
      )
    ).toBe(true);
  });
});
