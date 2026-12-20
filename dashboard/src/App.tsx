import React from 'react'
import { Container } from './styles'
import { LoginPage } from './pages/LoginPage'
import { AppShell } from './pages/AppShell'
import { DetailPage } from './pages/DetailPage'
import { useLocation, useNavigate } from 'react-router-dom'

function App() {
  const navigate = useNavigate()
  const location = useLocation()
  const { isAuthenticated } = useAuth()

  // Simple routing based on hash
  const hash = location.hash || '#login'

  if (!isAuthenticated) {
    return <LoginPage />
  }

  // Route rendering
  const path = hash.replace('#', '') || 'problems'

  switch (path) {
    case 'problems':
      return <AppShell />
    case 'detail':
      const id = location.state?.id || ''
      return <DetailPage problemId={id} />
    case 'login':
      return <LoginPage />
    default:
      return <LoginPage />
  }
}

export default App
