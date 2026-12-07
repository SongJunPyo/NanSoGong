package com.nansogong.service;

import com.nansogong.dto.StoreRegistrationRequest;
import com.nansogong.dto.StoreResponse;
import com.nansogong.dto.StoreUpdateRequest;
import com.nansogong.model.Store;
import com.nansogong.repository.StoreRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class StoreService {
    private static final List<String> WEEK_DAYS = List.of("mon", "tue", "wed", "thu", "fri", "sat", "sun");
    private static final Set<String> SORT_FIELDS = Set.of("id", "name", "bizName", "bizRegNo", "ownerName",
            "businessOpenedOn", "verifyStatus", "verifiedAt", "category", "address", "createdAt", "updatedAt");
    private final StoreRepository storeRepository;

    @Transactional(readOnly = true)
    public void checkOwner(Long memberId, Long storeId) {
        if (!storeRepository.existsByIdAndMemberId(storeId, memberId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "내 매장만 조회하거나 수정할 수 있어요");
        }
    }

    /**
     * 이 매장의 사업자번호가 맞는지 (#353 토스 가맹점 주인 확인). 사업자번호는 가입 때 진위확인한 값이다.
     * 사업자번호를 밖으로 내보내지 않으려고 비교 결과만 돌려준다
     */
    @Transactional(readOnly = true)
    public boolean hasBizRegNo(Long storeId, String bizRegNo) {
        return bizRegNo != null && storeRepository.findById(storeId).map(s -> bizRegNo.equals(s.getBizRegNo())).orElse(false);
    }

    /** 사업자번호로 매장 찾기 (#353 토스 앱 설치 웹훅의 자동 연결). 사업자번호는 매장 전체에서 UNIQUE 라 많아야 하나다 */
    @Transactional(readOnly = true)
    public Optional<Long> findStoreIdByBizRegNo(String bizRegNo) {
        return storeRepository.findByBizRegNo(bizRegNo).map(Store::getId);
    }

    @Transactional(readOnly = true)
    public Page<StoreResponse> listMine(Long memberId, Pageable pageable) {
        if (pageable.getSort().stream().anyMatch(order -> !SORT_FIELDS.contains(order.getProperty()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "정렬할 수 없는 매장 항목이 포함되어 있어요");
        }
        return storeRepository.findByMemberId(memberId, pageable).map(StoreResponse::from);
    }

    @Transactional(readOnly = true)
    public StoreResponse getMine(Long memberId, Long storeId) {
        checkOwner(memberId, storeId);
        return StoreResponse.from(storeRepository.findById(storeId).orElseThrow());
    }

    /**
     * 수요예측 스케줄러용 전체 매장 정기 휴무 요일 (#268). 회원 권한 확인 없이 서버 내부에서만 호출한다.
     * null 요소를 제외한 저장값을 그대로 반환하며, null · 빈 목록은 빈 목록이다. 반환값은 DB 원본과 분리한다.
     */
    @Transactional(readOnly = true)
    public Map<Long, List<String>> closedDaysByStore() {
        Map<Long, List<String>> result = new HashMap<>();
        for (Store store : storeRepository.findAll()) {
            List<String> days = store.getClosedDays();
            result.put(store.getId(), days == null ? List.of() : days.stream().filter(Objects::nonNull).toList());
        }
        return Map.copyOf(result);
    }

    /** 주간 AI 작업의 매장 → 소유회원. 서버 내부 전용이며 개인정보는 반환하지 않는다 (#545). */
    @Transactional(readOnly = true)
    public Map<Long, Long> analysisOwners() {
        Map<Long, Long> owners = new LinkedHashMap<>();
        storeRepository.findAll().forEach(store -> owners.put(store.getId(), store.getMemberId()));
        return Map.copyOf(owners);
    }

    @Transactional(readOnly = true)
    public void checkRegistrationNumbers(List<StoreRegistrationRequest> stores) {
        if (storeRepository.existsByBizRegNoIn(stores.stream().map(StoreRegistrationRequest::bizRegNo).toList())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 다른 계정이나 매장에 등록된 사업자등록번호가 있어요");
        }
    }

    /** 새 회원 ID는 가입 서버가 정한다. 인증된 사업자 목록을 같은 가입 트랜잭션에서 저장한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void registerVerified(Long memberId, List<StoreRegistrationRequest> stores) {
        stores.stream().map(StoreRegistrationRequest::bizRegNo).sorted().forEach(storeRepository::lockRegistration);
        checkRegistrationNumbers(stores);
        storeRepository.saveAllAndFlush(stores.stream().map(input -> Store.createVerified(memberId, input.bizRegNo(), input.bizName(),
                input.ownerName(), LocalDate.parse(input.openingDate(), DateTimeFormatter.BASIC_ISO_DATE))).toList());
    }

    @Transactional
    public StoreResponse updateBasics(Long memberId, Long storeId, StoreUpdateRequest request) {
        checkOwner(memberId, storeId);
        if (request.openTime().isEmpty() != request.closeTime().isEmpty()
                || (!request.openTime().isEmpty() && request.openTime().equals(request.closeTime()))
                || new HashSet<>(request.closedDays()).size() != request.closedDays().size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "시작·마감 시간과 중복되지 않는 휴무일을 확인해 주세요");
        }
        Map<String, List<String>> hours = new LinkedHashMap<>();
        if (!request.openTime().isEmpty()) {
            for (String day : WEEK_DAYS) {
                if (!request.closedDays().contains(day)) hours.put(day, List.of(request.openTime(), request.closeTime()));
            }
        }
        Store store = storeRepository.findById(storeId).orElseThrow();
        store.configureBasics(request.name(), request.category(), request.address(), hours, request.closedDays());
        return StoreResponse.from(store);
    }

    /**
     * 쿠폰 운영 설정 원본(JSON, 키 camelCase) — 쿠폰 도메인용 계약 (#149). 저장한 적이 없으면 빈 값.
     * 매장 권한은 부르는 쪽이 checkOwner 로 확인한다. 구조 해석 · 검증은 쿠폰 쪽(CouponSettingsService)이 한다.
     */
    @Transactional(readOnly = true)
    public Optional<Map<String, Object>> getCouponSettings(Long storeId) {
        return Optional.ofNullable(storeRepository.findById(storeId).orElseThrow().getCouponSettings());
    }

    /** 쿠폰 운영 설정 원본을 통째로 바꾼다 (#149). 매장 권한 · 구조 검증은 부르는 쪽이 한다 */
    @Transactional
    public void replaceCouponSettings(Long storeId, Map<String, Object> settings) {
        storeRepository.findById(storeId).orElseThrow().replaceCouponSettings(settings);
    }
}
