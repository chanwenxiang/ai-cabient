package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PurchaseReturnSourceDto;
import com.aicabinet.trade.domain.PurchaseReceiveAllocation;
import com.aicabinet.trade.domain.WarehouseBin;
import com.aicabinet.trade.domain.WarehouseBinStock;
import com.aicabinet.trade.domain.PurchaseOrderLine;
import com.aicabinet.trade.mapper.PurchaseOrderLineMapper;
import com.aicabinet.trade.mapper.PurchaseOrderMapper;
import com.aicabinet.trade.mapper.PurchaseReceiveAllocationMapper;
import com.aicabinet.trade.mapper.WarehouseBinMapper;
import com.aicabinet.trade.mapper.WarehouseBinStockMapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PurchaseReturnSourceService {

    private final PermissionService permissionService;
    private final PurchaseOrderMapper purchaseOrderRepository;
    private final PurchaseReceiveAllocationMapper allocationRepository;
    private final WarehouseBinMapper binRepository;
    private final WarehouseBinStockMapper binStockRepository;
    /** setter 可选注入（手工构造的单测零改动；生产由 Spring 注入采购行快照件装数）。 */
    private PurchaseOrderLineMapper purchaseOrderLineRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPurchaseOrderLineRepository(PurchaseOrderLineMapper purchaseOrderLineRepository) {
        this.purchaseOrderLineRepository = purchaseOrderLineRepository;
    }

    public PurchaseReturnSourceService(PermissionService permissionService,
                                       PurchaseOrderMapper purchaseOrderRepository,
                                       PurchaseReceiveAllocationMapper allocationRepository,
                                       WarehouseBinMapper binRepository,
                                       WarehouseBinStockMapper binStockRepository) {
        this.permissionService = permissionService;
        this.purchaseOrderRepository = purchaseOrderRepository;
        this.allocationRepository = allocationRepository;
        this.binRepository = binRepository;
        this.binStockRepository = binStockRepository;
    }

    @Transactional(readOnly = true)
    public List<PurchaseReturnSourceDto> listSources(Long operatorId, Long purchaseOrderId) {
        permissionService.requirePermission(operatorId, "ops:procurement:list");
        purchaseOrderRepository.findById(purchaseOrderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "采购单不存在"));
        Map<Long, WarehouseBin> bins = binRepository.findAll().stream()
                .filter(b -> "ACTIVE".equalsIgnoreCase(b.getStatus()))
                .collect(Collectors.toMap(WarehouseBin::getBinId, b -> b, (a, b) -> a, java.util.HashMap::new));
        Map<Long, PurchaseOrderLine> lineById = purchaseOrderLineRepository == null ? Map.of()
                : purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(purchaseOrderId)
                        .stream().collect(Collectors.toMap(PurchaseOrderLine::getLineId, l -> l, (a, b) -> a));
        List<PurchaseReturnSourceDto> result = new ArrayList<>();
        for (PurchaseReceiveAllocation allocation :
                allocationRepository.findByPurchaseOrderIdOrderByAllocationIdAsc(purchaseOrderId)) {
            int available = Math.max(0, allocation.getReceivedQty() - allocation.getReturnedQty());
            if (available <= 0) continue;
            List<PurchaseReturnSourceDto.BinOption> options = binStockRepository
                    .findByWarehouseIdAndSkuIdAndBatchNo(allocation.getWarehouseId(),
                            allocation.getSkuId(), allocation.getBatchNo()).stream()
                    .filter(row -> bins.containsKey(row.getBinId()))
                    .map(row -> new PurchaseReturnSourceDto.BinOption(
                            row.getBinId(), bins.get(row.getBinId()).getBinCode(), row.getQuantity()))
                    .sorted(Comparator.comparing(PurchaseReturnSourceDto.BinOption::binCode))
                    .toList();
            PurchaseOrderLine line = lineById.get(allocation.getPurchaseLineId());
            result.add(new PurchaseReturnSourceDto(
                    allocation.getAllocationId(), allocation.getPurchaseLineId(), allocation.getPurchaseOrderId(),
                    allocation.getWarehouseId(), allocation.getSkuId(), allocation.getBatchNo(),
                    allocation.getReceivedQty(), allocation.getReturnedQty(), available, options,
                    line != null && line.getPackQty() > 0 ? line.getPackQty() : 1,
                    line == null ? null : line.getExpiryDate()));
        }
        return result;
    }
}
