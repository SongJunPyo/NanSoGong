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
 *   <li>새로 받기({@link #refreshIfMissing}): 정기 작업(AgentTrendKeywordJob)만 부른다. 보관된 결과가 없을 때만 Python 을 부르고,
 *       200 이면 응답 JSON 그대로 {@link #TTL} 동안 보관한다. 실패하면 저장하지 않고 다시 부르지 않는다 (다음 날 정기 작업이 다시 부른다)</li>
 *   <li>조회({@link #view}): 보관된 결과만 읽는다. Python 을 부르지 않는다 (요금 · 대기 시간)</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentTrendKeywordService {

    static final String KEY = "trend-keywords";
    /** 2주에 한 번 새로 만든다 */
    static final Duration TTL = Duration.ofDays(14);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final AgentTrendKeywordClient client;
    private final StringRedisTemplate redis;
    private final StoreService storeService;
    private final JsonMapper jsonMapper;

    /** 새로 받은 결과. called = Python 을 불렀는지, saved = 보관했는지 */
    public record Refresh(boolean called, boolean saved) {}

    public Refresh refreshIfMissing(Clock clock) {
        if (Boolean.TRUE.equals(redis.hasKey(KEY))) {
            return new Refresh(false, false);
        }
        AgentTrendKeywordClient.Result result = client.fetch(LocalDate.now(clock.withZone(KST)));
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
