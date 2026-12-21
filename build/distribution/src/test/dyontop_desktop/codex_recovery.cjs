#!/usr/bin/env node
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')

const args = process.argv.slice(2)
const home = process.env.CODEX_HOME
const state = fs.readFileSync(path.join(home, 'fixture-state'), 'utf8')
if (args[0] === 'exec' && args[1] === '--help') {
  console.log('  -s, --sandbox <MODE>\n      --skip-git-repo-check\n      --ignore-user-config\n      --ephemeral\n      --json')
} else if (args.slice(-2).join(' ') === 'login status') {
  assert(args.includes('model_provider="openai"'))
  console.error(state === 'signed-out' ? 'Not logged in' : 'Logged in using ChatGPT')
  process.exitCode = state === 'signed-out' ? 1 : 0
} else {
  fs.appendFileSync(path.join(home, 'exec-count'), 'exec\n')
  assert(args.includes('browser_use.default_origin_policy={access="deny",uploads="deny",downloads="deny",full_cdp_access="deny"}'))
  assert(args.includes('--ignore-user-config') && args.includes('--json'))
  assert(!process.env.OPENAI_BASE_URL && !process.env.HTTPS_PROXY)
  assert(fs.readFileSync(0, 'utf8').includes('Consult the records'))
  if (state === 'provider-error') {
    console.error('Synthetic private diagnostic')
    process.exitCode = 42
  } else {
    console.log(JSON.stringify({ type: 'item.completed', item: { type: 'reasoning', text: 'A fixture tool result' } }))
    console.log(JSON.stringify({ type: 'item.completed', item: { type: 'agent_message',
      text: JSON.stringify({ schemaVersion: 1, intent: 'UNKNOWN' }) } }))
    console.log(JSON.stringify({ type: 'turn.completed' }))
  }
}
