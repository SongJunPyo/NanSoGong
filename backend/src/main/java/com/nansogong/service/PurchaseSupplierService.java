package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.PurchaseLeadTime;
import com.nansogong.dto.PurchaseSupplierCreateRequest;
import com.nansogong.dto.PurchaseSupplierResponse;
import com.nansogong.dto.PurchaseSupplierUpdateRequest;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.repository.PurchaseOrderRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 거래처 관리 (#189): 목록 · 상세 · 등록 · 수정 · 삭제(#567), 그리고 다른 도메인이 부르는 계약 메서드.
 * 화면용 메서드는 맨 앞에서 StoreService.checkOwner 로 내 매장인지 확인한다 (남의 매장이면 403).
 * 삭제는 발주 · 품목(주 거래처)이 참조하지 않는 거래처만 한다 (supplier_id 를 참조하므로, 쓰이면 409).
 *
 * TODO(예외): 공용 BusinessException · GlobalExceptionHandler 가 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PurchaseSupplierService {

    /** 배송 기간 추정에 쓰는 최근 발주 수 */
    static final int LEAD_TIME_ORDERS = 10;

    private final StoreService storeService;
    private final PurchaseSupplierRepository purchaseSupplierRepository;
    /** 직접 발주 등록과 같은 매장 잠금(lockManualOrder)을 쓰려고 받는다: 이름으로 거래처를 만드는 두 경로가 겹치지 않게 */
    private final PurchaseOrderRepository purchaseOrderRepository;
    /**
     * 배송 기간을 바꾸면 재고 운영 기준을 다시 계산한다 (재고 쪽 계약, #118 보완). 기준 산정이 이 서비스(leadTimeDaysOf)를 불러서 쓸 때 꺼낸다
     */
    private final ObjectProvider<InventoryPolicyService> inventoryPolicyService;
    /** 거래처 삭제 전에 주 거래처로 쓰는 품목을 센다 (재고 쪽 계약). 재고 품목 서비스가 이 서비스를 부르므로 꺼낼 때 받는다 */
    private final ObjectProvider<InventoryItemService> inventoryItemService;
    private final AppProperties props;

    /**
     * 거래처 목록. name 은 부분 검색 (없으면 전체).
     * mallKey 를 주면 그 제휴 쇼핑몰 거래처만 (매장 안에서 하나뿐이라 0 · 1건, name 도 주면 둘 다 맞아야 한다)
     */
    public Page<PurchaseSupplierResponse> getSuppliers(Long memberId, Long storeId, String name, String mallKey, Pageable pageable) {
        storeService.checkOwner(memberId, storeId);
        String keyword = name == null ? "" : name.strip();
        if (mallKey != null && !mallKey.isBlank()) {
            List<PurchaseSupplierResponse> found = purchaseSupplierRepository.findByStoreIdAndMallKey(storeId, mallKey.strip())
                    .filter(s -> s.getName().toLowerCase().contains(keyword.toLowerCase()))
                    .map(PurchaseSupplierResponse::from)
                    .stream().toList();
            return new PageImpl<>(found, pageable, found.size());
        }
        return purchaseSupplierRepository.findByStoreIdAndNameContainingIgnoreCase(storeId, keyword, pageable)
                .map(PurchaseSupplierResponse::from);
    }

    /** 거래처 하나. 없거나 다른 매장 거래처면 404 */
    public PurchaseSupplierResponse getSupplier(Long memberId, Long storeId, Long supplierId) {
        storeService.checkOwner(memberId, storeId);
        return PurchaseSupplierResponse.from(find(storeId, supplierId));
    }

    /**
     * 거래처 등록 (REGISTERED). 앞뒤 공백을 지운 이름이 같은 매장에 이미 있으면 409.
     * 직접 발주 등록과 같은 매장 잠금 안에서 확인 · 저장해서, 동시에 두 번 눌러도 같은 이름이 둘 생기지 않는다.
     */
    @Transactional
    public PurchaseSupplierResponse create(Long memberId, Long storeId, PurchaseSupplierCreateRequest request) {
        storeService.checkOwner(memberId, storeId);
        String name = request.name().strip();
        String mallKey = checkMallKey(blankToNull(request.mallKey()), request.orderChannel());
        purchaseOrderRepository.lockManualOrder(storeId);
        if (purchaseSupplierRepository.existsByStoreIdAndName(storeId, name)) {
            throw duplicateName(name);
        }
        if (mallKey != null && purchaseSupplierRepository.findByStoreIdAndMallKey(storeId, mallKey).isPresent()) {
            throw duplicateMallKey(mallKey);
        }
        PurchaseSupplier supplier = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(
                storeId, name, request.orderChannel(), blankToNull(request.contact()), request.leadTimeDays(), mallKey));
        log.info("거래처 등록 storeId={} supplierId={}", storeId, supplier.getId());
        return PurchaseSupplierResponse.from(supplier);
    }

    /**
     * 거래처 수정 (보낸 값으로 통째로, 비운 칸은 지운다). 없거나 다른 매장 거래처면 404.
     * 이름을 다른 거래처와 같게 바꾸면 409. 이름을 그대로 두면 확인하지 않는다 (이미 같은 이름이 둘 있어도 다른 칸은 고칠 수 있게).
     */
    @Transactional
    public PurchaseSupplierResponse update(Long memberId, Long storeId, Long supplierId, PurchaseSupplierUpdateRequest request) {
        storeService.checkOwner(memberId, storeId);
        String name = request.name().strip();
        String mallKey = checkMallKey(blankToNull(request.mallKey()), request.orderChannel());
        purchaseOrderRepository.lockManualOrder(storeId);
        PurchaseSupplier supplier = find(storeId, supplierId);
        if (!supplier.getName().equals(name) && purchaseSupplierRepository.existsByStoreIdAndNameAndIdNot(storeId, name, supplierId)) {
            throw duplicateName(name);
        }
        if (mallKey != null && purchaseSupplierRepository.existsByStoreIdAndMallKeyAndIdNot(storeId, mallKey, supplierId)) {
            throw duplicateMallKey(mallKey);
        }
        boolean leadTimeChanged = !Objects.equals(supplier.getLeadTimeDays(), request.leadTimeDays());
        supplier.update(name, request.orderChannel(), blankToNull(request.contact()), request.leadTimeDays(), mallKey);
        purchaseSupplierRepository.flush();   // 응답에 수정 시각을 채우려고 바로 반영한다
        if (leadTimeChanged) {
            inventoryPolicyService.getObject().refreshAfterCommit(storeId);
        }
        log.info("거래처 수정 storeId={} supplierId={}", storeId, supplierId);
        return PurchaseSupplierResponse.from(supplier);
    }

    /**
     * 거래처 삭제 (#567). 없거나 다른 매장 거래처면 404.
     * 그 거래처로 낸 발주가 있거나(상태 무관) 주 거래처로 둔 품목이 있으면 409 (기록을 남기려고 지우지 않는다).
     * 등록 · 직접 발주와 같은 매장 잠금 안에서 확인하고 지운다. 그 사이 다른 경로가 참조를 만들면 FK 오류를 409로 돌려준다.
     */
    @Transactional
    public void delete(Long memberId, Long storeId, Long supplierId) {
        storeService.checkOwner(memberId, storeId);
        purchaseOrderRepository.lockManualOrder(storeId);
        PurchaseSupplier supplier = find(storeId, supplierId);
        if (purchaseOrderRepository.existsByStoreIdAndSupplierId(storeId, supplierId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "주문한 기록이 있는 거래처는 지울 수 없어요: " + supplier.getName());
        }
        long items = inventoryItemService.getObject().countByDefaultSupplier(storeId, supplierId);
        if (items > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "품목 %d개가 주요 거래처로 쓰고 있어요. 품목에서 먼저 바꿔 주세요: %s".formatted(items, supplier.getName()));
        }
        try {
            purchaseSupplierRepository.delete(supplier);
            purchaseSupplierRepository.flush();
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "다른 곳에서 쓰고 있는 거래처라 지울 수 없어요: " + supplier.getName());
        }
        log.info("거래처 삭제 storeId={} supplierId={}", storeId, supplierId);
    }

    // ─── 다른 도메인이 부르는 메서드 (docs/rules/domain.md 도메인 사이 메서드 계약) ───
    // 부르는 쪽이 이미 checkOwner 로 매장 권한을 확인했다고 보고, 여기서는 거래처가 그 매장 것인지만 본다.

    /**
     * 거래처 여러 개를 id 로 가져온다 (품목 구매 설정 · 발주 필요량 · 발주 제안이 이름 · 주문 방식 · 배송 기간을 읽을 때).
     * supplierId → 거래처. 없거나 다른 매장 거래처는 결과에서 빠진다 (예외 없음). null id 는 무시한다.
     */
    public Map<Long, PurchaseSupplierResponse> getSuppliersByIds(Long storeId, Collection<Long> supplierIds) {
        if (supplierIds == null) {
            return Map.of();
        }
        Set<Long> ids = new HashSet<>(supplierIds);
        ids.remove(null);
        if (ids.isEmpty()) {
            return Map.of();
        }
        return purchaseSupplierRepository.findByStoreIdAndIdIn(storeId, ids).stream()
                .collect(Collectors.toMap(PurchaseSupplier::getId, PurchaseSupplierResponse::from));
    }

    /** 발주 제안이 대안을 찾는 제휴 쇼핑몰 (설정 app.purchase.partner-malls, #463). 설정 순서 그대로 */
    public List<AppProperties.Purchase.PartnerMall> partnerMalls() {
        return props.purchase().partnerMalls();
    }

    /**
     * 제휴 쇼핑몰 키 → 그 키를 가진 이 매장 거래처 (#463, 발주 제안 맥락의 partnerMalls.supplierId). 없는 키는 빠진다.
     */
    public Map<String, PurchaseSupplierResponse> getSuppliersByMallKeys(Long storeId, Collection<String> mallKeys) {
        if (mallKeys == null || mallKeys.isEmpty()) {
            return Map.of();
        }
        return purchaseSupplierRepository.findByStoreIdAndMallKeyIn(storeId, mallKeys).stream()
                .collect(Collectors.toMap(PurchaseSupplier::getMallKey, PurchaseSupplierResponse::from));
    }

    /**
     * 그 제휴 쇼핑몰의 거래처. 없으면 DISCOVERED · BROWSER 거래처로 만든다 (#463 · #457 결정 5: 등록 안 된 제휴몰 후보를 승인할 때).
     * 거래처 등록 · 직접 발주와 같은 매장 잠금 안에서 찾고 만든다 (동시에 두 품목을 승인해도 하나만 생긴다). 부르는 쪽 트랜잭션에 묶인다.
     * 이름 = 설정의 쇼핑몰 이름. 같은 이름의 거래처가 이미 있어도 만든다 (이름으로 잇지 않는다: 그 거래처가 같은 쇼핑몰인지 알 수 없다).
     * 설정에 없는 키면 409
     *
     * @return 거래처와, 이번에 새로 만들었는지
     */
    @Transactional
    public Discovered findOrCreateMallSupplier(Long storeId, String mallKey) {
        AppProperties.Purchase.PartnerMall mall = partnerMall(mallKey).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.CONFLICT, "더 이상 제휴하지 않는 쇼핑몰이에요. 다시 추천받아 주세요"));
        purchaseOrderRepository.lockManualOrder(storeId);
        Optional<PurchaseSupplier> found = purchaseSupplierRepository.findByStoreIdAndMallKey(storeId, mallKey);
        if (found.isPresent()) {
            return new Discovered(PurchaseSupplierResponse.from(found.get()), false);
        }
        PurchaseSupplier supplier = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.discovered(storeId, mall.name(), mallKey));
        log.info("제휴몰 거래처 자동 등록 storeId={} supplierId={} mallKey={}", storeId, supplier.getId(), mallKey);
        return new Discovered(PurchaseSupplierResponse.from(supplier), true);
    }

    public record Discovered(PurchaseSupplierResponse supplier, boolean created) {}

    /**
     * 거래처별 배송 기간(주문부터 도착까지 기본 일수). 재고 운영 기준(#118)의 L.
     * 없거나 다른 매장 거래처 · 값이 비었거나 음수인 거래처는 빠진다 (모르는 값을 0일로 보지 않는다).
     */
    public Map<Long, Integer> leadTimeDaysOf(Long storeId, Collection<Long> supplierIds) {
        if (supplierIds.isEmpty()) {
            return Map.of();
        }
        return purchaseSupplierRepository.findByStoreIdAndIdIn(storeId, supplierIds).stream()
                .filter(supplier -> supplier.getLeadTimeDays() != null && supplier.getLeadTimeDays() >= 0)
                .collect(Collectors.toMap(PurchaseSupplier::getId, PurchaseSupplier::getLeadTimeDays));
    }

    /**
     * 거래처별 배송 기간과 그 출처 (#327 후속, 재고 운영 기준의 L). 사장님이 거래처에 넣은 값이 먼저고,
     * 없으면 최근 {@value #LEAD_TIME_ORDERS}건 발주의 주문일 → 첫 도착일 일수의 중앙값이다 (가운데가 둘이면 올린다: 모자라지 않게).
     * 둘 다 없거나 다른 매장 거래처는 빠진다 (기본값은 부르는 쪽이 정한다). 읽기만 한다.
     */
    public Map<Long, PurchaseLeadTime> leadTimesOf(Long storeId, Collection<Long> supplierIds) {
        if (supplierIds == null || supplierIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, PurchaseLeadTime> result = new HashMap<>();
        Set<Long> unknown = new HashSet<>();
        for (PurchaseSupplier supplier : purchaseSupplierRepository.findByStoreIdAndIdIn(storeId, supplierIds)) {
            if (supplier.getLeadTimeDays() != null && supplier.getLeadTimeDays() >= 0) {
                result.put(supplier.getId(), new PurchaseLeadTime(supplier.getLeadTimeDays(), PurchaseLeadTime.Source.MANUAL, 0));
            } else {
                unknown.add(supplier.getId());
            }
        }
        if (unknown.isEmpty()) {
            return result;
        }
        Map<Long, List<Integer>> daysBySupplier = new HashMap<>();
        purchaseOrderRepository.findRecentLeadDays(storeId, unknown, LEAD_TIME_ORDERS)
                .forEach(row -> daysBySupplier.computeIfAbsent(row.getSupplierId(), k -> new ArrayList<>()).add(row.getDays()));
        daysBySupplier.forEach((supplierId, days) ->
                result.put(supplierId, new PurchaseLeadTime(medianUp(days), PurchaseLeadTime.Source.RECEIPTS, days.size())));
        return result;
    }

    /** 중앙값. 가운데가 둘이면 큰 쪽으로 올린다 (정수 일수) */
    static int medianUp(List<Integer> values) {
        List<Integer> sorted = values.stream().sorted().toList();
        int n = sorted.size();
        if (n % 2 == 1) {
            return sorted.get(n / 2);
        }
        int sum = sorted.get(n / 2 - 1) + sorted.get(n / 2);
        return (sum + 1) / 2;
    }

    private PurchaseSupplier find(Long storeId, Long supplierId) {
        return purchaseSupplierRepository.findByIdAndStoreId(supplierId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "거래처를 찾을 수 없습니다: " + supplierId));
    }

    private Optional<AppProperties.Purchase.PartnerMall> partnerMall(String mallKey) {
        return partnerMalls().stream().filter(mall -> mall.key().equals(mallKey)).findFirst();
    }

    /** 제휴 쇼핑몰 키는 설정에 있는 키 · 쇼핑몰(BROWSER) 거래처만 (아니면 400). 비었으면 null */
    private String checkMallKey(String mallKey, PurchaseOrderChannel orderChannel) {
        if (mallKey == null) {
            return null;
        }
        if (partnerMall(mallKey).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "제휴 쇼핑몰이 아니에요: " + mallKey);
        }
        if (orderChannel != PurchaseOrderChannel.BROWSER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "제휴 쇼핑몰은 쇼핑몰(BROWSER) 거래처로만 등록할 수 있어요");
        }
        return mallKey;
    }

    private static ResponseStatusException duplicateMallKey(String mallKey) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "그 제휴 쇼핑몰은 이미 거래처로 등록돼 있어요: " + mallKey);
    }

    private static ResponseStatusException duplicateName(String name) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "같은 이름의 거래처가 이미 있습니다: " + name);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
