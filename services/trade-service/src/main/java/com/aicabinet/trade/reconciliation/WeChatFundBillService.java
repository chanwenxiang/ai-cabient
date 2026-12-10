package com.aicabinet.trade.reconciliation;

import com.aicabinet.trade.payment.WeChatPayV3Client;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Set;

@Component
public class WeChatFundBillService {

    private static final Logger log = LoggerFactory.getLogger(WeChatFundBillService.class);

    private final WeChatPayV3Client client;

    public WeChatFundBillService(WeChatPayV3Client client) {
        this.client = client;
    }

    /**
     * 账单「还没生成好」的返回码，等同于「当日无账单」处理，不得升级成任务失败。
     *
     * <p>2026-12-08 取证（CB-033）：T+1 资金账单一早常返回 {@code STATEMENT_CREATING}
     * （请求的账单正在生成中），此前落进 {@code !is2xx()} 分支直接抛异常 ⇒ 整条
     * 「每日对账」任务判 FAILED、当日既不对平也没有第二次机会，运营台只看得到失败、
     * 台账余额长期停在建账值。现在与 {@code NO_STATEMENT_EXIST} 同口径返回空账单，
     * 由 10:30 主跑 / 14:30 重试（{@code aicabinet.reconciliation.scheduled-cron}）继续。</p>
     */
    private static final Set<String> NOT_READY_CODES = Set.of("NO_STATEMENT_EXIST", "STATEMENT_CREATING");

    public WeChatFundBillCsvParser.FundBill fetchOperatingAccount(LocalDate date) {
        String path = "/v3/bill/fundflowbill?bill_date=" + date + "&account_type=OPERATION";
        WeChatPayV3Client.HttpResult result = client.getWithStatus(path);
        JsonNode response = result.body();
        String code = response.path("code").asText("");
        if (NOT_READY_CODES.contains(code)) {
            log.info("wechat operating-account fund bill not ready date={} status={} code={}",
                    date, result.status(), code);
            return WeChatFundBillCsvParser.parse("", date);
        }
        // 2026-12-10 复审 #20：404 与「当日没有账单」不是一回事 —— 它通常是网关/路由/权限错配。
        // 原实现把 404 并入未就绪 ⇒ 上层按空账单跳过余额核对且任务仍记 SUCCESS，
        // 账实核查可以被永久静默跳过（fail-closed 原则：宁可任务红，不可假绿）。
        if (result.status() == 404) {
            throw new IllegalStateException("微信运营账户资金账单接口 404（网关/路由错配），不可当作空账单：date="
                    + date + " code=" + code);
        }
        if (!result.is2xx()) {
            throw new IllegalStateException("微信运营账户资金账单查询失败：status=" + result.status()
                    + " code=" + response.path("code").asText("")
                    + " message=" + response.path("message").asText(""));
        }
        String downloadUrl = response.path("download_url").asText(null);
        if (downloadUrl == null || downloadUrl.isBlank()) {
            // 2026-12-10 复审 #20：有账单却缺 download_url 属「响应形态异常」，不是「未就绪」
            // （未就绪已由上面的 NOT_READY_CODES 覆盖）⇒ fail-closed，不再静默当空账单跳过余额核对。
            throw new IllegalStateException("微信运营账户资金账单缺 download_url（响应形态异常）：date=" + date
                    + " status=" + result.status());
        }
        byte[] data = client.download(downloadUrl,
                response.path("hash_type").asText(null), response.path("hash_value").asText(null));
        String csv = new String(data, StandardCharsets.UTF_8);
        if (csv.trim().startsWith("{")) {
            throw new IllegalStateException("微信运营账户资金账单下载失败：" + csv);
        }
        WeChatFundBillCsvParser.FundBill bill = WeChatFundBillCsvParser.parse(csv, date);
        log.info("wechat operating-account fund bill date={} lines={} netCents={} endingBalanceCents={}",
                date, bill.lines().size(), bill.netCents(), bill.endingBalanceCents());
        return bill;
    }
}
