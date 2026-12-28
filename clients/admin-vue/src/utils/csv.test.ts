import { describe, expect, it } from 'vitest';
import {
  csvRowsToObjects,
  decodeCsvBytes,
  escapeCsvCell,
  maskCsvPiiCell,
  parseCsv,
  parseCsvObjects,
  parseCsvWithLineNumbers,
  toCsv
} from '@/utils/csv';

describe('maskCsvPiiCell', () => {
  it('masks whole-cell phone/email/id-card, keeps barcodes and order numbers', () => {
    expect(maskCsvPiiCell('13900000001')).toBe('139****0001');
    expect(maskCsvPiiCell('zhangsan@example.com')).toBe('z***@example.com');
    expect(maskCsvPiiCell('110101199001011234')).toBe('110***********1234');
    expect(maskCsvPiiCell('6901234567890')).toBe('6901234567890');
    // 恰好 18 位的纯数字单号（日期+流水/雪花号）出生日期段不成立，不按身份证误掩
    expect(maskCsvPiiCell('202612280001234567')).toBe('202612280001234567');
    expect(maskCsvPiiCell('179050832171028013')).toBe('179050832171028013');
    expect(maskCsvPiiCell('单号 202612280001234567')).toBe('单号 202612280001234567');
    // 出生日期段成立的 18 位仍按身份证掩（含 X 校验位形态）
    expect(maskCsvPiiCell('11010119900101123X')).toBe('110***********123X');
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

  it('keeps signed positive amount numeric, still neutralizes +phone and formulas', () => {
    expect(escapeCsvCell('+500.00')).toBe('+500.00');
    expect(escapeCsvCell('+1+2')).toBe("'+1+2");
    expect(escapeCsvCell('+8613800000000')).toBe("'+8613800000000");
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

describe('parseCsvWithLineNumbers / parseCsvObjects', () => {
  it('keeps physical line numbers across blank and all-empty rows', () => {
    // 第1-2行空、第3行表头、第4行数据、第5行空、第6行全空逗号、第7行数据
    const text = '\n\n名称,数量\n冰红茶,3\n\n,,\n矿泉水,5\n';
    expect(parseCsvWithLineNumbers(text).map((r) => r.lineNo)).toEqual([3, 4, 7]);
    const { rows, lineNos } = parseCsvObjects(text);
    expect(rows).toEqual([
      { 名称: '冰红茶', 数量: '3' },
      { 名称: '矿泉水', 数量: '5' }
    ]);
    expect(lineNos).toEqual([4, 7]);
    // parseCsv 兼容口径不变：仍丢全空行、只回单元格
    expect(parseCsv(text)).toEqual([
      ['名称', '数量'],
      ['冰红茶', '3'],
      ['矿泉水', '5']
    ]);
  });

  it('counts newlines inside quoted cells and CRLF as physical lines', () => {
    // 第2-3行是同一条公告（内容含换行），下一条在第5行（第4行空）
    const text = '标题,内容\r\n公告一,"第一行\r\n第二行"\r\n\r\n公告二,正文';
    const { rows, lineNos } = parseCsvObjects(text);
    expect(rows[0]['内容']).toBe('第一行\n第二行');
    expect(lineNos).toEqual([2, 5]);
  });

  it('reports extra-column errors at the physical line', () => {
    expect(() => parseCsvObjects('名称\n\n\na,多余')).toThrow('第 4 行列数多于表头');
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
