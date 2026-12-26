import { describe, expect, it } from 'vitest'
import { ApiError, fieldMessage, sentence } from './problem.ts'

describe('messages of wrong fields (T-15)', () => {
  it.each([
    ['must be at least 1', 'Must be at least 1.'],
    [
      'The tolerance must be at most 1,000 % of the baseline.',
      'The tolerance must be at most 1,000 % of the baseline.',
    ],
    ['is required', 'Is required.'],
  ])('shows %j as a sentence', (message, expected) => {
    expect(sentence(message)).toBe(expected)
  })

  it('finds the message of one input', () => {
    const error = new ApiError(400, { errors: [{ field: 'host', message: 'must not be empty' }] }, 'Bad Request')
    expect(fieldMessage(error, 'host')).toBe('Must not be empty.')
    expect(fieldMessage(error, 'name')).toBeUndefined()
    expect(fieldMessage(new ApiError(500, undefined, 'Failed'), 'host')).toBeUndefined()
    expect(fieldMessage(null, 'host')).toBeUndefined()
  })
})
