import { MantineProvider, Title } from '@mantine/core'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import '@mantine/core/styles.css'
import '@mantine/notifications/styles.css'
import { cssVariablesResolver, theme } from '../theme.ts'
import { ComponentSheet } from './ComponentSheet.tsx'

// `?scheme=dark` shows the dark theme; the app itself follows the system setting
const scheme = new URLSearchParams(window.location.search).get('scheme') === 'dark' ? 'dark' : 'light'

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <MantineProvider theme={theme} cssVariablesResolver={cssVariablesResolver} forceColorScheme={scheme}>
      <Title order={1} size="h2" p="md" ta="center">
        LTP component library
      </Title>
      <ComponentSheet />
    </MantineProvider>
  </StrictMode>,
)
