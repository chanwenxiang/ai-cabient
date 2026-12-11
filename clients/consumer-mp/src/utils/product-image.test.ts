import { describe, expect, it } from 'vitest';
import {
  absoluteImageUrl,
  cleanLineSummary,
  firstProductName,
  thumbUrl
} from '@aicabinet/shared-uni/product-image';

/**
 * 共享 `product-image` 的判据（2026-12-10 审查 P3）。
 *
 * 要守住的是「OSS 缩略参数不能拼出畸形串」：`thumbUrl(url)` 不传宽高时，
 * 旧实现会产出 `x-oss-process=image/resize,m_lfit,`（尾逗号、无尺寸），
 * OSS 判非法（400）⇒ 裂图。现改为「无宽高就不追加参数」。
 *
 * 判据用「已知 OSS 域名 + 具体参数串」钉死，避免只看「有没有追加」这种弱判据。
 */

const OSS = 'https://bucket.oss-cn-shenzhen.aliyuncs.com/a.jpg';

describe('thumbUrl / absoluteImageUrl · OSS 缩略参数', () => {
  it('无宽高 ⇒ 原样返回（不得拼出 image/resize,m_lfit, 这种畸形串）', () => {
    expect(thumbUrl(OSS)).toBe(OSS);
    expect(absoluteImageUrl(OSS, {})).toBe(OSS);
    expect(thumbUrl(OSS)).not.toContain('x-oss-process');
  });

  it('仅宽 ⇒ m_lfit + w_', () => {
    expect(thumbUrl(OSS, 400)).toBe(`${OSS}?x-oss-process=image/resize,m_lfit,w_400`);
  });

  it('宽 + 高 ⇒ m_fill + w_ + h_', () => {
    expect(thumbUrl(OSS, 200, 200)).toBe(`${OSS}?x-oss-process=image/resize,m_fill,w_200,h_200`);
  });

  it('已带 x-oss-process ⇒ 不重复追加', () => {
    const already = `${OSS}?x-oss-process=image/resize,m_lfit,w_100`;
    expect(thumbUrl(already, 400)).toBe(already);
  });

  it('非 OSS 域名 ⇒ 原样返回', () => {
    const other = 'https://cdn.example.com/a.jpg';
    expect(thumbUrl(other, 400)).toBe(other);
  });

  it('相对路径 ⇒ 只补基址，不追加 OSS 参数', () => {
    const out = absoluteImageUrl('/api/v2/media/x.png', { width: 400 });
    expect(out.endsWith('/api/v2/media/x.png')).toBe(true);
    expect(out).not.toContain('x-oss-process');
  });

  it('空值 ⇒ 空串', () => {
    expect(absoluteImageUrl('')).toBe('');
    expect(absoluteImageUrl(null)).toBe('');
  });
});

describe('订单摘要文本解析', () => {
  it('firstProductName 取第一个商品名并去掉数量后缀', () => {
    expect(firstProductName('可口可乐 x1、矿泉水 x2')).toBe('可口可乐');
    expect(firstProductName('')).toBe('');
  });

  it('cleanLineSummary 去掉批次/货道内部码', () => {
    expect(cleanLineSummary('可乐 x1 @B-WH-01')).toBe('可乐 x1');
    expect(cleanLineSummary(null)).toBe('');
  });
});
