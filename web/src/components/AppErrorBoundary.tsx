import { Component, type ErrorInfo, type ReactNode } from 'react'
import { logger } from '../logging/logger.ts'
import classes from './AppErrorBoundary.module.css'

interface State {
  failed: boolean
}

/**
 * The last line of defence around the whole app (providers and router). Errors inside a page are
 * caught by the router's `RouteErrorPage`, so this shows only when the app shell itself fails. Its
 * page uses no Mantine component, because the failing part may be Mantine's provider.
 */
export class AppErrorBoundary extends Component<{ children: ReactNode }, State> {
  state: State = { failed: false }

  static getDerivedStateFromError(): State {
    return { failed: true }
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    logger.error('The app failed to render', { error, componentStack: info.componentStack })
  }

  render() {
    if (!this.state.failed) return this.props.children
    return (
      <main className={classes.page} role="alert">
        <h1>LTP could not start</h1>
        <p>The app ran into an error. Reload the page; if it happens again, report what you did.</p>
        <button type="button" className={classes.button} onClick={() => window.location.reload()}>
          Reload the page
        </button>
      </main>
    )
  }
}
