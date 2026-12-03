package com.nansogong.service;

import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.dto.IntegrationFinancialOriginResponse;
import com.nansogong.dto.PosIntegrationRef;
import com.nansogong.exception.IntegrationSalesSyncException;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.repository.IntegrationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * 연동 (POS · 공급처 · 금융). POS 확인 · 연결 상태 조회 · 판매 수집 완료일 조회와 기록을 제공한다.
 * TODO: checkPosIntegration의 기존 ResponseStatusException을 업무 예외로 옮긴다 (기존 오류 응답 계약 확인 후).
 */
@Service
@RequiredArgsConstructor
public class IntegrationService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final IntegrationRepository integrationRepository;
    private final StoreService storeService;

    /**
     * 매장 판매 수집 완료일 (#296, 서버 내부 수요 예측용).
     * 해제하지 않은 모든 POS(CONNECTED · ERROR · EXPIRED)의 완료일 중 가장 이른 날이다.
     * 대상이 없거나 하나라도 완료일이 없거나 잘못됐으면 empty. 마지막 동기화 시각으로 추정하지 않는다.
     * 오늘 · 미래는 아직 하루가 끝나지 않아 완료일로 쓰지 않는다. 매장 권한은 부르는 쪽이 확인한다.
     */
    @Transactional(readOnly = true)
    public Optional<LocalDate> salesCompleteThrough(Long storeId) {
        List<Integration> active = integrationRepository.findByStoreIdAndProviderOrderByIdAsc(storeId, IntegrationProvider.TOSS_PLACE)
                .stream().filter(i -> i.getStatus() != IntegrationStatus.DISCONNECTED).toList();
        LocalDate today = LocalDate.now(KST);
        LocalDate earliest = null;
        for (Integration integration : active) {
            Optional<LocalDate> complete = integration.salesCompleteThrough().filter(day -> day.isBefore(today));
            if (complete.isEmpty()) {
                return Optional.empty();
            }
            LocalDate day = complete.orElseThrow();
            if (earliest == null || day.isBefore(earliest)) {
                earliest = day;
            }
        }
        return Optional.ofNullable(earliest);
    }

    /**
     * 빠짐없이 받은 판매의 마지막 한국 날짜를 기록한다 (#296, 서버 내부 수집기용).
     * 수집기는 해당 날까지 연속된 모든 페이지의 수신과 판매 저장 커밋을 확인한 뒤에만 부른다 (판매 0건인 날도 포함).
     * 일부 페이지 · 저장 실패 · 일별 판매 건수 · 마지막 동기화 시각으로 완료를 추정하지 않는다.
     * 같은 날짜 · 더 오래된 날짜는 건너뛴다. 매장 권한은 부르는 쪽이 확인한다.
     * 별도 트랜잭션에서 최신 연동 행을 잠근다. 호출 전 읽었던 엔티티나 늦게 끝난 수집으로 완료일이 역행하지 않게 한다.
     * 호출 전 판매 저장을 커밋해야 하며, 호출하는 쪽에서 연동 행 잠금을 잡지 않는다.
     * 잠금 획득 시도마다 최대 3초 기다린다. 시간 초과면 기록을 롤백하고 잠금 예외를 호출자에게 전달한다.
     * 실제 POS 판매 수집기는 아직 없어 자동 호출되지 않는다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordSalesCompleteThrough(Long storeId, Long integrationId, LocalDate completeThrough) {
        LocalDate today = LocalDate.now(KST);
        if (completeThrough == null || !completeThrough.isBefore(today)) {
            throw new IntegrationSalesSyncException("INTEGRATION_INVALID_COMPLETE_THROUGH", "판매 수집 완료일은 한국 날짜로 어제까지 지정할 수 있습니다");
        }
        integrationRepository.useSalesCompletionLockTimeout();
        Integration integration = integrationRepository.findByIdAndStoreIdForUpdate(integrationId, storeId)
                .orElseThrow(() -> new IntegrationSalesSyncException("INTEGRATION_INVALID_POS", "이 매장의 POS 연동이 아닙니다"));
        if (integration.getProvider() != IntegrationProvider.TOSS_PLACE) {
            throw new IntegrationSalesSyncException("INTEGRATION_INVALID_POS", "이 매장의 POS 연동이 아닙니다");
        }
        if (integration.salesCompleteThrough().filter(day -> day.isBefore(today) && !day.isBefore(completeThrough)).isPresent()) {
            return;
        }
        integration.recordSalesCompleteThrough(completeThrough);
    }

    /**
     * integrationId 가 이 매장의 POS 연동인지 확인한다 (준표 saveOrders 가 맨 앞에서 한 번 부른다).
     * - 화면에서 부르는 API 가 아니라 서버 안에서 부르는 함수라 checkOwner 를 하지 않는다 (MenuService.resolve 와 같음)
     * - status 는 보지 않는다: 연결 해제 후 데이터 보존 범위가 미정이라 해제된 연동의 늦은 판매도 받는다
     *
     * @throws ResponseStatusException 400: 연동이 없거나 다른 매장 것이거나 POS 연동(TOSS_PLACE)이 아닐 때
     */
    @Transactional(readOnly = true)
    public void checkPosIntegration(Long storeId, Long integrationId) {
        Integration integration = integrationRepository.findByIdAndStoreId(integrationId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 매장의 연동이 아닙니다: " + integrationId));
        if (integration.getProvider() != IntegrationProvider.TOSS_PLACE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "POS 연동이 아닙니다: " + integrationId);
        }
    }

    /**
     * 매장의 한 종류 연동들의 연결 상태 (번호 순). 연동이 없으면 빈 목록.
     * 부르는 쪽이 checkOwner 를 이미 했다고 보고 매장 권한을 다시 확인하지 않는다 (입출금 조회 #69 가 부른다).
     */
    @Transactional(readOnly = true)
    public List<IntegrationConnectionResponse> getConnections(Long storeId, IntegrationProvider provider) {
        return integrationRepository.findByStoreIdAndProviderOrderByIdAsc(storeId, provider).stream()
                .map(IntegrationConnectionResponse::from)
                .toList();
    }

    /** 저장 금융 기록의 표시용 출처. 호출자가 소유권을 확인한다. 은행 연결 상태로 실제 수집을 추정하지 않는다. */
    @Transactional(readOnly = true)
    public IntegrationFinancialOriginResponse financialOrigin(Long storeId) {
        var records = integrationRepository.findByStoreIdAndProviderOrderByIdAsc(storeId, IntegrationProvider.OPEN_BANKING);
        LocalDate through = null;
        if (records.isEmpty()) return new IntegrationFinancialOriginResponse("STORED_UNVERIFIED", null);
        for (Integration record : records) {
            if (record.getSyncState() == null || !(record.getSyncState().get("financeData") instanceof java.util.Map<?, ?> data)
                    || !"DEMO".equals(data.get("source")) || !(data.get("demoThrough") instanceof String date)) {
                return new IntegrationFinancialOriginResponse("STORED_UNVERIFIED", null);
            }
            try {
                LocalDate day = LocalDate.parse(date);
                if (!day.toString().equals(date)) return new IntegrationFinancialOriginResponse("STORED_UNVERIFIED", null);
                through = through == null || day.isBefore(through) ? day : through;
            } catch (java.time.format.DateTimeParseException exception) {
                return new IntegrationFinancialOriginResponse("STORED_UNVERIFIED", null);
            }
        }
        return new IntegrationFinancialOriginResponse("DEMO", through);
    }

    /**
     * POS 메뉴 자동 불러오기(#312)가 돌 POS 연동: 모든 매장의 TOSS_PLACE 연동 중 해제(DISCONNECTED)하지 않은 것, 번호 순.
     * 요청자가 없는 정기 작업용이라 매장 권한을 확인하지 않는다.
     */
    @Transactional(readOnly = true)
    public List<PosIntegrationRef> getPosIntegrationsToSync() {
        return integrationRepository.findByProviderAndStatusNotOrderByIdAsc(IntegrationProvider.TOSS_PLACE, IntegrationStatus.DISCONNECTED).stream()
                .map(i -> new PosIntegrationRef(i.getStoreId(), i.getId()))
                .toList();
    }

    /**
     * 화면용 연동 목록 (#155 POS 메뉴 연결 화면이 POS 연동을 고를 때). 내 매장만 (checkOwner). 인증값 · 참조는 주지 않는다.
     *
     * @param provider 비우면 모든 종류
     */
    @Transactional(readOnly = true)
    public List<IntegrationConnectionResponse> getMyConnections(Long memberId, Long storeId, IntegrationProvider provider) {
        storeService.checkOwner(memberId, storeId);
        List<Integration> rows = provider == null
                ? integrationRepository.findByStoreIdOrderByIdAsc(storeId)
                : integrationRepository.findByStoreIdAndProviderOrderByIdAsc(storeId, provider);
        return rows.stream().map(IntegrationConnectionResponse::from).toList();
    }
}
