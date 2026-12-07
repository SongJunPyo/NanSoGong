package com.nansogong.dto;

/**
 * 화면을 다시 열었을 때 이어서 볼 진행 중 AI 작업 (#573 · #574). 시작 API와 같은 업무 키로 찾는다.
 *
 * @param runningJob 진행 중 작업. 없으면 null. 진행 상태는 GET …/agent/jobs/{jobId} 로 본다
 */
public record AgentRunningJobResponse(AgentJobResponse runningJob) {
}
