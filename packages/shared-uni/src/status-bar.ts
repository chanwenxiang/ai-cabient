/**
 * 自定义顶栏状态栏占位（px）。
 * 小程序 / App：用真实 statusBarHeight；H5 桌面常为 0，回退 44 以模拟手机框。
 */
/**
 * 窗口信息读取：优先官方新 API getWindowInfo（基础库 2.20.1+），
 * 替代已弃用的 getSystemInfoSync（工具台持续告警）；旧基础库走同步回退。
 */
export function readWindowInfo(): {
  statusBarHeight?: number;
  windowWidth?: number;
  windowHeight?: number;
} | null {
  try {
    if (typeof uni.getWindowInfo === 'function') {
      return uni.getWindowInfo() as {
        statusBarHeight?: number;
        windowWidth?: number;
        windowHeight?: number;
      };
    }
  } catch {
    /* fall through */
  }
  try {
    return uni.getSystemInfoSync() as {
      statusBarHeight?: number;
      windowWidth?: number;
      windowHeight?: number;
    };
  } catch {
    return null;
  }
}

export function getStatusBarPadPx(fallbackWhenZero = 44, fallbackOnError = 20): number {
  try {
    const h = Number(readWindowInfo()?.statusBarHeight) || 0;
    if (h > 0) return h;
    return fallbackWhenZero;
  } catch {
    return fallbackOnError;
  }
}

/**
 * 自定义导航落地页：内容从微信胶囊下方开始。
 * 胶囊 API 未就绪时，用「状态栏 + 胶囊行」估算，避免 env(safe-area) 在微信里为 0。
 */
export function getBelowCapsulePadPx(extraAfterCapsule = 8): number {
  try {
    if (typeof uni.getMenuButtonBoundingClientRect === 'function') {
      const menu = uni.getMenuButtonBoundingClientRect();
      const bottom = Number(menu?.bottom) || 0;
      const top = Number(menu?.top) || 0;
      const height = Number(menu?.height) || 0;
      if (bottom > 20) return Math.ceil(bottom + extraAfterCapsule);
      if (top > 0 && height > 0) return Math.ceil(top + height + extraAfterCapsule);
    }
  } catch {
    /* fall through */
  }
  try {
    const status = Number(readWindowInfo()?.statusBarHeight) || 0;
    // 胶囊高约 32px，与状态栏之间约 6–8px
    if (status > 0) return Math.ceil(status + 32 + 8 + extraAfterCapsule);
  } catch {
    /* fall through */
  }
  return 88 + extraAfterCapsule;
}

/** 自定义顶栏右侧避让微信胶囊的宽度（px）。 */
export function getCapsuleRightGutterPx(): number {
  try {
    if (typeof uni.getMenuButtonBoundingClientRect === 'function') {
      const menu = uni.getMenuButtonBoundingClientRect();
      const winW = Number(readWindowInfo()?.windowWidth) || 375;
      const left = Number(menu?.left) || 0;
      if (left > 0) return Math.max(16, Math.ceil(winW - left + 8));
    }
  } catch {
    /* fall through */
  }
  return 96;
}

/** 顶栏最小高度（px）：胶囊几何取不到时的保底，须与 app-nav-bar.vue 里 .app-nav 的 min-height 一致 */
export const NAV_MIN_HEIGHT_PX = 76;

/**
 * 自定义顶栏的几何（px 数值，单源）：paddingTop≈胶囊 top，行高≈胶囊高，右侧预留胶囊宽度。
 * 顶栏组件与需要贴着顶栏吸顶的页面（如柜机页筛选栏）都从这里取，保证口径一致。
 */
export function readNavMetrics(): {
  paddingTop: number;
  rowHeight: number;
  sideMin: number;
  /** 顶栏整体高度：paddingTop + 行高，且不低于 NAV_MIN_HEIGHT_PX */
  total: number;
} {
  let paddingTop = 0;
  let rowHeight = 0;
  let sideMin = 96;
  try {
    if (typeof uni.getMenuButtonBoundingClientRect === 'function') {
      const menu = uni.getMenuButtonBoundingClientRect();
      const winW = Number(readWindowInfo()?.windowWidth) || 375;
      const top = Number(menu?.top) || 0;
      const height = Number(menu?.height) || 0;
      const left = Number(menu?.left) || 0;
      if (top > 0) paddingTop = Math.ceil(top);
      if (height > 0) rowHeight = Math.ceil(height);
      if (left > 0) sideMin = Math.max(44, Math.ceil(winW - left + 8));
    }
  } catch {
    /* fall through */
  }
  if (paddingTop < 20) {
    try {
      paddingTop = getStatusBarPadPx();
    } catch {
      paddingTop = 44;
    }
  }
  if (paddingTop < 20) paddingTop = 44;
  if (rowHeight < 28) rowHeight = 32;
  return {
    paddingTop,
    rowHeight,
    sideMin,
    total: Math.max(NAV_MIN_HEIGHT_PX, paddingTop + rowHeight)
  };
}

/** 自定义顶栏在页面上的原生占位：组件挂不上时也不能让正文顶进胶囊 */
export function getCustomNavPlaceStyle(): {
  minHeight: string;
  background: string;
  width: string;
  boxSizing: 'border-box';
  flexShrink: number;
} {
  return {
    minHeight: `${getBelowCapsulePadPx(0)}px`,
    background: '#115e59',
    width: '100%',
    boxSizing: 'border-box',
    flexShrink: 0
  };
}
