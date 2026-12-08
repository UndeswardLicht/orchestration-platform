import { MantineProvider } from '@mantine/core'
import { Notifications } from '@mantine/notifications'
import { QueryClientProvider } from '@tanstack/react-query'
import { useState, type ReactNode } from 'react'
import { createQueryClient } from './api/globalErrors.ts'
import { cssVariablesResolver, theme } from './theme.ts'

export function AppProviders({ children }: { children: ReactNode }) {
  // Global error handling of every API call (logging, toasts) lives in the QueryClient's caches
  const [queryClient] = useState(createQueryClient)

  return (
    <QueryClientProvider client={queryClient}>
      <MantineProvider theme={theme} cssVariablesResolver={cssVariablesResolver} defaultColorScheme="auto">
        <Notifications />
        {children}
      </MantineProvider>
    </QueryClientProvider>
  )
}
