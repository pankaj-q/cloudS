import React from 'react'
import ReactDOM from 'react-dom/client'
import { HashRouter as Router, Route, Routes } from 'react-router-dom'
import App from './App'
import './index.css'
import 'react-router-dom/vanilla/css'

ReactDOM.createRoot(document.getElementById('root')).render(
  <React.StrictMode>
    <Router>
      <Routes>
        <Route path="/" element={<App />} />
        <Route path="/login" element={<LoginPage />} />
        <Route path="/problems" element={<AppShell />} />
        <Route path="/problems/:id" element={<DetailPage />} />
      </Routes>
    </Router>
  </React.StrictMode>
)
