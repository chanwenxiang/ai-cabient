package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;

/** 平台开关：商户自助改价（改货道开关随批 3b 货道面退场一并摘除——已无货道写入口可守）。 */
@Service
public class MerchantSelfServiceGate {

    private final MerchantMapper merchantRepository;
    private final MerchantScopeService merchantScopeService;

    public MerchantSelfServiceGate(MerchantMapper merchantRepository,
                                   MerchantScopeService merchantScopeService) {
        this.merchantRepository = merchantRepository;
        this.merchantScopeService = merchantScopeService;
    }

    @Transactional(readOnly = true)
    public void requirePricingEdit(Long userId) {
        Set<String> merchantIds = merchantScopeService.allowedMerchantIds(userId);
        if (merchantIds == null || merchantIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
        }
        for (String merchantId : merchantIds) {
            Merchant merchant = merchantRepository.findById(merchantId).orElse(null);
            if (merchant != null && merchant.isAllowMerchantPricingEdit()) {
                return;
            }
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "平台未开启商户自助改价");
    }

    /**
     * M2（外部82条）：改价开关是**商户级**开关，必须按目标柜机所属商户判定。
     * 此前入口 {@link #requirePricingEdit} 任一绑定商户开启即放行，多商户账号可借
     * A 商户的开关改 B 商户（未开启）柜机的价。单条落库路径以柜机 merchantId 复核。
     */
    @Transactional(readOnly = true)
    public void requirePricingEditForMerchant(Long userId, String merchantId) {
        if (merchantId == null || merchantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该柜机未绑定商户，不能自助改价");
        }
        Set<String> merchantIds = merchantScopeService.allowedMerchantIds(userId);
        if (merchantIds == null || !merchantIds.contains(merchantId.trim())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
        }
        Merchant merchant = merchantRepository.findById(merchantId.trim()).orElse(null);
        if (merchant == null || !merchant.isAllowMerchantPricingEdit()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "平台未开启该商户自助改价");
        }
    }
}
