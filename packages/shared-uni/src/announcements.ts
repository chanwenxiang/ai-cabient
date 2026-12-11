import { ref } from 'vue';
import { formatDateTimeMinute } from './format';
import { announcementReadMap, markAnnouncementRead } from './announcement-read';
import type { AnnouncementDto } from '@aicabinet/shared-types';

export interface AnnouncementsListOptions {
  /** 摘要截断长度（字符），两端默认 80 */
  previewMax?: number;
}

/** 公告列表页共享逻辑：加载/未读/预览/优先级/跳详情。 */
export function useAnnouncementsList(
  fetchList: () => Promise<AnnouncementDto[]>,
  options: AnnouncementsListOptions = {}
) {
  const previewMax = options.previewMax ?? 80;
  const loading = ref(true);
  const error = ref('');
  const list = ref<AnnouncementDto[]>([]);
  const readMap = ref<Record<string, number>>({});
  /**
   * 🔴 2026-12-10 审查 P3：代际守卫（consumer-mp / merchant-mp 共用）。
   * 原先无守卫：onShow 触发的多次 load 并发时，旧响应可以覆盖新列表。
   */
  let loadSeq = 0;

  function unread(id?: number) {
    return id != null && readMap.value[String(id)] == null;
  }

  async function load() {
    const seq = ++loadSeq;
    // 已有列表时静默刷新，避免返回/切页时整页先缩成「加载中」再撑开
    if (!list.value.length) loading.value = true;
    error.value = '';
    try {
      const next = (await fetchList()) || [];
      if (seq !== loadSeq) return;
      list.value = next;
      readMap.value = announcementReadMap();
    } catch (e) {
      if (seq !== loadSeq) return;
      // MA-575：有列表时刷新失败也要保留 error（原先显式清空 → 零提示），由消费页决定展示；旧列表保留不丢
      error.value = e instanceof Error ? e.message : '加载失败';
      if (!list.value.length) list.value = [];
    } finally {
      // 迟到的旧请求不得把新请求的 loading 提前关掉
      if (seq === loadSeq) loading.value = false;
    }
  }

  function goDetail(id?: number) {
    if (!id) return;
    uni.navigateTo({ url: `/pages/announcements/detail?id=${id}` });
  }

  function formatTime(t?: string) {
    return formatDateTimeMinute(t, '');
  }

  function previewText(content?: string) {
    const text = String(content || '')
      .replace(/\s+/g, ' ')
      .trim();
    return text.length > previewMax ? `${text.slice(0, previewMax)}…` : text;
  }

  function priorityLabel(p?: string) {
    if (p === 'URGENT') return '紧急';
    if (p === 'HIGH') return '重要';
    return '';
  }

  function priorityClass(p?: string) {
    if (p === 'URGENT') return 'urgent';
    if (p === 'HIGH') return 'high';
    return '';
  }

  return {
    loading,
    error,
    list,
    unread,
    load,
    goDetail,
    formatTime,
    previewText,
    priorityLabel,
    priorityClass
  };
}

/** 公告详情页共享逻辑：加载/标记已读/优先级。 */
export function useAnnouncementDetail(
  fetchDetail: (id: number) => Promise<AnnouncementDto | null | undefined>
) {
  const loading = ref(true);
  const error = ref('');
  /**
   * MA-035：区分「入口没带公告编号」与「公告真的不存在/网络失败」。
   * 前者重试读的还是那个空 id ⇒ 必然再失败一次，所以此时既不能给「请检查网络后重试」的
   * 提示，也不能挂重试按钮（同族判据见 device-detail「参数缺失属入口问题，不是网络故障」）。
   */
  const missingId = ref(false);
  /**
   * MA-501：区分「服务端明确 404（公告不存在/已下线）」与「网络/其他瞬时失败」。
   * 前者重试读的还是同一个 id ⇒ 必然再 404，重试按钮承诺做不到（同 MA-035 判据）；
   * 此时两端都改给「返回公告列表」指路，不给重试。
   */
  const notFound = ref(false);
  const item = ref<AnnouncementDto | null>(null);
  let announceId = 0;

  async function load(id?: number) {
    if (typeof id === 'number') announceId = id;
    if (!announceId) {
      loading.value = false;
      missingId.value = true;
      error.value = '缺少公告编号';
      return;
    }
    missingId.value = false;
    notFound.value = false;
    loading.value = !item.value;
    error.value = '';
    try {
      item.value = (await fetchDetail(announceId)) ?? null;
      markAnnouncementRead(item.value?.announceId);
    } catch (e) {
      if (!item.value) {
        item.value = null;
        // mp 请求层（createMpApiError）把 HTTP 状态码挂在 e.status 上；404 ⇒ 不可恢复。
        notFound.value = (e as { status?: number }).status === 404;
        error.value = e instanceof Error ? e.message : '加载失败';
      }
    } finally {
      loading.value = false;
    }
  }

  function formatTime(t?: string) {
    return formatDateTimeMinute(t, '暂无');
  }

  function priorityLabel(p?: string) {
    if (p === 'URGENT') return '紧急';
    if (p === 'HIGH') return '重要';
    return '';
  }

  function priorityClass(p?: string) {
    if (p === 'URGENT') return 'urgent';
    if (p === 'HIGH') return 'high';
    return '';
  }

  return {
    loading,
    error,
    missingId,
    notFound,
    item,
    load,
    formatTime,
    priorityLabel,
    priorityClass
  };
}
