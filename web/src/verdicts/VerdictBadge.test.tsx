import { MantineProvider } from '@mantine/core'
import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { VerdictBadge } from './VerdictBadge.tsx'

const show = (ui: React.ReactElement) => render(<MantineProvider>{ui}</MantineProvider>)

describe('VerdictBadge', () => {
  it('calls the baseline run itself "Not compared", not "No baseline" (HE-20)', () => {
    show(<VerdictBadge verdict="NO_BASELINE" baseline labelled />)
    expect(screen.getByText('Verdict: Not compared')).toBeInTheDocument()
    expect(screen.getByTitle(/had no baseline when this run ended/)).toBeInTheDocument()
  })

  it('keeps the verdict of a baseline run that was compared, and of a run without a baseline', () => {
    show(
      <>
        <VerdictBadge verdict="PASS" baseline />
        <VerdictBadge verdict="NO_BASELINE" />
      </>,
    )
    expect(screen.getByText('Pass')).toBeInTheDocument()
    expect(screen.getByText('No baseline')).toBeInTheDocument()
  })

  it('fills the verdicts that need attention (HE-21)', () => {
    show(
      <>
        <VerdictBadge verdict="FAIL" />
        <VerdictBadge verdict="WARN" />
        <VerdictBadge verdict="PASS" />
      </>,
    )
    const variant = (label: string) => screen.getByText(label).closest('[data-variant]')?.getAttribute('data-variant')
    expect(variant('Fail')).toBe('filled')
    expect(variant('Warn')).toBe('filled')
    expect(variant('Pass')).toBe('dot')
  })
})
