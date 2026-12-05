package com.nansogong.service;

import com.nansogong.dto.AgentTrendKeywordsResponse;
import com.nansogong.exception.AgentAnalysisException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 카페 트렌드 키워드 보관 · 조회 (#441). 전국 공통 결과라 매장마다 부르지 않고 Redis 에 하나만 보관해 모든 매장 화면이 같이 쓴다.
 * <ul>
 *   <li>새로 받기({@link #refreshIfStale}): 정기 작업(AgentTrendKeywordJob)만 부른다. 보관된 결과가 없거나 그 baseDate 가
 *       오늘보다 {@link #REFRESH_EVERY_DAYS}일 이상 지났을 때만 Python 을 부르고, 200 이면 응답 JSON 그대로 {@link #TTL} 동안 보관한다.
 *       실패하면 저장하지 않고 다시 부르지 않는다 (다음 날 정기 작업이 다시 부른다). 새 결과를 받기 전까지 이전 결과가 남는다</li>
 *   <li>조회({@link #view}): 보관된 결과만 읽는다. Python 을 부르지 않는다 (요금 · 대기 시간)</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentTrendKeywordService {

    static final String KEY = "trend-keywords";
    /** 2주에 한 번 새로 만든다 (보관된 baseDate 기준) */
    static final int REFRESH_EVERY_DAYS = 14;
    /**
     * 보관 기간은 새로 만드는 주기보다 넉넉히 둔다. 14일로 두면 키가 지워진 뒤 다음 정기 작업까지 화면이 비고,
     * Python 이 실패하면 그 기간이 더 늘어난다. 새 결과로 덮어쓸 때까지 이전 결과를 보여 준다
     */
    static final Duration TTL = Duration.ofDays(30);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final AgentTrendKeywordClient client;
    private final StringRedisTemplate redis;
    private final StoreService storeService;
    private final JsonMapper jsonMapper;

    /** 새로 받은 결과. called = Python 을 불렀는지, saved = 보관했는지 */
    public record Refresh(boolean called, boolean saved) {}

    public Refresh refreshIfStale(Clock clock) {
        LocalDate today = LocalDate.now(clock.withZone(KST));
        AgentTrendKeywordsResponse saved = readSaved();
        if (saved.baseDate() != null && today.isBefore(saved.baseDate().plusDays(REFRESH_EVERY_DAYS))) {
            return new Refresh(false, false);
        }
        AgentTrendKeywordClient.Result result = client.fetch(today);
        if (!result.ok()) {
            log.warn("트렌드 키워드를 받지 못함 (내일 다시 한다): {}", result.errorCode());
            return new Refresh(true, false);
        }
        redis.opsForValue().set(KEY, result.json(), TTL);
        return new Refresh(true, true);
    }

    /** 남의 매장은 403 FORBIDDEN ({ code, message }). 보관된 결과가 없거나 읽을 수 없으면 빈 결과 */
    public AgentTrendKeywordsResponse view(Long memberId, Long storeId) {
        try {
            storeService.checkOwner(memberId, storeId);
        } catch (ResponseStatusException e) {
            throw AgentAnalysisException.from(e);
        }
        return readSaved();
    }

    /** 보관된 결과. 없거나 읽을 수 없으면 빈 결과 */
    private AgentTrendKeywordsResponse readSaved() {
        String json = redis.opsForValue().get(KEY);
        if (json == null) {
            return AgentTrendKeywordsResponse.empty();
        }
        try {
            AgentTrendKeywordsResponse saved = jsonMapper.readValue(json, AgentTrendKeywordsResponse.class);
            return saved == null ? AgentTrendKeywordsResponse.empty() : saved;
        } catch (RuntimeException e) {
            log.warn("보관된 트렌드 키워드를 읽지 못함 ({})", e.getClass().getSimpleName());
            return AgentTrendKeywordsResponse.empty();
        }
    }
}
