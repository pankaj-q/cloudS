import type { MeResponse } from './api'

export function useAuth() {
  const token = typeof window !== 'undefined' ? sessionStorage.getItem('token') : null
  const username = token ? token.split('.')[1] && JSON.parse(atob(token.split('.')[1])).sub || null : null
  const role = token ? token.split('.')[1] && JSON.parse(atob(token.split('.')[1])).role || null : null

  const login = (token: string) => {
    setToken(token)
  }

  const logout = () => {
    clearToken()
  }

  const isAuthenticated = !!token
  const isAdmin = role === 'ADMIN'
  const isViewer = role === 'VIEWER'
  const isAgent = role === 'AGENT'

  return {
    token,
    username,
    role,
    isAuthenticated,
    isAdmin,
    isViewer,
    isAgent,
    login,
    logout,
  } as const
}

export function checkPermission(allowedRoles: string[]) {
  return useAuth().then(auth => allowedRoles.includes(auth.role!))
}
