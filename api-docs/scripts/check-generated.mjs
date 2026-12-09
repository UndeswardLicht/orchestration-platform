// Fails when generated files differ from the commit: changed, deleted or new (npm run check, pipeline).
//   node scripts/check-generated.mjs <path>...
// Paths are relative to the current folder, as git takes them.

import { execFileSync } from 'node:child_process'

const paths = process.argv.slice(2)
const changes = execFileSync('git', ['status', '--porcelain', '--', ...paths], { encoding: 'utf8' }).trim()
if (changes) {
  console.error(`Generated files are out of date. Run npm run reference and commit them:\n${changes}`)
  process.exit(1)
}
console.log(`Generated files are up to date: ${paths.join(', ')}`)
