export interface LoginRequest {
  username: string
  password: string
}

export interface LoginResponse {
  token: string
  tokenType: 'Bearer'
  expiresAt: string
  username: string
  role: UserRole
}

export interface MeResponse {
  id: string
  username: string
  role: UserRole
}

export interface ProblemSummary {
  id: string
  instanceId: string
  ruleCode: string
  ruleTitle: string
  severity: string
  status: string
  title: string
  occurrenceCount: number
  firstSeenAt: string
  lastSeenAt: string
  closedAt: string | null
  version: number
}

export interface ProblemPage {
  items: ProblemSummary[]
  page: number
  size: number
  totalElements: number
  totalPages: number
}

export interface ProblemStatsResponse {
  total: number
  byStatus: { OPEN: number; RESOLVED: number; DISMISSED: number }
  bySeverity: SeverityStats[]
}

export interface SeverityStats {
  severity: string
  open: number
  resolved: number
  dismissed: number
  total: number
}

export interface RuleView {
  code: string
  title: string
  description: string
  remediation: string
  defaultSeverity: string
  enabled: boolean
}

export interface ProblemDetailResponse {
  id: string
  instanceId: string
  ruleCode: string
  ruleTitle: string
  severity: string
  status: string
  dedupeKey: string
  title: string
  description: string
  remediation: string
  evidence: Record<string, unknown>
  occurrenceCount: number
  firstSeenAt: string
  lastSeenAt: string
  closedAt: string | null
  closedById: string | null
  closedByUsername: string | null
  resolutionNote: string | null
  version: number
  createdAt: string
  updatedAt: string
  instanceLookupDegraded: boolean
  instance: InstanceView | null
  transitions: TransitionView[]
}

export interface InstanceView {
  instanceId: string
  hostname: string
  region: string
  os: string
  tags: Record<string, string>
  registeredAt: string
  lastSeenAt: string
}

export interface TransitionView {
  id: number
  fromStatus: string
  toStatus: string
  actorId: string | null
  actorUsername: string | null
  note: string | null
  createdAt: string
}

export interface StatusChangeRequest {
  status: 'RESOLVED' | 'DISMISSED'
  note?: string | null
}
