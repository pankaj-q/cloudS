import type { ProblemError, ProblemSummary, ProblemPage, ProblemStatsResponse, RuleView, MeResponse, StatusChangeRequest, LoginRequest, LoginResponse } from './types'

const BASE = import.meta.env.VITE_API_BASE || '/api/v1'

export async function login(body: LoginRequest): Promise<LoginResponse> {
  const res = await fetch(`${BASE}/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
  if (!res.ok) {
    const txt = await res.text()
    throw new Error(`login failed: ${res.status} ${txt}`)
  }
  return res.json()
}

export function getToken(): string | null {
  if (typeof window === 'undefined') return null
  return sessionStorage.getItem('token')
}

export function setToken(token: string) {
  sessionStorage.setItem('token', token)
}

export function clearToken() {
  sessionStorage.removeItem('token')
}

export function getUsername(): string | null {
  if (typeof window === 'undefined') return null
  const token = getToken()
  if (!token) return null
  try {
    const payload = JSON.parse(atob(token.split('.')[1]))
    return payload.sub || null
  } catch {
    return null
  }
}

export function getRole(): string | null {
  if (typeof window === 'undefined') return null
  const token = getToken()
  if (!token) return null
  try {
    const payload = JSON.parse(atob(token.split('.')[1]))
    return payload.role || null
  } catch {
    return null
  }
}

export async function me(): Promise<MeResponse> {
  const res = await fetch(`${BASE}/auth/me`, {
    headers: { Authorization: `Bearer ${getToken()}` },
  })
  if (!res.ok) throw new Error('me failed')
  return res.json()
}

export async function listProblems(params: {
  status?: string; severity?: string; ruleCode?: string; instanceId?: string
  q?: string; from?: string; to?: string; page?: number; size?: number; sort?: string
}): Promise<ProblemPage> {
  const qs = new URLSearchParams()
  if (params.status) qs.append('status', params.status)
  if (params.severity) qs.append('severity', params.severity)
  if (params.ruleCode) qs.append('ruleCode', params.ruleCode)
  if (params.instanceId) qs.append('instanceId', params.instanceId)
  if (params.q) qs.append('q', params.q)
  if (params.from) qs.append('from', params.from)
  if (params.to) qs.append('to', params.to)
  if (params.page !== undefined) qs.append('page', String(params.page))
  if (params.size !== undefined) qs.append('size', String(params.size))
  if (params.sort) qs.append('sort', params.sort)

  const res = await fetch(`${BASE}//problems?${qs.toString()}`, {
    headers: { Authorization: `Bearer ${getToken()}` },
  })
  if (!res.ok) {
    const txt = await res.text()
    throw new Error(`list failed: ${res.status} ${txt}`)
  }
  return res.json()
}

export async function stats(): Promise<ProblemStatsResponse> {
  const res = await fetch(`${BASE}/problems/stats`, {
    headers: { Authorization: `Bearer ${getToken()}` },
  })
  if (!res.ok) throw new Error('stats failed')
  return res.json()
}

export async function rules(): Promise<RuleView[]> {
  const res = await fetch(`${BASE}/rules`, {
    headers: { Authorization: `Bearer ${getToken()}` },
  })
  if (!res.ok) throw new Error('rules failed')
  return res.json()
}

export async function detail(id: string): Promise<ProblemDetailResponse> {
  const res = await fetch(`${BASE}//problems/${id}`, {
    headers: { Authorization: `Bearer ${getToken()}` },
  })
  if (!res.ok) {
    if (res.status === 404) throw new Error('not found')
    throw new Error('detail failed')
  }
  return res.json()
}

export async function changeStatus(id: string, body: StatusChangeRequest): Promise<ProblemDetailResponse> {
  const res = await fetch(`${BASE}/problems/${id}/status`, {
    method: 'PATCH',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${getToken()}`,
      'If-Match': body.ifMatch || '',
    },
    body: JSON.stringify(body),
  })
  if (!res.ok) {
    const txt = await res.text()
    throw new Error(`status change failed: ${res.status} ${txt}`)
  }
  return res.json()
}
