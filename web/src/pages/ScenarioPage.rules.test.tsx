import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import type { Rule } from '../rules/api.ts'
import { CSRF_TOKEN, DEVELOPER, json, noContent, signedInAs, VIEWER, type FakeRoutes } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { ERROR_RATE_RULE, P95_RULE, RPS_RULE } from '../test/rules.ts'
import { BASELINE } from '../test/runs.ts'
import { CHECKOUT_DETAILS, CHECKOUT_V1 } from '../test/scenarios.ts'

const RULES = 'GET /api/v1/scenarios/12/rules'

/** Checkout with version 1, a baseline (unless `baseline` is false), and these rules, which the handlers change. */
function rulesApi(user: typeof DEVELOPER, rules: Rule[], extra: FakeRoutes = {}, baseline = true) {
  let current = rules
  const api = signedInAs(user, {
    'GET /api/v1/scenarios/12': () => json(200, CHECKOUT_DETAILS),
    'GET /api/v1/scenarios/12/versions': () =>
      json(200, [
        { id: 31, version: 1, sha256: CHECKOUT_V1.sha256, createdBy: 'dana', createdAt: CHECKOUT_V1.createdAt },
      ]),
    'GET /api/v1/scenarios/12/baselines': () => json(200, baseline ? [BASELINE] : []),
    [RULES]: () => json(200, current),
    'GET /api/v1/runs': () => json(200, { items: [], page: 0, size: 20, total: 0 }),
    ...extra,
  })
  return { ...api, set: (next: Rule[]) => (current = next) }
}

async function rulesSection() {
  return within(await screen.findByRole('region', { name: 'Threshold rules' }))
}

describe('ScenarioPage: threshold rules (US-12)', () => {
  it('lists the rules with who added and changed them; a viewer sees them masked and cannot change them', async () => {
    rulesApi(VIEWER, [
      { ...P95_RULE, createdBy: 'd***' },
      { ...RPS_RULE, createdBy: 'd***', updatedBy: 'o***' },
    ])
    renderRoute('/scenarios/12')

    const section = await rulesSection()
    const p95 = await section.findByRole('listitem', { name: 'p95 ≤ baseline + 10 %' })
    expect(
      within(p95).getByText(
        'p95 response time at most the baseline plus 10 % of the baseline. Fails the first run that breaks it.',
      ),
    ).toBeInTheDocument()
    expect(within(p95).getByText(/^Added by d\*\*\* on/)).toBeInTheDocument()
    const rps = section.getByRole('listitem', { name: 'rps ≥ baseline - 5 %' })
    expect(within(rps).getByText(/changed by o\*\*\* on/)).toBeInTheDocument()
    expect(section.queryByRole('button', { name: 'Add rule' })).not.toBeInTheDocument()
    expect(section.queryByRole('button', { name: 'Change' })).not.toBeInTheDocument()
    expect(section.queryByRole('button', { name: 'Delete' })).not.toBeInTheDocument()
  })

  // Found in the Sprint 4 exit demo: the default rule said "plus 1 percentage points"
  it('says "1 percentage point" but "0.5 percentage points" in the sentence of a rule', async () => {
    rulesApi(DEVELOPER, [
      ERROR_RATE_RULE,
      { ...ERROR_RATE_RULE, id: 33, operator: 'GTE', tolerance: 0.5, condition: 'error rate >= baseline - 0.5 pp' },
    ])
    renderRoute('/scenarios/12')

    const section = await rulesSection()
    const one = await section.findByRole('listitem', { name: 'error rate ≤ baseline + 1 pp' })
    expect(
      within(one).getByText(
        'Error rate at most the baseline plus 1 percentage point. Fails the first run that breaks it.',
      ),
    ).toBeInTheDocument()
    const half = section.getByRole('listitem', { name: 'error rate ≥ baseline - 0.5 pp' })
    expect(
      within(half).getByText(/^Error rate at least the baseline minus 0\.5 percentage points\./),
    ).toBeInTheDocument()
  })

  // Acceptance criterion: a valid rule is saved and attached to the scenario
  it('adds a rule: choosing requests per second checks it at least, and the list shows the saved rule', async () => {
    const api = rulesApi(DEVELOPER, [P95_RULE, ERROR_RATE_RULE], {
      'POST /api/v1/scenarios/12/rules': () => {
        api.set([P95_RULE, ERROR_RATE_RULE, RPS_RULE])
        return json(201, RPS_RULE)
      },
    })
    renderRoute('/scenarios/12')
    const user = userEvent.setup()

    await user.click(await (await rulesSection()).findByRole('button', { name: 'Add rule' }))
    const dialog = within(await screen.findByRole('dialog', { name: 'Add a rule' }))
    await user.click(dialog.getByRole('combobox', { name: /^Metric/ }))
    await user.click(await screen.findByRole('option', { name: 'Requests per second', hidden: true }))
    expect(dialog.getByRole('combobox', { name: /^The run's value must be/ })).toHaveValue('at least (≥)')
    const tolerance = dialog.getByRole('textbox', { name: /^Tolerance/ })
    await user.clear(tolerance)
    await user.type(tolerance, '5')
    expect(dialog.getByText('rps ≥ baseline - 5 %')).toBeInTheDocument()
    await user.click(dialog.getByRole('button', { name: 'Add the rule' }))

    expect(await (await rulesSection()).findByRole('listitem', { name: 'rps ≥ baseline - 5 %' })).toBeInTheDocument()
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    const [post] = api.callsTo('POST /api/v1/scenarios/12/rules')
    expect(post!.headers.get('X-XSRF-TOKEN')).toBe(CSRF_TOKEN)
    expect(await post!.json()).toEqual({
      metric: 'RPS',
      operator: 'GTE',
      toleranceType: 'PERCENT',
      tolerance: 5,
      confirmRuns: 1,
    })
  })

  // Acceptance criterion: invalid values are rejected with a message (here before sending, BVA 1000.001 %)
  it('says what is wrong with a tolerance before sending it', async () => {
    const api = rulesApi(DEVELOPER, [P95_RULE, ERROR_RATE_RULE])
    renderRoute('/scenarios/12')
    const user = userEvent.setup()

    await user.click(await (await rulesSection()).findByRole('button', { name: 'Add rule' }))
    const dialog = within(await screen.findByRole('dialog', { name: 'Add a rule' }))
    const tolerance = dialog.getByRole('textbox', { name: /^Tolerance/ })
    await user.clear(tolerance)
    await user.type(tolerance, '1000.001')
    await user.click(dialog.getByRole('button', { name: 'Add the rule' }))

    expect(await dialog.findByText('The tolerance must be at most 1,000 % of the baseline.')).toBeInTheDocument()
    expect(api.callsTo('POST /api/v1/scenarios/12/rules')).toHaveLength(0)
  })

  it("shows the server's field errors and its refusal of a second rule for the same metric", async () => {
    let answer = 0
    rulesApi(DEVELOPER, [P95_RULE, ERROR_RATE_RULE], {
      'POST /api/v1/scenarios/12/rules': () =>
        answer++ === 0
          ? json(400, {
              status: 400,
              detail: 'Validation failed',
              errors: [{ field: 'tolerance', message: 'The tolerance must be at most 1000000 (ms).' }],
            })
          : json(409, {
              status: 409,
              detail:
                'Scenario 12 already has a rule for p95 <=: rule 31 (p95 <= baseline + 10 %). Change that rule instead.',
            }),
    })
    renderRoute('/scenarios/12')
    const user = userEvent.setup()

    await user.click(await (await rulesSection()).findByRole('button', { name: 'Add rule' }))
    const dialog = within(await screen.findByRole('dialog', { name: 'Add a rule' }))
    await user.click(dialog.getByRole('button', { name: 'Add the rule' }))
    expect(await dialog.findByText('The tolerance must be at most 1000000 (ms).')).toBeInTheDocument()

    await user.click(dialog.getByRole('button', { name: 'Add the rule' }))
    expect(await dialog.findByRole('alert')).toHaveTextContent('already has a rule for p95 <=: rule 31')
    expect(screen.getByRole('dialog', { name: 'Add a rule' })).toBeInTheDocument()
  })

  it('offers the error rate in percentage points only', async () => {
    rulesApi(DEVELOPER, [P95_RULE])
    renderRoute('/scenarios/12')
    const user = userEvent.setup()

    await user.click(await (await rulesSection()).findByRole('button', { name: 'Add rule' }))
    const dialog = within(await screen.findByRole('dialog', { name: 'Add a rule' }))
    await user.click(dialog.getByRole('combobox', { name: /^Metric/ }))
    await user.click(await screen.findByRole('option', { name: 'Error rate', hidden: true }))

    expect(dialog.getByText('Percentage points')).toBeInTheDocument()
    expect(dialog.queryByText('Percent')).not.toBeInTheDocument()
    expect(dialog.getByText(/^percentage points; 0 = no worse than the baseline/)).toBeInTheDocument()
  })

  it('changes a rule', async () => {
    const widened = {
      ...P95_RULE,
      tolerance: 15,
      condition: 'p95 <= baseline + 15 %',
      updatedBy: 'dana',
      updatedAt: '2026-12-11T10:00:00Z',
    }
    const api = rulesApi(DEVELOPER, [P95_RULE, ERROR_RATE_RULE], {
      'PUT /api/v1/scenarios/12/rules/31': () => {
        api.set([widened, ERROR_RATE_RULE])
        return json(200, widened)
      },
    })
    renderRoute('/scenarios/12')
    const user = userEvent.setup()

    const p95 = await (await rulesSection()).findByRole('listitem', { name: 'p95 ≤ baseline + 10 %' })
    await user.click(within(p95).getByRole('button', { name: 'Change' }))
    const dialog = within(await screen.findByRole('dialog', { name: 'Change the rule' }))
    const tolerance = dialog.getByRole('textbox', { name: /^Tolerance/ })
    expect(tolerance).toHaveValue('10')
    await user.clear(tolerance)
    await user.type(tolerance, '15')
    await user.click(dialog.getByRole('button', { name: 'Save the rule' }))

    expect(await (await rulesSection()).findByRole('listitem', { name: 'p95 ≤ baseline + 15 %' })).toBeInTheDocument()
    expect(await api.callsTo('PUT /api/v1/scenarios/12/rules/31')[0]!.json()).toEqual({
      metric: 'P95',
      operator: 'LTE',
      toleranceType: 'PERCENT',
      tolerance: 15,
      confirmRuns: 1,
    })
  })

  // US-14: a rule that fails only on 2 runs in a row; the form says what that means and the list shows it
  it('sets on how many runs in a row a rule must be broken before a run fails', async () => {
    const confirmed = {
      ...P95_RULE,
      confirmRuns: 2,
      updatedBy: 'dana',
      updatedAt: '2026-12-11T10:00:00Z',
    }
    const api = rulesApi(DEVELOPER, [P95_RULE, ERROR_RATE_RULE], {
      'PUT /api/v1/scenarios/12/rules/31': () => {
        api.set([confirmed, ERROR_RATE_RULE])
        return json(200, confirmed)
      },
    })
    renderRoute('/scenarios/12')
    const user = userEvent.setup()

    const p95 = await (await rulesSection()).findByRole('listitem', { name: 'p95 ≤ baseline + 10 %' })
    expect(within(p95).getByText(/Fails the first run that breaks it\./)).toBeInTheDocument()
    await user.click(within(p95).getByRole('button', { name: 'Change' }))
    const dialog = within(await screen.findByRole('dialog', { name: 'Change the rule' }))
    const runs = dialog.getByRole('textbox', { name: /^Confirmation/ })
    expect(runs).toHaveValue('1')

    // BVA: 6 is one above the most a rule may ask for
    await user.clear(runs)
    await user.type(runs, '6')
    await user.click(dialog.getByRole('button', { name: 'Save the rule' }))
    expect(
      await dialog.findByText('Confirmation must be a whole number from 1 to 5 (1 = the first broken run fails).'),
    ).toBeInTheDocument()
    expect(api.callsTo('PUT /api/v1/scenarios/12/rules/31')).toHaveLength(0)

    await user.clear(runs)
    await user.type(runs, '2')
    expect(dialog.getByText(/Fails on 2 runs in a row; the first gives a warning\./)).toBeInTheDocument()
    await user.click(dialog.getByRole('button', { name: 'Save the rule' }))

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    const saved = await (await rulesSection()).findByRole('listitem', { name: 'p95 ≤ baseline + 10 %' })
    expect(await within(saved).findByText(/Fails on 2 runs in a row; the first gives a warning\./)).toBeInTheDocument()
    expect(await api.callsTo('PUT /api/v1/scenarios/12/rules/31')[0]!.json()).toEqual({
      metric: 'P95',
      operator: 'LTE',
      toleranceType: 'PERCENT',
      tolerance: 10,
      confirmRuns: 2,
    })
  })

  it('deletes a rule after a confirmation', async () => {
    const api = rulesApi(DEVELOPER, [P95_RULE, ERROR_RATE_RULE], {
      'DELETE /api/v1/scenarios/12/rules/32': () => {
        api.set([P95_RULE])
        return noContent()
      },
    })
    renderRoute('/scenarios/12')
    const user = userEvent.setup()

    const errorRate = await (await rulesSection()).findByRole('listitem', { name: 'error rate ≤ baseline + 1 pp' })
    await user.click(within(errorRate).getByRole('button', { name: 'Delete' }))
    const dialog = within(await screen.findByRole('dialog', { name: 'Delete the rule?' }))
    await user.click(dialog.getByRole('button', { name: 'Delete' }))

    await waitFor(() =>
      expect(screen.queryByRole('listitem', { name: 'error rate ≤ baseline + 1 pp' })).not.toBeInTheDocument(),
    )
    expect(api.callsTo('DELETE /api/v1/scenarios/12/rules/32')).toHaveLength(1)
  })

  // Decision of 11 Dec: a scenario with a baseline keeps at least one rule
  it('does not offer to delete the last rule of a scenario with a baseline, and says why', async () => {
    rulesApi(DEVELOPER, [P95_RULE])
    renderRoute('/scenarios/12')

    const section = await rulesSection()
    const p95 = await section.findByRole('listitem', { name: 'p95 ≤ baseline + 10 %' })
    expect(within(p95).getByRole('button', { name: 'Change' })).toBeInTheDocument()
    expect(within(p95).queryByRole('button', { name: 'Delete' })).not.toBeInTheDocument()
    expect(section.getByText(/^The last rule stays while the scenario has a baseline/)).toBeInTheDocument()
  })

  it('without a baseline: says runs cannot be checked yet and which rules the first baseline brings', async () => {
    rulesApi(DEVELOPER, [], {}, false)
    renderRoute('/scenarios/12')

    const section = await rulesSection()
    expect(await section.findByText(/^No baseline yet, so runs cannot be checked/)).toHaveTextContent(
      'it gets two: p95 ≤ baseline + 10 % and error rate ≤ baseline + 1 percentage point',
    )
    expect(section.getByText('No rules yet.')).toBeInTheDocument()
  })
})
