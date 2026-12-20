import React, { useState, useEffect } from 'react'
import { detail, changeStatus } from '../api'
import { ProblemDetailResponse, StatusChangeRequest, ProblemStatus } from '../types'
import { useAuth } from '../auth'
import { Container } from '../styles'

export function DetailPage({ problemId }: { problemId: string }) {
  const { isAdmin, isViewer } = useAuth()
  const [problem, setProblem] = useState<ProblemDetailResponse | null>(null)
  const [status, setStatus] = useState<'RESOLVED' | 'DISMISSED' | '' | null>(null)
  const [note, setNote] = useState<string>('')
  const [error, setError] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)

  useEffect(() => {
    fetchDetail()
  }, [problemId])

  const fetchDetail = async () => {
    try {
      const p = await detail(problemId)
      setProblem(p)
    } catch (e: any) {
      setError(e.message || 'Failed to load problem detail')
    }
  }

  const handleChange = async () => {
    if (!status || !problemId || !isAdmin) return
    setSaving(true)
    try {
      const response = await changeStatus(problemId, {
        status,
        note: note.trim() || null,
        ifMatch: String(problem?.version ?? 0),
      })
      setProblem(response)
      // reset form
      setStatus(null)
      setNote('')
    } catch (e: any) {
      setError(e.message || 'Status change failed')
    } finally {
      setSaving(false)
    }
  }

  if (!problem) {
    return (
      <div className="clay-card clay-raised p-8">
        <p className="text-clay-ink-muted">Loading problem detail…</p>
      </div>
    )
  }

  return (
    <div className="min-h-screen bg-clay-canvas p-8">
      <Container maxWidth="prose">
        <div className="grid md:grid-cols-1 gap-6">
          <div>
            <h2 className="text-2xl font-bold text-clay-ink mb-3">Problem Detail</h2>

            {/* Header: title, severity, status pills */}
            <div className="clay-inset p-4 mb-4">
              <h3 className="text-lg font-medium text-clay-ink">{problem.title}</h3>
              <div className="clay-pill {problem.severity === 'CRITICAL' ? 'text-critical bg-critical' : problem.severity === 'HIGH' ? 'text-high bg-high' : problem.severity === 'MEDIUM' ? 'text-medium bg-medium' : 'text-low bg-low'} mr-2">
                {problem.severity}
              </div>
              <div className="clay-pill {problem.status === 'OPEN' ? 'text-clay-ink' : problem.status === 'RESOLVED' ? 'text-clay-ink' : 'text-clay-ink-muted'} ml-2">
                {problem.status}
              </div>
            </div>

            {/* Evidence JSON */}
            <details className="clay-inset p-4 mb-4">
              <summary className="text-clay-ink-muted text-sm">Evidence (JSON)</summary>
              <pre className="mt-2 text-xs overflow-x-auto clark">{JSON.stringify(problem.evidence, null, 2)}</pre>
            </details>

            {/* Instance enrichment */}
            <div className="clay-inset p-4 mb-4">
              <h4 className="text-sm font-medium text-clay-ink mb-2">Instance</h4>
              {problem.instanceLookupDegraded ? (
                <p className="text-clay-ink-muted">
                  <strong>Degraded:</strong> instance lookup failed (timeout/5xx/open circuit).
                  {" "}
                  <a href={`/internal/v1/instances/{problem.instanceId}`} className="underline underline-offset-2">
                    View raw instance data
                  </a>
                </p>
              ) : problem.instance ? (
                <div>
                  <p><strong>Instance ID:</strong> {problem.instance.instanceId}</p>
                  <p><strong>Hostname:</strong> {problem.instance.hostname}</p>
                  <p><strong>Region:</strong> {problem.instance.region}</p>
                  <p><strong>OS:</strong> {problem.instance.os}</p>
                  <p><strong>Tags:</strong> {Object.entries(problem.instance.tags)
                    .map(([k, v]) => `${k}: ${v}`)
                    .join(', ')}</p>
                  <p><strong>Registered at:</strong> {problem.instance.registeredAt}</p>
                  <p><strong>Last seen at:</strong> {problem.instance.lastSeenAt}</p>
                </div>
              ) : (
                <p className="text-clay-ink-muted">
                  No instance data (problem not registered with ingestion service).
                </p>
              )}
            </div>

            {/* Transitions timeline */}
            <div className="clay-inset p-4 mb-4">
              <h4 className="text-sm font-medium text-clay-ink mb-3">Audit Trail</h4>
              {problem.transitions.length === 0 ? (
                <p className="text-clay-ink-muted">No transitions yet.</p>
              ) : (
                <div className="clay-raised p-4">
                  {problem.transitions.map((t, i) => (
                    <div
                      key={t.id}
                      className="clay-inset p-3 border-y border-clay-border border-t-0 border-b-0 mb-3"
                    >
                      <div className="flex justify-between align-items-start mb-1">
                        <span className="text-clay-ink-small text-clay-ink-muted">#{t.id}</span>
                        <span className="text-clay-ink-small text-clay-ink-muted">{t.createdAt}</span>
                      </div>
                      <p className="text-clay-ink-small text-clay-ink-muted">
                        {t.actorUsername || t.actorId ? `by ${t.actorUsername || t.actorId}` : 'system'}
                      </p>
                      <p className="text-clay-ink-small text-clay-ink-muted mt-1">
                        {t.note || '—'}
                      </p>
                      <p className="text-clay-ink-small text-clay-ink-muted mt-1">
                        {t.fromStatus} → {t.toStatus}
                      </p>
                    </div>
                  ))}
                </div>
              )}
            </div>

            {/* ADMIN controls */}
            {isAdmin && problem.status === 'OPEN' && (
              <div className="clay-inset p-4 mb-4">
                <h4 className="text-sm font-medium text-clay-ink mb-3">Status Change</h4>
                <div className="grid grid-cols-2 gap-3 mb-3">
                  <select
                    className="clay-input py-1 px-2"
                    onChange={e => setStatus(e.target.value as 'RESOLVED' | 'DISMISSED')}
                  >
                    <option value="">Select target status</option>
                    <option value="RESOLVED">RESOLVED</option>
                    <option value="DISMISSED">DISMISSED</option>
                  </select>
                  <select
                    className="clay-input py-1 px-2"
                    onChange={e => setNote(e.target.value)}
                  >
                    <option value="">Note (optional)</option>
                    <option value="Fixed the issue">Fixed the issue</option>
                    <option value="Patched sshd config">Patched sshd config</option>
                    <option value="User requested dismissal">User requested dismissal</option>
                  </select>
                </div>
                <button
                  className="clay-button w-full py-2 font-medium text-clay-ink"
                  onClick={handleChange}
                  disabled={saving}
                >
                  {saving ? 'Saving…' : 'Apply Transition'}
                </button>
                {error && <p className="text-red-600 text-sm mt-2">{error}</p>}
              </div>
            )}

            {/* Read-only for VIEWER */}
            {!isAdmin && (
              <div className="clay-inset p-4">
                <p className="text-clay-ink-muted">
                  This problem is currently <strong>{problem.status}</strong>. Status changes
                  require ADMIN role.
                </p>
              </div>
            )}

            {/* Metadata */}
            <div className="clay-inset p-4 mt-4 text-clay-ink-small text-clay-ink-muted">
              <p>Created: {problem.createdAt}</p>
              <p>Updated: {problem.updatedAt}</p>
              <p>Version: {problem.version}</p>
              {problem.closedAt && (
                <p>Closed: {problem.closedAt} by {problem.closedByUsername || problem.closedById}</p>
              )}
            </div>
          </div>

          {/* Right panel: instance card + details */}
          <div className="clay-card clay-raised p-6">
            <h3 className="text-semibold text-clay-ink mb-4">Enriched Instance</h3>
            {problem.instanceLookupDegraded ? (
              <p className="text-clay-ink-muted">
                <strong>Degraded:</strong> The instance lookup to the ingestion service timed out,
                errored, or the circuit breaker was open. The problem detail is still valid; the
                dashboard renders a subtle "instance details unavailable" note.
              </p>
            ) : problem.instance ? (
              <div>
                <p><strong>Instance ID:</strong> {problem.instance.instanceId}</p>
                <p><strong>Hostname:</strong> {problem.instance.hostname}</p>
                <p><strong>Region:</strong> {problem.instance.region}</p>
                <p><strong>OS:</strong> {problem.instance.os}</p>
                <p><strong>Tags:</strong> {Object.entries(problem.instance.tags)
                  .map(([k, v]) => `${k}: ${v}`)
                  .join(', ')}</p>
                <p><strong>Registered at:</strong> {problem.instance.registeredAt}</p>
                <p><strong>Last seen at:</strong> {problem.instance.lastSeenAt}</p>
              </div>
            ) : (
              <p className="text-clay-ink-muted">
                No instance data available.
              </p>
            )}
          </div>
        </div>
      </Container>
    </div>
  )
}
