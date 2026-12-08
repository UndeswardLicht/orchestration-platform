import { afterEach, describe, expect, it, vi } from 'vitest'
import { installGlobalErrorLogging, logger, setMinimumLevel } from './logger.ts'

afterEach(() => {
  setMinimumLevel('debug')
  vi.restoreAllMocks()
})

describe('logger', () => {
  it('writes to the console method of its level, with prefix and context', () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {})
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})

    logger.error('API call failed', { status: 500, correlationId: 'abc' })
    logger.warn('Slow answer')

    expect(error).toHaveBeenCalledWith('[ltp]', 'API call failed', { status: 500, correlationId: 'abc' })
    expect(warn).toHaveBeenCalledWith('[ltp]', 'Slow answer')
  })

  it('drops entries below the minimum level', () => {
    const debug = vi.spyOn(console, 'debug').mockImplementation(() => {})
    const info = vi.spyOn(console, 'info').mockImplementation(() => {})
    setMinimumLevel('info')

    logger.debug('details')
    logger.info('started')

    expect(debug).not.toHaveBeenCalled()
    expect(info).toHaveBeenCalledWith('[ltp]', 'started')
  })

  it('logs uncaught errors and unhandled rejections until uninstalled', () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {})
    const uninstall = installGlobalErrorLogging(window)
    const boom = new Error('boom')

    window.dispatchEvent(new ErrorEvent('error', { message: 'boom', filename: 'app.js', lineno: 7, error: boom }))
    const rejection = new Event('unhandledrejection') as PromiseRejectionEvent
    Object.defineProperty(rejection, 'reason', { value: 'offline' })
    window.dispatchEvent(rejection)
    uninstall()
    window.dispatchEvent(new ErrorEvent('error', { message: 'after' }))

    expect(error).toHaveBeenCalledTimes(2)
    expect(error).toHaveBeenNthCalledWith(1, '[ltp]', 'Uncaught error', {
      message: 'boom',
      file: 'app.js',
      line: 7,
      error: boom,
    })
    expect(error).toHaveBeenNthCalledWith(2, '[ltp]', 'Unhandled promise rejection', { reason: 'offline' })
  })
})
