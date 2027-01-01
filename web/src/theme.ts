import {
  ActionIcon,
  Alert,
  Badge,
  Burger,
  Button,
  CloseButton,
  createTheme,
  Input,
  NavLink,
  Notification,
  NumberInput,
  Pagination,
  PasswordInput,
  type CSSVariablesResolver,
} from '@mantine/core'
import classes from './styles/theme.module.css'
import touch from './styles/touch.module.css'

/** Alert colours whose Mantine title is too pale on the light background (about 3.6:1, NFR-08). */
const PALE_ALERT_TITLES = new Set(['orange', 'cyan', 'green', 'yellow'])

export const theme = createTheme({
  primaryColor: 'indigo',
  defaultRadius: 'md',
  // Text contrast >= 4.5:1 (NFR-08): white on indigo.7 is 5:1 in both themes. Links in the dark theme use
  // indigo.4 (Mantine's anchor colour), 5.2:1 on the dark background
  primaryShade: { light: 7, dark: 7 },
  components: {
    // Touch targets of at least 44 × 44 px on touch and narrow screens (styles/touch.module.css)
    Button: Button.extend({ classNames: { root: touch.button } }),
    ActionIcon: ActionIcon.extend({ classNames: { root: touch.actionIcon } }),
    CloseButton: CloseButton.extend({ classNames: { root: touch.closeButton } }),
    Burger: Burger.extend({ classNames: { root: touch.burger } }),
    Input: Input.extend({ classNames: { wrapper: touch.inputWrapper } }),
    PasswordInput: PasswordInput.extend({ classNames: { visibilityToggle: touch.passwordToggle } }),
    NavLink: NavLink.extend({ classNames: { root: touch.navLink } }),
    Pagination: Pagination.extend({ classNames: { root: touch.pagination } }),
    NumberInput: NumberInput.extend({ classNames: { controls: touch.numberControls } }),
    // DEF-10: in a table cell squeezed by a long neighbour (a target URL), a badge shrank until its label
    // was cut ("CANCE…", "v"). A badge is never narrower than its text; the other cells wrap instead.
    Badge: Badge.extend({
      styles: { root: { minWidth: 'max-content' } },
      // A pale (light) or dot badge shows the theme's text colour: dark on the light theme's pale tint,
      // light on the dark theme's deep tint. Mantine's own light-badge text is too faint in both
      vars: (_theme, props) => ({
        root:
          props.variant === 'light' || props.variant === 'dot' ? { '--badge-color': 'var(--mantine-color-text)' } : {},
      }),
    }),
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
 * Colours Mantine sets below WCAG AA (NFR-08):
 * - `dimmed` text: gray.6 on white is 3.3:1; gray.7 is about 7.5:1, and dark.1 on dark.7 about 7:1;
 * - `error` (form errors, destructive outline buttons, error texts): red.6 on white is 3.3:1 and red.8 on
 *   dark.7 is 3.4:1; red.9 on white is 5.5:1 and red.4 on dark.7 is 6.7:1.
 *
 * `--ltp-chart-shading` marks the seconds a chart's results leave out: a light tint in each theme (DEF-15).
 */
export const cssVariablesResolver: CSSVariablesResolver = (t) => ({
  variables: {},
  light: {
    '--mantine-color-dimmed': t.colors.gray[7],
    '--mantine-color-error': t.colors.red[9],
    '--ltp-chart-shading': t.colors.gray[3],
  },
  dark: {
    '--mantine-color-dimmed': t.colors.dark[1],
    '--mantine-color-error': t.colors.red[4],
    '--ltp-chart-shading': t.colors.dark[4],
  },
})
