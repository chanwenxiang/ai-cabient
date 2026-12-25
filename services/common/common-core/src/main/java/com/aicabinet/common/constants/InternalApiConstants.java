package com.aicabinet.common.constants;

public final class InternalApiConstants {

    public static final String API_KEY_HEADER = "X-Internal-Api-Key";

    /** 单机凭据头（V595 一机一密）：与 trade 侧 DeviceHttpCredentialInterceptor /
     *  SettlementDeviceCredentialInterceptor 的头名字面量必须一致，改一侧改全部。 */
    public static final String DEVICE_ID_HEADER = "X-Device-Id";
    public static final String DEVICE_SECRET_HEADER = "X-Device-Secret";

    private InternalApiConstants() {}
}
