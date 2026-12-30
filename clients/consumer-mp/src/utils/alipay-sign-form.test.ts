import { describe, expect, it } from 'vitest';
import { isAllowedAlipaySignAction, parseAlipaySignForm } from './alipay-sign-form';

/**
 * 中危：支付宝签约 H5 原用 Blob URL 同源执行 signFormHtml。
 * 钉住：只解析表单直提支付宝域名，脚本/非白名单 action 一律拒绝。
 */
describe('parseAlipaySignForm', () => {
  it('解析支付宝网关表单字段（含实体解码）', () => {
    const html =
      '<form id="alipaysubmit" name="alipaysubmit" action="https://openapi.alipay.com/gateway.do?charset=UTF-8" method="POST">' +
      '<input type="hidden" name="biz_content" value="{&quot;a&quot;:1}">' +
      "<input type='hidden' name='sign' value='abc'>" +
      '<input type="submit" value="ok"></form><script>document.forms[0].submit();</script>';
    expect(parseAlipaySignForm(html)).toEqual({
      action: 'https://openapi.alipay.com/gateway.do?charset=UTF-8',
      method: 'POST',
      fields: [
        { name: 'biz_content', value: '{"a":1}' },
        { name: 'sign', value: 'abc' }
      ]
    });
  });

  it('非支付宝域名 / http / 无表单 / 无字段 fail-closed', () => {
    expect(
      parseAlipaySignForm(
        '<form action="https://evil.example.com/x" method="POST"><input name="a" value="1"></form>'
      )
    ).toBeNull();
    expect(
      parseAlipaySignForm(
        '<form action="http://openapi.alipay.com/gateway.do" method="POST"><input name="a" value="1"></form>'
      )
    ).toBeNull();
    expect(
      parseAlipaySignForm(
        '<form action="https://alipay.com.evil.example.com/x" method="POST"><input name="a" value="1"></form>'
      )
    ).toBeNull();
    expect(parseAlipaySignForm('<script>alert(1)</script>')).toBeNull();
    expect(
      parseAlipaySignForm('<form action="https://openapi.alipay.com/gateway.do"></form>')
    ).toBeNull();
    expect(parseAlipaySignForm('')).toBeNull();
  });

  it('data-* 属性不得冒充 action/name/value/method（中危 53）', () => {
    const html =
      '<form data-action="https://openapi.alipay.com/evil" data-method="GET" action="https://openapi.alipay.com/gateway.do" method="POST">' +
      '<input data-name="evil" data-value="x" name="sign" value="abc"></form>';
    expect(parseAlipaySignForm(html)).toEqual({
      action: 'https://openapi.alipay.com/gateway.do',
      method: 'POST',
      fields: [{ name: 'sign', value: 'abc' }]
    });
    expect(
      parseAlipaySignForm(
        '<form data-action="https://openapi.alipay.com/gateway.do"><input name="a" value="1"></form>'
      )
    ).toBeNull();
  });

  it('域名白名单只认 alipay.com 与子域 https', () => {
    expect(isAllowedAlipaySignAction('https://mapi.alipay.com/gateway.do')).toBe(true);
    expect(isAllowedAlipaySignAction('https://alipay.com/x')).toBe(true);
    expect(isAllowedAlipaySignAction('javascript:alert(1)')).toBe(false);
    expect(isAllowedAlipaySignAction('/gateway.do')).toBe(false);
  });
});
