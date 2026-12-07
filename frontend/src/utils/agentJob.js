/** AI 작업이 끝난 상태 (공통 GET …/agent/jobs/{jobId} 의 status). 이 밖의 상태는 아직 진행 중이다 */
export const AGENT_JOB_FINISHED = ['SUCCEEDED', 'FAILED', 'CANCELED', 'SUPERSEDED']

const isFinished = (job) => AGENT_JOB_FINISHED.includes(job?.status)

/**
 * AI 작업 진행 조회의 refetchInterval. 조회가 실패하면(403 · 404 · 네트워크) 더 묻지 않고, 끝난 작업도 멈춘다. 그 밖에는 2초마다 다시 읽는다.
 * done: 기능마다 "끝남"을 다르게 볼 때만 넘긴다 (job → true 면 멈춤)
 */
export const pollAgentJob = (done = isFinished) => (query) =>
  query.state.status === 'error' || done(query.state.data) ? false : 2000
