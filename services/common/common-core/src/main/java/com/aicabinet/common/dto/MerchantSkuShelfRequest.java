package com.aicabinet.common.dto;

/**
 * 商户端商品下架/上架请求（V677）。
 *
 * @param scope    下架/上架范围：{@code CABINET}=仅本柜 / {@code STORE}=全店（该柜机所属商户的全部柜机）
 * @param deviceId 柜机 ID：两种范围都必填 —— CABINET 时是目标柜机；STORE 时是「锚点柜机」，
 *                 服务端据此解析所属商户（并校验归属），再作用于该商户在操作者范围内的全部柜机
 */
public record MerchantSkuShelfRequest(String scope, String deviceId) {
}
