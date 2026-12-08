import { Alert, Badge, createTheme, Notification, type CSSVariablesResolver } from '@mantine/core'
import classes from './styles/theme.module.css'

/** Alert colours whose Mantine title is too pale on the light background (about 3.6:1, NFR-08). */
const PALE_ALERT_TITLES = new Set(['orange', 'cyan'])

export const theme = createTheme({
  primaryColor: 'indigo',
  defaultRadius: 'md',
  // Keep text contrast >= 4.5:1 (NFR-08): use shade 7+ for primary text on light backgrounds
  primaryShade: { light: 7, dark: 4 },
  components: {
    // DEF-10: in a table cell squeezed by a long neighbour (a target URL), a badge shrank until its label
    // was cut ("CANCE…", "v"). A badge is never narrower than its text; the other cells wrap instead.
    Badge: Badge.extend({ styles: { root: { minWidth: 'max-content' } } }),
    Alert: Alert.extend({
      classNames: (_theme, props) => ({
        title: props.color && PALE_ALERT_TITLES.has(props.color) ? classes.darkTitle : undefined,
      }),
    }),
    // The toasts of the global error handler (api/globalErrors.ts); Mantine's close button has no name
    Notification: Notification.extend({
      defaultProps: { closeButtonProps: { 'aria-label': 'Close message' } },
      classNames: { description: classes.toastText, closeButton: classes.toastClose },
    }),
  },
})

/**
 * Mantine's default `dimmed` text (gray.6 on white) is only 3.3:1, below WCAG AA (NFR-08).
 * gray.7 on white is about 7.5:1; dark.1 on dark.7 is about 7:1.
 */
export const cssVariablesResolver: CSSVariablesResolver = (t) => ({
  variables: {},
  light: { '--mantine-color-dimmed': t.colors.gray[7] },
  dark: { '--mantine-color-dimmed': t.colors.dark[1] },
})
