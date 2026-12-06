package com.nansogong.service;

import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.dto.PosIntegrationConnectedEvent;
import com.nansogong.dto.IntegrationFinancialOriginResponse;
import com.nansogong.dto.IntegrationPluginKeyResponse;
import com.nansogong.dto.PosIntegrationRef;
import com.nansogong.dto.PosPluginCaller;
import com.nansogong.exception.IntegrationConnectException;
import com.nansogong.exception.IntegrationSalesSyncException;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.repository.IntegrationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 연동 (POS · 공급처 · 금융). 토스 POS 연결 · 해제, POS 확인 · 연결 상태 조회 · 판매 수집 완료일 조회와 기록을 제공한다.
 * TODO: checkPosIntegration의 기존 ResponseStatusException을 업무 예외로 옮긴다 (기존 오류 응답 계약 확인 후).
 */
@Service
@RequiredArgsConstructor
public class IntegrationService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    /**
     * 토스 연동의 auth_ref. 토스는 앱 하나의 키 쌍으로 모든 가맹점을 불러서 연동마다 저장할 비밀값이 없다.
     * 키 원문은 환경 변수(.env · Secrets)에만 있고, 여기에는 그 위치만 적는다 (auth_ref 는 NOT NULL)
     */
    static final String TOSS_PLACE_AUTH_REF = "env:TOSSPLACE_ACCESS_KEY";
    static final String PLUGIN_KEY_PREFIX = "nsg_";
    /** 토스 가맹점 조회의 "앱이 설치돼 있지 않음": 앱 사용을 끔(403) · 없는 가맹점(404) */
    private static final Set<String> NOT_INSTALLED = Set.of("INTEGRATION_TOSS_APP_NOT_ENABLED", "INTEGRATION_TOSS_MERCHANT_NOT_FOUND");
    static final String MERCHANT_LOCK_PREFIX = "integration:tossplace:merchant-lock:";
    /** 토스 확인 · 저장 · 연결 직후 메뉴 불러오기까지 넉넉히 */
    static final Duration MERCHANT_LOCK_TTL = Duration.ofMinutes(2);
    /** 잠금이 아직 이 처리의 토큰이면 푼다 */
    private static final RedisScript<Long> RELEASE_LOCK = RedisScript.of(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end return 0", Long.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final IntegrationRepository integrationRepository;
    private final StoreService storeService;
    private final IntegrationTossPlaceClient tossPlaceClient;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactionTemplate;
    private final StringRedisTemplate redis;
    private final IntegrationMallTokenStore mallTokenStore;

    /**
     * 토스 POS 연결 (#351, UF-03 1 · 2단계). 내 매장만.
     * 1. 해제하지 않은 같은 가맹점 연동이 있으면 토스를 부르지 않고 409 (이 매장 · 다른 매장 모두)
     * 2. 토스 GET /merchants/{merchantId} 로 확인한다. 트랜잭션 밖에서 부른다. 실패하면 아무것도 저장하지 않는다.
     *    가맹점 사업자번호가 이 매장 사업자번호(가입 때 진위확인)와 다르면 403 (#353: 남의 가맹점을 먼저 연결해 선점하는 것 막기, 목업은 건너뜀)
     * 3. 저장: 이 매장이 해제한 같은 가맹점 행이 있으면 그 행을 다시 연결하고(지난 판매 · 메뉴 연결이 이어진다), 없으면 새 행.
     *    다른 매장이 해제한 가맹점이면 409 (UNIQUE (provider, external_store_id) 라 새 행을 만들 수 없다)
     * 4. 같은 트랜잭션에서 PosIntegrationConnectedEvent 를 발행한다 → 커밋 뒤 POS 메뉴를 한 번 불러온다 (#312)
     *
     * @param merchantId 토스 매장 ID 숫자 (요청 DTO 가 모양을 확인했다)
     */
    public IntegrationConnectionResponse connectTossPlace(Long memberId, Long storeId, String merchantId) {
        storeService.checkOwner(memberId, storeId);
        boolean taken = integrationRepository.findByProviderAndExternalStoreId(IntegrationProvider.TOSS_PLACE, merchantId)
                .filter(i -> i.getStatus() != IntegrationStatus.DISCONNECTED || !i.getStoreId().equals(storeId)).isPresent();
        if (taken) {
            throw IntegrationConnectException.alreadyConnected();
        }
        String businessNumber = tossPlaceClient.checkMerchant(merchantId);
        if (!tossPlaceClient.mock() && !storeService.hasBizRegNo(storeId, businessNumber)) {
            throw IntegrationConnectException.notOwner();
        }
        return save(storeId, merchantId);
    }

    /**
     * 토스 앱 설치 웹훅으로 연결 (#353). 설치한 가맹점의 사업자번호와 같은 매장이 있으면 그 매장에 연결한다 (사장님 입력 없이).
     * 이벤트 본문 대신 토스 GET /merchants/{merchantId} 의 지금 상태를 따른다 (#425 리뷰): 웹훅은 순서가 보장되지 않아서,
     * 삭제 뒤에 늦게 온 설치 이벤트가 앱을 지운 가맹점을 다시 연결하지 않게 한다. 사업자번호도 연결 API 와 같은 토스 응답 값으로 비교한다.
     * 해제한 연동은 설치 이벤트가 해제보다 뒤에 생긴 것일 때만 다시 연결한다 (#425 리뷰: 사장님이 직접 해제한 연결을
     * 늦게 온 옛 설치 이벤트가 되살리지 않게. 해제한 뒤 다시 설치하면 다시 연결된다).
     * 같은 가맹점의 설치 · 삭제 처리는 가맹점 잠금으로 한 번에 하나만 한다 ({@link #withMerchantLock}).
     * 연결 뒤 POS 메뉴를 한 번 불러오는 것은 연결 API 와 같다.
     *
     * @param installedAt 설치 이벤트 createdAt. 모르면 null (해제한 연동은 다시 연결하지 않는다)
     * @return 연결했으면 그 연동. 토스에 앱이 설치돼 있지 않거나, 같은 매장이 없거나(아직 가입 전), 이미 연결돼 있거나,
     *         다른 매장이 가진 가맹점이거나, 해제보다 앞선 설치 이벤트면 empty
     * @throws IntegrationConnectException 503: 토스 장애 · 키 미설정 (웹훅이 실패로 답해 토스가 다시 보낸다)
     * @throws IllegalStateException 같은 가맹점을 다른 웹훅이 처리 중 (웹훅이 실패로 답해 토스가 다시 보낸다)
     */
    public Optional<IntegrationConnectionResponse> connectTossPlaceFromInstall(String merchantId, Instant installedAt) {
        return withMerchantLock(merchantId, () -> {
            Optional<String> businessNumber = installedBusinessNumber(merchantId);
            if (businessNumber.isEmpty() || businessNumber.get().isEmpty()) return Optional.empty();
            Optional<Long> storeId = storeService.findStoreIdByBizRegNo(businessNumber.get());
            if (storeId.isEmpty()) return Optional.empty();
            boolean skip = integrationRepository.findByProviderAndExternalStoreId(IntegrationProvider.TOSS_PLACE, merchantId)
                    .filter(i -> i.getStatus() != IntegrationStatus.DISCONNECTED || !i.getStoreId().equals(storeId.get())
                            || installedAt == null || i.getDisconnectedAt() == null || !installedAt.isAfter(i.getDisconnectedAt()))
                    .isPresent();
            if (skip) return Optional.empty();
            try {
                return Optional.of(save(storeId.get(), merchantId));
            } catch (IntegrationConnectException e) {
                return Optional.empty();   // 같은 가맹점을 동시에 연결해 다른 요청이 먼저 저장했다
            }
        });
    }

    /**
     * 토스 앱 삭제 웹훅으로 해제 (#353). 해제하지 않은 그 가맹점 연동을 해제한다 (행 · 지난 판매는 남는다, {@link #disconnect} 와 같다).
     * 토스에 아직 앱이 설치돼 있으면 해제하지 않는다 (#425 리뷰: 다시 설치한 뒤에 늦게 온 삭제 이벤트가 새 연결을 끊지 않게).
     * 토스 확인은 트랜잭션 밖에서 하고, 확인부터 해제까지 가맹점 잠금 안에서 한다 (#425 리뷰: 그 사이 재설치 웹훅이 끼어들지 않게).
     *
     * @return 해제했으면 true, 앱이 설치돼 있거나 연동이 없거나 이미 해제했으면 false
     * @throws IntegrationConnectException 503: 토스 장애 · 키 미설정 (웹훅이 실패로 답해 토스가 다시 보낸다)
     * @throws IllegalStateException 같은 가맹점을 다른 웹훅이 처리 중 (웹훅이 실패로 답해 토스가 다시 보낸다)
     */
    public boolean disconnectTossPlaceByMerchant(String merchantId) {
        return withMerchantLock(merchantId, () -> {
            if (installedBusinessNumber(merchantId).isPresent()) return false;
            return Boolean.TRUE.equals(transactionTemplate.execute(tx ->
                    integrationRepository.findByProviderAndExternalStoreIdForUpdate(IntegrationProvider.TOSS_PLACE, merchantId)
                            .filter(i -> i.getStatus() != IntegrationStatus.DISCONNECTED)
                            .map(i -> {
                                i.disconnect();
                                return true;
                            }).orElse(false)));
        });
    }

    /**
     * 같은 토스 가맹점의 설치 · 삭제 웹훅 처리를 한 번에 하나만 (서버가 여러 대여도, Redis SET NX + 토큰).
     * 토스 확인을 기다리는 동안 DB 트랜잭션을 붙잡지 않으려고 DB 잠금 대신 쓴다. 이미 잡혀 있으면 기다리지 않고 실패한다
     * (웹훅이 503 으로 답해 토스가 다시 보낸다). 처리 중 서버가 죽어도 {@link #MERCHANT_LOCK_TTL} 뒤 풀린다.
     */
    private <T> T withMerchantLock(String merchantId, Supplier<T> work) {
        String key = MERCHANT_LOCK_PREFIX + merchantId;
        String token = UUID.randomUUID().toString();
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, token, MERCHANT_LOCK_TTL))) {
            throw new IllegalStateException("같은 토스 가맹점의 웹훅을 처리하고 있습니다");
        }
        try {
            return work.get();
        } finally {
            redis.execute(RELEASE_LOCK, List.of(key), token);
        }
    }

    /**
     * 토스에 지금 우리 앱이 설치된 가맹점인지 (GET /merchants/{merchantId}). 웹훅 처리에서 이벤트 순서 대신 지금 상태를 따르려고 쓴다.
     *
     * @return 설치돼 있으면 가맹점 사업자번호 (모양이 틀리면 빈 문자열), 앱을 지웠거나(403) 없는 가맹점(404)이면 empty
     * @throws IntegrationConnectException 503: 토스 장애 · 키 미설정
     */
    private Optional<String> installedBusinessNumber(String merchantId) {
        try {
            String businessNumber = tossPlaceClient.checkMerchant(merchantId);
            return Optional.of(businessNumber == null ? "" : businessNumber);
        } catch (IntegrationConnectException e) {
            if (NOT_INSTALLED.contains(e.getCode())) return Optional.empty();
            throw e;
        }
    }

    /** 토스 가맹점 ID 의 해제하지 않은 연동 (#353 카탈로그 · 주문 웹훅). 요청자가 없는 웹훅용이라 매장 권한을 확인하지 않는다 */
    @Transactional(readOnly = true)
    public Optional<PosIntegrationRef> findActiveTossPlace(String merchantId) {
        return integrationRepository.findByProviderAndExternalStoreId(IntegrationProvider.TOSS_PLACE, merchantId)
                .filter(i -> i.getStatus() != IntegrationStatus.DISCONNECTED)
                .map(i -> new PosIntegrationRef(i.getStoreId(), i.getId()));
    }

    /** 3 · 4단계: 저장 (새 행 또는 이 매장이 해제한 행 다시 연결) → 커밋 뒤 POS 메뉴 불러오기 */
    private IntegrationConnectionResponse save(Long storeId, String merchantId) {
        try {
            return transactionTemplate.execute(tx -> {
                Integration integration = integrationRepository
                        .findByProviderAndExternalStoreIdForUpdate(IntegrationProvider.TOSS_PLACE, merchantId)
                        .map(existing -> reconnect(existing, storeId))
                        .orElseGet(() -> integrationRepository.saveAndFlush(
                                Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, merchantId, TOSS_PLACE_AUTH_REF)));
                events.publishEvent(new PosIntegrationConnectedEvent(storeId, integration.getId()));
                return IntegrationConnectionResponse.from(integration);
            });
        } catch (DataIntegrityViolationException e) {
            throw IntegrationConnectException.alreadyConnected();   // 같은 가맹점을 동시에 연결해 다른 요청이 먼저 저장했다
        }
    }

    /** 잠근 기존 행: 이 매장이 해제한 것만 다시 연결한다 (토스 확인 사이에 다른 요청이 연결했을 수 있어 다시 본다) */
    private Integration reconnect(Integration existing, Long storeId) {
        if (existing.getStatus() != IntegrationStatus.DISCONNECTED || !existing.getStoreId().equals(storeId)) {
            throw IntegrationConnectException.alreadyConnected();
        }
        existing.reconnect();
        return existing;
    }

    /**
     * 토스 POS · 쇼핑몰 연결 해제 (#351 · #465, UF-03 8단계). 내 매장의 토스 연동 · 쇼핑몰 연결만. 쇼핑몰은 커밋 뒤 Redis 연결 토큰도 지운다. 상태를 DISCONNECTED 로 바꾸고 해제 시각을 남긴다.
     * 행 · 지난 판매 · POS 메뉴 연결은 지우지 않는다. 해제하면 정기 메뉴 불러오기 · 판매 수집 완료일 계산에서 빠진다.
     * 이미 해제했으면 그대로 돌려준다 (같은 요청을 두 번 보내도 결과가 같다).
     */
    @Transactional
    public IntegrationConnectionResponse disconnect(Long memberId, Long storeId, Long integrationId) {
        storeService.checkOwner(memberId, storeId);
        Integration integration = integrationRepository.findByIdAndStoreIdForUpdate(integrationId, storeId)
                .orElseThrow(IntegrationConnectException::notFound);
        boolean mall = integration.getProvider() == IntegrationProvider.SUPPLIER
                && IntegrationMallTokenStore.isMallAuthRef(integration.getAuthRef());
        if (integration.getProvider() != IntegrationProvider.TOSS_PLACE && !mall) {
            throw IntegrationConnectException.notTossPlace();
        }
        integration.disconnect();
        if (mall) {     // 쇼핑몰 연결 (#465): 커밋 뒤 Redis 의 연결 토큰을 지운다 (끊은 뒤에는 실행기에 넘기지 않는다)
            String authRef = integration.getAuthRef();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    mallTokenStore.deleteByAuthRef(authRef);
                }
            });
        }
        return IntegrationConnectionResponse.from(integration);
    }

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
     * 토스 판매 수집(PosSalesSyncService)이 부른다.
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
        findPosIntegration(storeId, integrationId);
    }

    /**
     * POS 연동 하나의 판매 수집 완료일 (#352). 수집기가 다음 조회 시작점을 정할 때 쓴다.
     * 오늘 · 미래 날짜는 없는 것으로 본다 (매장 완료일 집계와 같다). 확인은 {@link #checkPosIntegration} 과 같다.
     */
    @Transactional(readOnly = true)
    public Optional<LocalDate> posSalesCompleteThrough(Long storeId, Long integrationId) {
        LocalDate today = LocalDate.now(KST);
        return findPosIntegration(storeId, integrationId).salesCompleteThrough().filter(day -> day.isBefore(today));
    }

    /**
     * 이 매장의 POS 연동 하나의 연결 상태 (상태 · 가맹점 ID 등). POS 메뉴 불러오기(#344)가 부른다.
     * 확인은 {@link #checkPosIntegration} 과 같고 status 는 보지 않는다 (해제 여부는 부르는 쪽이 판단). 매장 권한은 부르는 쪽이 확인한다.
     *
     * @throws ResponseStatusException 400: 연동이 없거나 다른 매장 것이거나 POS 연동(TOSS_PLACE)이 아닐 때
     */
    @Transactional(readOnly = true)
    public IntegrationConnectionResponse getPosConnection(Long storeId, Long integrationId) {
        return IntegrationConnectionResponse.from(findPosIntegration(storeId, integrationId));
    }

    private Integration findPosIntegration(Long storeId, Long integrationId) {
        Integration integration = integrationRepository.findByIdAndStoreId(integrationId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 매장의 연동이 아닙니다: " + integrationId));
        if (integration.getProvider() != IntegrationProvider.TOSS_PLACE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "POS 연동이 아닙니다: " + integrationId);
        }
        return integration;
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
     * 토스 POS 플러그인 키 발급 · 다시 발급 (#393 리뷰: 매장마다 다른 키). 내 매장의 연결된 토스 연동만.
     * 키 원문(nsg_ + 무작위 32바이트)은 응답으로 한 번만 주고, DB 에는 SHA-256 만 둔다. 다시 발급하면 전 키는 바로 못 쓴다
     */
    @Transactional
    public IntegrationPluginKeyResponse issuePluginKey(Long memberId, Long storeId, Long integrationId) {
        storeService.checkOwner(memberId, storeId);
        Integration integration = integrationRepository.findByIdAndStoreIdForUpdate(integrationId, storeId)
                .orElseThrow(IntegrationConnectException::notFound);
        if (integration.getProvider() != IntegrationProvider.TOSS_PLACE) {
            throw IntegrationConnectException.notTossPlace();
        }
        if (integration.getStatus() != IntegrationStatus.CONNECTED) {
            throw IntegrationConnectException.notConnected();
        }
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String key = PLUGIN_KEY_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        Instant now = Instant.now();
        integration.issuePluginKey(pluginKeyHash(key), now);
        return new IntegrationPluginKeyResponse(integration.getId(), key, now);
    }

    /**
     * 토스 POS 플러그인(#393)이 보낸 키의 연결된(CONNECTED) 토스 연동. 키가 없거나 해제 · 오류 상태면 빈 값.
     * 플러그인 요청에는 사용자가 없어 매장 권한 대신 이 키로 매장을 정한다 (PosPluginKeyFilter)
     */
    @Transactional(readOnly = true)
    public Optional<PosPluginCaller> findPluginCaller(String pluginKey) {
        if (pluginKey == null || pluginKey.isBlank()) {
            return Optional.empty();
        }
        return integrationRepository.findByPluginKeyHash(pluginKeyHash(pluginKey.strip()))
                .filter(i -> i.getProvider() == IntegrationProvider.TOSS_PLACE && i.getStatus() == IntegrationStatus.CONNECTED)
                .map(i -> new PosPluginCaller(i.getStoreId(), i.getId(), i.getExternalStoreId()));
    }

    /** SHA-256 16진수. 키가 무작위 32바이트라 솔트 없이도 거꾸로 찾을 수 없다 */
    static String pluginKeyHash(String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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
