import React, { useState } from 'react'
import { login } from '../api'
import { setToken, clearToken, useAuth } from '../auth'
import { LoginRequest } from '../types'

export function LoginPage() {
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string | null>(null)
  const { login: doLogin, isAuthenticated } = useAuth()

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault()
    setError(null)
    try {
      const response = await login({ username, password })
      doLogin(response.token)
    } catch (e: any) {
      setError(e.message || 'Login failed')
    }
  }

  if (isAuthenticated) {
    return null // hand over to AppShell
  }

  return (
    <div className="min-h-screen bg-clay-canvas p-8">
      <div className="max-w-md mx-auto w-full clay-card clay-raised p-8">
        <h2 className="text-2xl font-bold text-clay-ink mb-4">Sign in</h2>
        {error && <p className="text-red-600 mb-4">{error}</p>}
        <form onSubmit={handleSubmit} className="space-y-4">
          <div>
            <label className="block text-sm font-medium text-clay-ink mb-1">Username</label>
            <input
              className="clay-input w-full py-2 px-3 text-clay-ink"
              type="text"
              required
              value={username}
              onChange={e => setUsername(e.target.value)}
              minLength="1"
              maxLength="64"
            />
          </div>
          <div>
            <label className="block text-sm font-medium text-clay-ink mb-1">Password</label>
            <input
              className="clay-input w-full py-2 px-3 text-clay-ink"
              type="password"
              required
              value={password}
              onChange={e => setPassword(e.target.value)}
              minLength="1"
              maxLength="72"
            />
          </div>
          <button
            type="submit"
            className="clay-button w-full py-2 font-medium text-clay-ink"
          >
            Sign in
          </button>
        </form>
      </div>
    </div>
  )
}
