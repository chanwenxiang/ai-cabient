import { describe, expect, it } from 'vitest';
import { csvRowsToObjects, decodeCsvBytes, escapeCsvCell, parseCsv } from '@/utils/csv';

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
