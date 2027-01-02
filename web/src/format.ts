const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' })

/** A server timestamp (ISO 8601) in the user's locale and time zone, e.g. "26 Nov 2026, 09:30". */
export function formatDateTime(iso: string): string {
  return dateTime.format(new Date(iso))
}

const time = new Intl.DateTimeFormat(undefined, { timeStyle: 'medium' })

/** The time of a server timestamp with seconds, in the user's time zone, e.g. "10:00:13". */
export function formatTime(iso: string): string {
  return time.format(new Date(iso))
}

/** How long ago a server timestamp was, e.g. "just now", "8 s ago", "3 min ago", "2 h ago", "4 days ago". */
export function formatAgo(iso: string, now: number): string {
  const seconds = Math.max(0, Math.floor((now - new Date(iso).getTime()) / 1000))
  if (seconds < 2) return 'just now'
  if (seconds < 60) return `${seconds} s ago`
  const minutes = Math.floor(seconds / 60)
  if (minutes < 60) return `${minutes} min ago`
  const hours = Math.floor(minutes / 60)
  if (hours < 24) return `${hours} h ago`
  const days = Math.floor(hours / 24)
  return `${days} ${days === 1 ? 'day' : 'days'} ago`
}

/** Memory in MB as people read it: "512 MB", "4 GB", "1.5 GB". */
export function formatMemory(mb: number): string {
  if (mb < 1024) return `${mb} MB`
  const gb = Math.round((mb / 1024) * 10) / 10
  return `${gb} GB`
}

/** "1 000": a thousands separator that never breaks the line (a no-break space). */
export function formatNumber(value: number): string {
  return new Intl.NumberFormat('en-US').format(value).replace(/,/g, '\u00a0')
}

/** A request rate limit in words: "1 request/s", "1 000 requests/s". */
export function formatRequestRate(perSecond: number): string {
  return `${formatNumber(perSecond)} ${perSecond === 1 ? 'request' : 'requests'}/s`
}

/** The start of a local day as an instant: `2026-12-01` → midnight of 1 Dec where the user is. */
export function startOfDay(day: string): string | undefined {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day)
  if (!match) return undefined
  return new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3])).toISOString()
}

/** The end of a local day as an exclusive instant: `2026-12-03` → midnight starting 4 Dec. */
export function endOfDay(day: string): string | undefined {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day)
  if (!match) return undefined
  return new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3]) + 1).toISOString()
}
