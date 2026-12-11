/// <reference types="node" />
import { readdirSync, readFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import { ACTION_LABEL, actionLabel, isWarning } from './api.ts'

/** The Control Service's Java sources, next to this project in the repository (Vitest runs in `web/`). */
const JAVA = resolve(process.cwd(), '../control-service/src/main/java')

/**
 * Every action the Control Service writes to the audit log: the `area.verb` literals in calls of
 * `audit.record…(…)`, `audit(…)`, `write(…)` and in `static final String` constants (such as
 * `Audit.EGRESS_VIOLATION`). The logger name `ltp.audit` is not an action.
 */
function backendActions(): Set<string> {
  const actions = new Set<string>()
  const files = readdirSync(JAVA, { recursive: true, encoding: 'utf8' }).filter((f) => f.endsWith('.java'))
  for (const file of files) {
    for (const line of readFileSync(join(JAVA, file), 'utf8').split('\n')) {
      if (!/\b(record\w*|audit|write)\(|static final String/.test(line)) continue
      for (const match of line.matchAll(/"([a-z][a-z0-9]*\.[a-z][a-z0-9_]*)"/g)) {
        if (!match[1]!.startsWith('ltp.')) actions.add(match[1]!)
      }
    }
  }
  return actions
}

describe('audit action labels', () => {
  const actions = backendActions()

  it('finds the actions in the Control Service sources', () => {
    // Guards against a moved folder or a changed call, which would make the next test pass on nothing
    expect(actions).toContain('run.started')
    expect(actions).toContain('egress.violation')
    expect(actions).toContain('baseline.set')
    expect(actions.size).toBeGreaterThanOrEqual(18)
  })

  it('has a readable name for every action the Control Service writes (Sprint 3 exit demo)', () => {
    const missing = [...actions].filter((action) => !(action in ACTION_LABEL)).sort()
    expect(missing, 'add these to ACTION_LABEL in src/audit/api.ts').toEqual([])
  })

  it('names no action the Control Service does not write', () => {
    expect(Object.keys(ACTION_LABEL).filter((action) => !actions.has(action))).toEqual([])
  })

  it('shows an unknown action as it is', () => {
    expect(actionLabel('report.exported')).toBe('report.exported')
  })

  it('marks refusals, failures and a call to another host as warnings', () => {
    const warnings = Object.keys(ACTION_LABEL).filter(isWarning).sort()
    expect(warnings).toEqual([
      'auth.sign_in_failed',
      'egress.violation',
      'run.failed',
      'run.refused',
      'target.verification_failed',
    ])
  })
})
