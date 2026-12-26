/**
 * 开门录像同意撤回入口判据与文案（我的页「服务协议」分组）。
 * 同意状态只认服务端 GET /consents/video-recording，前端无本地同意缓存
 * （开门链每次查服务端），故撤回后无需清本地缓存，下次开门自然弹勾选窗。
 * 状态未知/查询失败时不假报已同意或未同意。
 */

export type VideoConsentStatusView = {
  consented: boolean;
  version?: string;
  consentedAt?: string | null;
};

/** 入口仅登录后可见：撤回接口只认登录态 userId，未登录无可撤回的同意。 */
export function videoConsentEntryVisible(authed: boolean): boolean {
  return authed === true;
}

/** 仅已确认同意、且不在撤回/查询进行中时，才允许走二次确认撤回。 */
export function canWithdrawVideoConsent(input: {
  authed: boolean;
  busy: boolean;
  loading: boolean;
  status: VideoConsentStatusView | null;
}): boolean {
  return (
    input.authed === true &&
    !input.busy &&
    !input.loading &&
    input.status?.consented === true
  );
}

/** 菜单行副标题：如实呈现服务端状态，未知/失败不冒充任一状态。 */
export function videoConsentStatusDesc(input: {
  busy: boolean;
  loading: boolean;
  loadFailed: boolean;
  status: VideoConsentStatusView | null;
}): string {
  if (input.busy) return '撤回中…';
  if (input.status?.consented === true) return '已同意开门录像 · 点击可撤回';
  if (input.status?.consented === false) return '未同意 · 开门前需同意录像告知';
  if (input.loading) return '正在确认同意状态…';
  if (input.loadFailed) return '同意状态确认失败 · 点击重试';
  return '查看录像同意状态';
}

/** 二次确认文案：明示撤回后果——下次开门须重新同意，否则无法开门。 */
export function videoConsentWithdrawConfirm(): {
  title: string;
  content: string;
  confirmText: string;
} {
  return {
    title: '撤回录像同意',
    content:
      '撤回后，下次开门前需重新阅读并同意开门录像告知，未同意将无法开门购物。确定撤回吗？',
    confirmText: '确认撤回'
  };
}

/** 撤回成功判据：只认服务端回包 consented=false，不凭请求发出就报成功。 */
export function isVideoConsentWithdrawn(
  status: VideoConsentStatusView | null | undefined
): boolean {
  return status?.consented === false;
}
