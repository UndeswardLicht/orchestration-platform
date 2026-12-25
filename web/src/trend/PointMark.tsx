import type { PointKind } from './describe.ts'

/** 3:1 against both themes' backgrounds; each kind also has its own shape, so colour is never the only sign. */
const COLOR: Record<PointKind, string> = {
  usual: 'var(--mantine-color-blue-6)',
  warn: 'var(--mantine-color-orange-8)',
  fail: 'var(--mantine-color-red-7)',
  partial: 'var(--mantine-color-gray-6)',
}

/**
 * One run in the chart and in its legend: circle, diamond (Warn), triangle (Fail) or square (did not complete).
 * Hollow when the run was set up differently; with a ring when it is the baseline.
 */
export function PointMark({
  x,
  y,
  kind,
  hollow = false,
  baseline = false,
}: {
  x: number
  y: number
  kind: PointKind
  hollow?: boolean
  baseline?: boolean
}) {
  const look = {
    fill: hollow ? 'var(--mantine-color-body)' : COLOR[kind],
    stroke: COLOR[kind],
    strokeWidth: 2,
  }
  return (
    <g data-kind={kind} data-hollow={hollow} data-baseline={baseline}>
      {baseline && <circle cx={x} cy={y} r={9} fill="none" stroke="var(--mantine-color-text)" strokeWidth={1.5} />}
      {kind === 'usual' && <circle cx={x} cy={y} r={3.5} {...look} />}
      {kind === 'warn' && <path d={`M${x} ${y - 5.5}l5.5 5.5l-5.5 5.5l-5.5-5.5z`} {...look} />}
      {kind === 'fail' && <path d={`M${x} ${y - 5.5}l5.5 9.5h-11z`} {...look} />}
      {kind === 'partial' && <rect x={x - 4} y={y - 4} width={8} height={8} {...look} />}
    </g>
  )
}
