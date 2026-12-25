import { createBrowserRouter, Navigate, type RouteObject } from 'react-router'
import { RequireAuth } from './auth/RequireAuth.tsx'
import { RouteErrorPage } from './components/RouteErrorPage.tsx'
import { AppLayout } from './layout/AppLayout.tsx'
import { AuditPage } from './pages/AuditPage.tsx'
import { ComparePage } from './pages/ComparePage.tsx'
import { LaunchRunPage } from './pages/LaunchRunPage.tsx'
import { LiveOverviewPage } from './pages/LiveOverviewPage.tsx'
import { LoginPage } from './pages/LoginPage.tsx'
import { NewScenarioPage } from './pages/NewScenarioPage.tsx'
import { NotFoundPage } from './pages/NotFoundPage.tsx'
import { RunPage } from './pages/RunPage.tsx'
import { RunsPage } from './pages/RunsPage.tsx'
import { ScenarioPage } from './pages/ScenarioPage.tsx'
import { ScenariosPage } from './pages/ScenariosPage.tsx'
import { SettingsPage } from './pages/SettingsPage.tsx'
import { TargetsPage } from './pages/TargetsPage.tsx'
import { TokensPage } from './pages/TokensPage.tsx'
import { WorkersPage } from './pages/WorkersPage.tsx'

export const routes: RouteObject[] = [
  { path: '/login', element: <LoginPage />, errorElement: <RouteErrorPage /> },
  {
    path: '/',
    // Every page except the login needs a signed-in user (US-23)
    element: (
      <RequireAuth>
        <AppLayout />
      </RequireAuth>
    ),
    // An error in the layout itself replaces the whole screen
    errorElement: <RouteErrorPage />,
    children: [
      {
        // An error in a page replaces only the page: the navigation stays usable
        errorElement: <RouteErrorPage />,
        children: [
          { index: true, element: <Navigate to="/scenarios" replace /> },
          { path: 'scenarios', element: <ScenariosPage /> },
          { path: 'scenarios/new', element: <NewScenarioPage /> },
          { path: 'scenarios/:id', element: <ScenarioPage /> },
          { path: 'runs', element: <RunsPage /> },
          { path: 'runs/new', element: <LaunchRunPage /> },
          { path: 'runs/compare', element: <ComparePage /> },
          { path: 'runs/:id', element: <RunPage /> },
          { path: 'live', element: <LiveOverviewPage /> },
          { path: 'targets', element: <TargetsPage /> },
          { path: 'workers', element: <WorkersPage /> },
          { path: 'settings', element: <SettingsPage /> },
          { path: 'tokens', element: <TokensPage /> },
          { path: 'audit', element: <AuditPage /> },
          { path: '*', element: <NotFoundPage /> },
        ],
      },
    ],
  },
]

export const router = createBrowserRouter(routes)
