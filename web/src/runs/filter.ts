import { useSearchParams } from 'react-router'
import type { Verdict } from '../verdicts/describe.ts'
import { RUN_STATUSES, type RunListFilter, type RunStatus } from './api.ts'

/** In the order the filter offers them. */
export const VERDICTS: Verdict[] = ['PASS', 'WARN', 'FAIL', 'NO_BASELINE', 'ERROR', 'PENDING']

const DAY = /^\d{4}-\d{2}-\d{2}$/

type UrlFilter = Omit<RunListFilter, 'scenarioId'>

const KEYS = { status: 'status', verdict: 'verdict', fromDay: 'from', toDay: 'to' } as const

/**
 * The filters and page of a run list (US-18), kept in the address so that a filtered view can be reloaded or
 * shared: `?status=COMPLETED&verdict=FAIL&from=2026-12-01&to=2026-12-03&page=2`. Values it does not know are ignored.
 * Only its own parameters change, so the scenario page keeps its `version`. A new filter starts on page 1.
 */
export function useRunFilter() {
  const [params, setParams] = useSearchParams()
  const known = <T extends string>(name: string, values: T[]) => {
    const value = params.get(name)
    return values.includes(value as T) ? (value as T) : undefined
  }
  const day = (name: string) => (DAY.test(params.get(name) ?? '') ? params.get(name)! : undefined)

  const filter: UrlFilter = {
    status: known<RunStatus>('status', RUN_STATUSES),
    verdict: known<Verdict>('verdict', VERDICTS),
    fromDay: day('from'),
    toDay: day('to'),
  }
  const page = Math.max(1, Math.floor(Number(params.get('page'))) || 1)

  const change = (edit: (next: URLSearchParams) => void) =>
    setParams((current) => {
      const next = new URLSearchParams(current)
      next.delete('page')
      edit(next)
      return next
    })

  return {
    filter,
    page,
    filtered: Object.values(filter).some(Boolean),
    /** Days in the wrong order: nothing can match, so the list is not asked for. */
    badRange: Boolean(filter.fromDay && filter.toDay && filter.fromDay > filter.toDay),
    setFilter: (changes: Partial<UrlFilter>) =>
      change((next) => {
        for (const [name, value] of Object.entries(changes)) {
          const key = KEYS[name as keyof UrlFilter]
          if (value) next.set(key, value)
          else next.delete(key)
        }
      }),
    setPage: (number: number) =>
      change((next) => {
        if (number > 1) next.set('page', String(number))
      }),
    clear: () => change((next) => Object.values(KEYS).forEach((key) => next.delete(key))),
  }
}
