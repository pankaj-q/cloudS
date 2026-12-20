import React from 'react'
import { useAuth } from '../auth'
import { listProblems, stats, rules } from '../api'
import { ProblemPage, ProblemStatsResponse, RuleView } from '../types'
import { Container } from '../styles'

export function AppShell() {
  const { isAdmin, isViewer, isAgent, logout } = useAuth()
  const [problems, setProblems] = React.useState<ProblemPage>({ items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 })
  const [statsData, setStatsData] = React.useState<ProblemStatsResponse>({ total: 0, byStatus: { OPEN: 0, RESOLVED: 0, DISMISSED: 0 }, bySeverity: [] })
  const [rulesData, setRulesData] = React.useState<RuleView[]>([])
  const [loading, setLoading] = React.useState(false)

  // initial data fetch
  React.useEffect(() => {
    fetchData()
  }, [])

  const fetchData = async () => {
    setLoading(true)
    try {
      const [s, r] = await Promise.all([stats(), rules()])
      setStatsData(s)
      setRulesData(r)
      const p = await listProblems({ status: 'OPEN', severity: 'HIGH', page: 0, size: 20, sort: 'lastSeenAt,desc' })
      setProblems(p)
    } catch (e) {
      console.error(e)
    } finally {
      setLoading(false)
    }
  }

  const handleLogout = () => {
    logout()
  }

  return (
    <html lang="en" suppressHydrationWarning>
      <body className="min-h-screen bg-clay-canvas text-clay-ink font-inter antialiased">
        <Container maxWidth="prose">
          <header className="clay-header border-y border-clay-border mb-6">
            <h1 className="text-2xl font-bold text-clay-ink">InstanceGuard</h1>
            <nav>
              <div className="clay-nav-pill {'border-clay-border text-clay-ink-muted'.split(' ').join(' ')}">VIEWER</div>
              {isAdmin && (
                <div className="clay-nav-pill text-clay-ink" onClick={() => window.location.hash = '#admin'}">ADMIN</div>
              )}
              {isAgent && (
                <div className="clay-nav-pill text-clay-ink-muted">AGENT</div>
              )}
              <button
                className="clay-button py-1 px-3 text-sm"
                onClick={handleLogout}
              >
                Sign out
              </button>
            </nav>
          </header>

          <main>
            <section className="clay-summary-card mb-6">
              <h2 className="text-xl font-medium text-clay-ink mb-3">Summary</h2>
              <div className="grid grid-cols-2 gap-3 md:grid-cols-4">
                <div>
                  <div className="clay-pill status-OPEN">{statsData.byStatus.OPEN} Open</div>
                </div>
                <div>
                  <div className="clay-pill status-RESOLVED">{statsData.byStatus.RESOLVED} Resolved</div>
                </div>
                <div>
                  <div className="clay-pill status-DISMISSED">{statsData.byStatus.DISMISSED} Dismissed</div>
                </div>
                <div>
                  <div className="clay-pill">{statsData.total} Total</div>
                </div>
              </div>
            </section>

            <section>
              <h2 className="text-xl font-medium text-clay-ink mb-3">Rule Catalogue</h2>
              <div className="clay-table">
                <thead>
                  <tr>
                    <th className="clay-inset py-2 text-xs text-clay-ink-muted">Code</th>
                    <th className="clay-inset py-2 text-xs text-clay-ink-muted">Title</th>
                    <th className="clay-inset py-2 text-xs text-clay-ink-muted">Severity</th>
                    <th className="clay-inset py-2 text-xs text-clay-ink-muted">Enabled</th>
                  </tr>
                </thead>
                <tbody>
                  {rulesData.map(rule => (
                    <tr key={rule.code} className="clay-inset border-b">
                      <td className="py-2 font-medium">{rule.code}</td>
                      <td className="py-2">{rule.title}</td>
                      <td className="py-2">
                        <span className={`clay-severity-badge ${rule.defaultSeverity === 'CRITICAL' ? 'text-critical bg-critical' : rule.defaultSeverity === 'HIGH' ? 'text-high bg-high' : rule.defaultSeverity === 'MEDIUM' ? 'text-medium bg-medium' : 'text-low bg-low'}`}>
                          {rule.defaultSeverity}
                        </span>
                      </td>
                      <td className="py-2">{rule.enabled ? 'Yes' : 'No'}</td>
                    </tr>
                  ))}
                </tbody>
              </div>
            </section>

            {isAdmin && (
              <section>
                <h2 className="text-xl font-medium text-clay-ink mb-3">Resolve/Dismiss Problem</h2>
                <p className="text-clay-ink-muted mb-3">
                  Select a problem ID from the list below and choose RESOLVED or DISMISSED.
                </p>
                <div className="clay-input mb-3">
                  <input
                    type="text"
                    placeholder="Problem ID (UUID)"
                    onChange={e => setSelectedId(e.target.value)}
                  />
                </div>
                <button className="clay-button w-full py-2 font-medium text-clay-ink mb-3">
                  Apply Transition
                </button>
                <p className="text-clay-ink-muted text-sm">
                  Note: Only OPEN → RESOLVED or OPEN → DISMISSED transitions are allowed.
                </p>
              </section>
            )}

            {!isAgent && (
              <section>
                <h2 className="text-xl font-medium text-clay-ink mb-3">Problem List</h2>
                <p className="text-clay-ink-muted text-sm mb-3">
                  Filter by status, severity, rule, or search query.
                </p>
                <div className="clay-inset p-4 mb-4">
                  <input
                    className="clay-input w-full py-2 placeholder-clay-ink-muted"
                    type="text"
                    placeholder="Search (title/description)..."
                    onChange={e => filterByQ(e.target.value)}
                  />
                  <select className="clay-input w-full py-2 px-3 mb-2">
                    <option>Status</option>
                    <option>Severity</option>
                    <option>Rule</option>
                  </select>
                  <button className="clay-button py-2 px-3 text-sm">Apply Filters</button>
                </div>

                {loading ? (
                  <div className="clay-table-loading">Loading...</div>
                ) : problems.items.length === 0 ? (
                  <div className="clay-empty-state">
                    <p>No problems found. Clear search or adjust filters.</p>
                  </div>
                ) : (
                  <div>
                    <table className="clay-table">
                      <thead>
                        <tr className="clay-inset border-b">
                          <th className="py-2 text-xs text-clay-ink-muted">ID</th>
                          <th className="py-2 text-xs text-clay-ink-muted">Instance</th>
                          <th className="py-2 text-xs text-clay-ink-muted">Rule</th>
                          <th className="py-2 text-xs text-clay-ink-muted">Severity</th>
                          <th className="py-2 text-xs text-clay-ink-muted">Status</th>
                          <th className="py-2 text-xs text-clay-ink-muted">Occurrences</th>
                          <th className="py-2 text-xs text-clay-ink-muted">Last Seen</th>
                        </tr>
                      </thead>
                      <tbody>
                        {problems.items.map(problem => (
                          <tr key={problem.id} className="clay-inset border-b hover:clay-pressed">
                            <td className="py-2 font-medium">
                              <a href={`/problems/${problem.id}`}>{problem.id.substring(0, 8)}...</a>
                            </td>
                            <td className="py-2">{problem.instanceId}</td>
                            <td className="py-2">
                              <span className={`clay-severity-badge ${problem.severity === 'CRITICAL' ? 'text-critical bg-critical' : problem.severity === 'HIGH' ? 'text-high bg-high' : problem.severity === 'MEDIUM' ? 'text-medium bg-medium' : 'text-low bg-low'}`}>
                                {problem.severity}
                              </span>
                            </td>
                            <td className="py-2">{problem.status}</td>
                            <td className="py-2">{problem.occurrenceCount}</td>
                            <td className="py-2">{problem.lastSeenAt}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>

                    <div className="mt-4 clay-inset p-4">
                      <div className="clay-table-loading">Fetching problems...</div>
                    </div>
                  </div>
                )}
              </section>
            )}

            <footer className="mt-8 pt-6 border-t border-clay-border text-clay-ink-muted text-sm">
              © {new Date().getFullYear()} InstanceGuard — mini Cloud Guard
            </footer>
          </main>
        </Container>
      </body>
    </html>
  )
}
