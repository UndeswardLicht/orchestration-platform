import type { Rule } from '../rules/api.ts'

/** The two default rules a first baseline brings (US-12, D-1), on scenario 12 "Checkout API". */
export const P95_RULE: Rule = {
  id: 31,
  scenarioId: 12,
  metric: 'P95',
  operator: 'LTE',
  toleranceType: 'PERCENT',
  tolerance: 10,
  confirmRuns: 1,
  condition: 'p95 <= baseline + 10 %',
  createdBy: 'dana',
  createdAt: '2026-11-29T09:00:00Z',
  updatedBy: null,
  updatedAt: null,
}

export const ERROR_RATE_RULE: Rule = {
  id: 32,
  scenarioId: 12,
  metric: 'ERROR_RATE',
  operator: 'LTE',
  toleranceType: 'ABSOLUTE',
  tolerance: 1,
  confirmRuns: 1,
  condition: 'error rate <= baseline + 1 pp',
  createdBy: 'dana',
  createdAt: '2026-11-29T09:00:00Z',
  updatedBy: null,
  updatedAt: null,
}

/** A throughput rule someone changed later. */
export const RPS_RULE: Rule = {
  id: 33,
  scenarioId: 12,
  metric: 'RPS',
  operator: 'GTE',
  toleranceType: 'PERCENT',
  tolerance: 5,
  confirmRuns: 1,
  condition: 'rps >= baseline - 5 %',
  createdBy: 'dana',
  createdAt: '2026-11-30T10:00:00Z',
  updatedBy: 'omar',
  updatedAt: '2026-12-01T08:15:00Z',
}
