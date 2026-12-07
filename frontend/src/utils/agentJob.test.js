import test from 'node:test'
import assert from 'node:assert/strict'
import { AGENT_JOB_FINISHED, pollAgentJob } from './agentJob.js'

const query = (status, data) => ({ state: { status, data } })

test('진행 중이면 2초마다, 끝났거나 조회가 실패하면 멈춘다', () => {
  const poll = pollAgentJob()
  assert.equal(poll(query('pending', undefined)), 2000)
  assert.equal(poll(query('success', { status: 'RUNNING' })), 2000)
  for (const status of AGENT_JOB_FINISHED) assert.equal(poll(query('success', { status })), false)
  assert.equal(poll(query('error', { status: 'RUNNING' })), false)
})

test('기능마다 끝남을 다르게 보면 그 기준으로 멈춘다', () => {
  const poll = pollAgentJob((job) => job?.status === 'SUCCEEDED')
  assert.equal(poll(query('success', { status: 'FAILED' })), 2000)
  assert.equal(poll(query('success', { status: 'SUCCEEDED' })), false)
})
