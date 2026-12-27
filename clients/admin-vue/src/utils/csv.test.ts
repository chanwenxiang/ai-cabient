import { describe, expect, it } from 'vitest';
import {
  csvRowsToObjects,
  decodeCsvBytes,
  escapeCsvCell,
  maskCsvPiiCell,
  parseCsv,
  toCsv
} from '@/utils/csv';

describe('maskCsvPiiCell', () => {
  it('masks whole-cell phone/email/id-card, keeps barcodes and order numbers', () => {
    expect(maskCsvPiiCell('13900000001')).toBe('139****0001');
    expect(maskCsvPiiCell('zhangsan@example.com')).toBe('z***@example.com');
    expect(maskCsvPiiCell('110101199001011234')).toBe('110***********1234');
    expect(maskCsvPiiCell('6901234567890')).toBe('6901234567890');
    expect(maskCsvPiiCell(13900000001)).toBe(13900000001);
    expect(toCsv(['电话'], [['13900000001']])).toContain('139****0001');
    expect(toCsv(['电话'], [['13900000001']])).not.toContain('13900000001');
  });

  it('masks PII embedded in free text, keeps names and long codes', () => {
    expect(maskCsvPiiCell('联系人 13900000001 备用')).toBe('联系人 139****0001 备用');
    expect(maskCsvPiiCell('邮箱 zhangsan@example.com')).toBe('邮箱 z***@example.com');
    expect(maskCsvPiiCell('证件 110101199001011234')).toBe('证件 110***********1234');
    expect(maskCsvPiiCell('税号 91310115MA1K3X5678')).toBe('税号 9131****5678');
    expect(maskCsvPiiCell('前海易购')).toBe('前海易购');
    expect(maskCsvPiiCell('单号1790508321710280131581')).toBe('单号1790508321710280131581');
    // 自由文本公式前缀 + 嵌入手机号：脱敏后仍被 escapeCsvCell 中和
    expect(toCsv(['备注'], [['=cmd 13900000001']])).toContain("'=cmd 139****0001");
  });

  it('masks phone variants, landline, grouped card and lowercase tax no', () => {
    expect(maskCsvPiiCell('电话 +86 13900000001')).toBe('电话 139****0001');
    expect(maskCsvPiiCell('电话 139 0000 0001')).toBe('电话 139****0001');
    expect(maskCsvPiiCell('电话 139-0000-0001')).toBe('电话 139****0001');
    expect(maskCsvPiiCell('座机 010-12345678')).toBe('座机 010-****5678');
    expect(maskCsvPiiCell('卡 6222 0212 3456 7890')).toBe('卡 ****7890');
    expect(maskCsvPiiCell('税号 91310115ma1k3x5678')).toBe('税号 9131****5678');
    // 日期/条码/长单号不误伤
    expect(maskCsvPiiCell('2026-12-27')).toBe('2026-12-27');
    expect(maskCsvPiiCell('6901234567890')).toBe('6901234567890');
  });
});

/** 第19轮C面：CSV 公式注入前导空白绕过 / 引号语义 / 表头重复 / GBK 解码。 */
describe('escapeCsvCell', () => {
  it('neutralizes formula after leading blanks', () => {
    expect(escapeCsvCell(' =cmd')).toBe("' =cmd");
    expect(escapeCsvCell('\t=cmd')).toBe("'\t=cmd");
    expect(escapeCsvCell('=SUM(A1)')).toBe("'=SUM(A1)");
  });

  it('keeps plain negative decimal numeric', () => {
    expect(escapeCsvCell('-500.00')).toBe('-500.00');
    expect(escapeCsvCell('-1+2')).toBe("'-1+2");
  });
});

describe('parseCsv', () => {
  it('treats mid-cell quote as literal', () => {
    expect(parseCsv('名称,数量\n12"寸蛋糕,2\n矿泉水,5')).toEqual([
      ['名称', '数量'],
      ['12"寸蛋糕', '2'],
      ['矿泉水', '5']
    ]);
  });

  it('rejects unterminated quote', () => {
    expect(() => parseCsv('名称,数量\n"冰红茶,3')).toThrow('引号未闭合');
  });

  it('still supports quoted commas and escaped quotes', () => {
    expect(parseCsv('名称,备注\n"冰,红茶","say ""hi"""')).toEqual([
      ['名称', '备注'],
      ['冰,红茶', 'say "hi"']
    ]);
  });
});

describe('csvRowsToObjects', () => {
  it('rejects duplicate headers and extra columns', () => {
    expect(() =>
      csvRowsToObjects([
        ['名称', '名称'],
        ['a', 'b']
      ])
    ).toThrow('重复');
    expect(() => csvRowsToObjects([['名称'], ['a', '多余']])).toThrow('列数多于表头');
  });
});

describe('decodeCsvBytes', () => {
  it('decodes utf-8 and falls back to gb18030', () => {
    const utf8 = new TextEncoder().encode('仓库名称');
    expect(decodeCsvBytes(utf8.buffer as ArrayBuffer)).toBe('仓库名称');
    // GBK 编码的「仓库」字节
    const gbk = new Uint8Array([0xb2, 0xd6, 0xbf, 0xe2]);
    expect(decodeCsvBytes(gbk.buffer as ArrayBuffer)).toBe('仓库');
  });
});
