package com.aicabinet.trade.service;

/**
 * 手机号占用锁统一 key（2026-12-29 非资金审查）。
 *
 * <p>此前各入口自造 key（ops:operator:phone / merchant:team-phone /
 * auth:sms-register / auth:phone-rebind / auth:phone-bind），同一手机号经
 * 不同入口并发注册/建号/换绑时锁互不排斥，而 user_info.phone_number 又无
 * 唯一约束（V660 前），可双档同号。所有「占用手机号」路径必须共用本 key，
 * 锁内复查占用后再落库。
 */
public final class PhoneOccupancyLockKeys {

    private PhoneOccupancyLockKeys() {
    }

    public static String of(String phone) {
        return "user:phone-occupancy:" + (phone == null ? "" : phone.trim());
    }
}
