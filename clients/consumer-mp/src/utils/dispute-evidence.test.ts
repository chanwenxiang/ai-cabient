import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

/**
 * 争议附图（选图 / 逐张上传 / 回滚 / 下载缓存 / URL 拼接）判据。
 *
 * 背景（2026-12-10 §17 覆盖建议）：本模块 146 行是那批里逻辑最重的一个，此前**没有单测**，
 * 只有 `order-appeal.test.ts` 间接钉住「上传中不得提交」一条。
 *
 * vitest 跑在 `environment: 'node'`：`uni` 由本文件按用例打桩，`consumer-api` / `notify`
 * 用 `vi.mock` 隔离（前者会拖进整条请求层）。
 */
const mocks = vi.hoisted(() => ({
  uploadDisputeEvidence: vi.fn(),
  showError: vi.fn(),
  showLongError: vi.fn(),
  getConsumerToken: vi.fn(() => 'tok-1')
}));

vi.mock('@/utils/consumer-api', () => ({
  consumerApi: { uploadDisputeEvidence: mocks.uploadDisputeEvidence },
  getConsumerToken: mocks.getConsumerToken
}));
vi.mock('@/utils/notify', () => ({
  showError: mocks.showError,
  showLongError: mocks.showLongError
}));

import { API_BASE_URL } from '@/config/api';
import {
  absoluteEvidenceUrl,
  evidenceFileIds,
  fetchEvidenceLocalPath,
  pickAndUploadEvidence,
  previewEvidenceSrc,
  removeEvidenceAt,
  type LocalEvidence
} from './dispute-evidence';

const base = API_BASE_URL.replace(/\/$/, '');

type UniCallOptions = {
  success?: (res: unknown) => void;
  fail?: (err: unknown) => void;
  [key: string]: unknown;
};
type UniStub = {
  chooseImage?: (o: UniCallOptions) => void;
  getFileInfo?: (o: UniCallOptions) => void;
  downloadFile?: (o: UniCallOptions) => void;
};

function setUni(stub: UniStub) {
  (globalThis as unknown as { uni?: UniStub }).uni = stub;
}

beforeEach(() => {
  mocks.uploadDisputeEvidence.mockReset();
  mocks.showError.mockClear();
  mocks.showLongError.mockClear();
  mocks.getConsumerToken.mockClear();
  mocks.getConsumerToken.mockReturnValue('tok-1');
});

afterEach(() => {
  delete (globalThis as unknown as { uni?: UniStub }).uni;
});

describe('evidenceFileIds', () => {
  it('只保留正整数 fileId（缺字段 / 0 / 负数 / 非数字一律剔除）', () => {
    const items = [
      { localPath: 'a', fileId: 7 },
      { localPath: 'b' },
      { localPath: 'c', fileId: 0 },
      { localPath: 'd', fileId: -3 },
      { localPath: 'e', fileId: '9' as unknown as number }
    ] as LocalEvidence[];
    expect(evidenceFileIds(items)).toEqual([7]);
  });

  it('空数组 ⇒ 空（提交体不带 evidenceFileIds 之外的脏值）', () => {
    expect(evidenceFileIds([])).toEqual([]);
  });
});

describe('absoluteEvidenceUrl', () => {
  it('空 / 未定义 ⇒ 空串（不拼 base，避免把 base 单独当图片地址）', () => {
    expect(absoluteEvidenceUrl()).toBe('');
    expect(absoluteEvidenceUrl('')).toBe('');
  });

  it('http(s) 原样返回', () => {
    expect(absoluteEvidenceUrl('https://cdn.x/y.png')).toBe('https://cdn.x/y.png');
    expect(absoluteEvidenceUrl('http://cdn.x/y.png')).toBe('http://cdn.x/y.png');
  });

  it('相对路径按 base 拼接，且不出现双斜杠', () => {
    expect(absoluteEvidenceUrl('/files/1.png')).toBe(`${base}/files/1.png`);
    expect(absoluteEvidenceUrl('files/1.png')).toBe(`${base}/files/1.png`);
  });
});

describe('previewEvidenceSrc', () => {
  it('优先本地路径（上传中占位也能预览）', () => {
    expect(previewEvidenceSrc({ localPath: 'wxfile://tmp/a.png', uploading: true })).toBe(
      'wxfile://tmp/a.png'
    );
  });

  it('无本地路径时回退绝对 URL', () => {
    expect(previewEvidenceSrc({ localPath: '', url: '/files/1.png' })).toBe(`${base}/files/1.png`);
  });

  it('两者皆无 ⇒ 空串（调用方须自行占位，不得渲染空 src 的可点图片）', () => {
    expect(previewEvidenceSrc({ localPath: '' })).toBe('');
  });
});

describe('removeEvidenceAt', () => {
  it('按索引删除；越界 / 负索引不改动原列表', () => {
    const items = [{ localPath: 'a' }, { localPath: 'b' }] as LocalEvidence[];
    expect(removeEvidenceAt(items, 0).map((i) => i.localPath)).toEqual(['b']);
    expect(removeEvidenceAt(items, 5).map((i) => i.localPath)).toEqual(['a', 'b']);
    expect(removeEvidenceAt(items, -1).map((i) => i.localPath)).toEqual(['a', 'b']);
  });
});

describe('pickAndUploadEvidence', () => {
  it('已满 maxCount ⇒ 提示并直接返回当前列表，不开选图', async () => {
    const chooseImage = vi.fn();
    setUni({ chooseImage });
    const current = [{ localPath: 'a' }, { localPath: 'b' }] as LocalEvidence[];
    const out = await pickAndUploadEvidence(current, 2);
    expect(out).toBe(current);
    expect(mocks.showError).toHaveBeenCalledWith('最多 2 张');
    expect(chooseImage).not.toHaveBeenCalled();
  });

  it('🔴 选图单航班闸：并发第二次调用直接返回当前列表，chooseImage 只调一次', async () => {
    let release: (() => void) | undefined;
    const chooseImage = vi.fn((o: UniCallOptions) => {
      release = () => (o.success as (r: unknown) => void)({ tempFilePaths: ['p1'] });
    });
    setUni({ chooseImage });
    mocks.uploadDisputeEvidence.mockImplementation(async () => ({ fileId: 1, url: '/f/1' }));

    const first = pickAndUploadEvidence([], 5);
    const second = await pickAndUploadEvidence([{ localPath: 'x' }] as LocalEvidence[], 5);

    expect(second).toEqual([{ localPath: 'x' }]);
    expect(chooseImage).toHaveBeenCalledTimes(1);

    release?.();
    await first;
    expect(chooseImage).toHaveBeenCalledTimes(1);
  });

  it('拒绝相册授权 ⇒ 明确提示，不静默', async () => {
    setUni({
      chooseImage: (o) => (o.fail as (e: unknown) => void)({ errMsg: 'chooseImage:fail auth deny' })
    });
    const current: LocalEvidence[] = [];
    const out = await pickAndUploadEvidence(current, 5);
    expect(out).toBe(current);
    expect(mocks.showError).toHaveBeenCalledTimes(1);
    expect(String(mocks.showError.mock.calls[0][0])).toContain('相册权限');
  });

  it('用户取消 / 空数组 ⇒ 原样返回，不提示', async () => {
    setUni({
      chooseImage: (o) => (o.success as (r: unknown) => void)({ tempFilePaths: [] })
    });
    const current: LocalEvidence[] = [];
    const out = await pickAndUploadEvidence(current, 5);
    expect(out).toBe(current);
    expect(mocks.showError).not.toHaveBeenCalled();
  });

  it('逐张上传：占位先可见（uploading=true），成功后回填 fileId/url，每次变化都回传', async () => {
    setUni({
      chooseImage: (o) => (o.success as (r: unknown) => void)({ tempFilePaths: ['p1', 'p2'] })
    });
    mocks.uploadDisputeEvidence.mockImplementation(async (p: string) => ({
      fileId: p === 'p1' ? 11 : 12,
      url: `/files/${p}`
    }));

    const snapshots: LocalEvidence[][] = [];
    // 回调拿到的是同一批对象引用（占位后续会被就地回填），故这里逐项浅拷贝留证
    const out = await pickAndUploadEvidence([], 5, (items) =>
      snapshots.push(items.map((i) => ({ ...i })))
    );

    expect(out.map((i) => i.fileId)).toEqual([11, 12]);
    expect(out.every((i) => i.uploading === false)).toBe(true);
    expect(out.map((i) => i.url)).toEqual([`${base}/files/p1`, `${base}/files/p2`]);
    // 每次变化都要回传：否则页面看不到「上传中」态、拦不住提交
    expect(snapshots.length).toBe(4);
    expect(snapshots[0][0].uploading).toBe(true);
    expect(snapshots[1][0].uploading).toBe(false);
  });

  it('🔴 单张失败只回滚自己（其余保留）并提示', async () => {
    setUni({
      chooseImage: (o) => (o.success as (r: unknown) => void)({ tempFilePaths: ['p1', 'p2'] })
    });
    mocks.uploadDisputeEvidence.mockImplementation(async (p: string) => {
      if (p === 'p1') throw new Error('上传炸了');
      return { fileId: 12, url: '/files/p2' };
    });

    const out = await pickAndUploadEvidence([], 5);
    expect(out.map((i) => i.localPath)).toEqual(['p2']);
    // MA-580：服务端/本地错误消息改走 showLongError（长文案走 modal 全文）
    expect(mocks.showLongError).toHaveBeenCalledWith(expect.any(Error), '图片上传失败');
    expect(mocks.showError).not.toHaveBeenCalled();
  });

  it('超过大小上限的图片被跳过（不占位、不上传）', async () => {
    setUni({
      chooseImage: (o) => (o.success as (r: unknown) => void)({ tempFilePaths: ['big', 'ok'] }),
      getFileInfo: (o) =>
        (o.success as (r: unknown) => void)({
          size: o.filePath === 'big' ? 6 * 1024 * 1024 : 1024
        })
    });
    mocks.uploadDisputeEvidence.mockImplementation(async () => ({ fileId: 1, url: '/f/1' }));

    const out = await pickAndUploadEvidence([], 5);
    expect(out.map((i) => i.localPath)).toEqual(['ok']);
    expect(mocks.showLongError).toHaveBeenCalledTimes(1);
    expect(String(mocks.showLongError.mock.calls[0][0])).toContain('5MB');
  });

  it('finally 复位单航班闸（结束后可再次进入）', async () => {
    const chooseImage = vi.fn((o: UniCallOptions) =>
      (o.success as (r: unknown) => void)({ tempFilePaths: [] })
    );
    setUni({ chooseImage });
    await pickAndUploadEvidence([], 5);
    await pickAndUploadEvidence([], 5);
    expect(chooseImage).toHaveBeenCalledTimes(2);
  });
});

describe('fetchEvidenceLocalPath', () => {
  it('无 url ⇒ 空串，不发请求', async () => {
    const downloadFile = vi.fn();
    setUni({ downloadFile });
    expect(await fetchEvidenceLocalPath()).toBe('');
    expect(downloadFile).not.toHaveBeenCalled();
  });

  it('2xx + 临时路径 ⇒ 返回本地路径并写缓存（同 URL 第二次不再下载），token 只进 header', async () => {
    const downloadFile = vi.fn((o: UniCallOptions) =>
      (o.success as (r: unknown) => void)({ statusCode: 200, tempFilePath: 'wxfile://tmp/e1' })
    );
    setUni({ downloadFile });

    expect(await fetchEvidenceLocalPath('/files/e1.png')).toBe('wxfile://tmp/e1');
    expect(await fetchEvidenceLocalPath('/files/e1.png')).toBe('wxfile://tmp/e1');
    expect(downloadFile).toHaveBeenCalledTimes(1);

    const call = downloadFile.mock.calls[0][0] as { url: string; header: Record<string, string> };
    expect(call.header.Authorization).toBe('Bearer tok-1');
    // C-7：token 不得拼进 URL（会落日志）
    expect(call.url).not.toContain('tok-1');
  });

  it('非 2xx / 无临时路径 ⇒ 空串且不写负缓存（下次仍会重试）', async () => {
    let n = 0;
    const downloadFile = vi.fn((o: UniCallOptions) => {
      n += 1;
      const ok = o.success as (r: unknown) => void;
      if (n === 1) ok({ statusCode: 403 });
      else ok({ statusCode: 200, tempFilePath: 'wxfile://tmp/e2' });
    });
    setUni({ downloadFile });

    expect(await fetchEvidenceLocalPath('/files/e2.png')).toBe('');
    expect(await fetchEvidenceLocalPath('/files/e2.png')).toBe('wxfile://tmp/e2');
    expect(downloadFile).toHaveBeenCalledTimes(2);
  });

  it('downloadFile fail ⇒ 空串', async () => {
    setUni({ downloadFile: (o) => (o.fail as (e: unknown) => void)({ errMsg: 'boom' }) });
    expect(await fetchEvidenceLocalPath('/files/e3.png')).toBe('');
  });
});
