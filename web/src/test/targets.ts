import type { TargetView } from '../targets/api.ts'

export const TOKEN = 'Hk3n0x8VtqgJ2W1bYc9sR4uZ7eQaLmPdFfE6iOw5TyU'

export function proof(host: string, token = TOKEN) {
  return {
    token,
    filePath: `/.well-known/ltp-verification/${token}`,
    dnsName: `_ltp-challenge.${host}`,
    dnsValue: `ltp-verify=${token}`,
  }
}

/** The Demo Target, verified by its file when the stack starts (as admin; a developer may run but not manage). */
export const DEMO_TARGET: TargetView = {
  id: 1,
  host: 'demo-target',
  status: 'VERIFIED',
  createdBy: 'admin',
  createdAt: '2026-12-06T09:00:00Z',
  verifiedAt: '2026-12-06T09:00:01Z',
  verifiedBy: 'HTTP',
  lastCheckAt: '2026-12-06T09:00:01Z',
  lastError: null,
  canManage: false,
  proof: null,
}

/** Added by the signed-in developer, never checked. */
export const PENDING_TARGET: TargetView = {
  id: 7,
  host: 'api.example.com',
  status: 'PENDING',
  createdBy: 'dana',
  createdAt: '2026-12-06T10:00:00Z',
  verifiedAt: null,
  verifiedBy: null,
  lastCheckAt: null,
  lastError: null,
  canManage: true,
  proof: proof('api.example.com'),
}

export const FAILED_ERROR =
  "HTTPS: connection refused or unreachable; HTTP: the file does not contain this target's token; DNS: no TXT record at _ltp-challenge.api.example.com"

export function failed(target: TargetView = PENDING_TARGET): TargetView {
  return { ...target, status: 'FAILED', lastCheckAt: '2026-12-06T10:05:00Z', lastError: FAILED_ERROR }
}

export function verified(target: TargetView = PENDING_TARGET, by: 'HTTP' | 'DNS' = 'DNS'): TargetView {
  return {
    ...target,
    status: 'VERIFIED',
    verifiedAt: '2026-12-06T10:06:00Z',
    verifiedBy: by,
    lastCheckAt: '2026-12-06T10:06:00Z',
    lastError: null,
  }
}
