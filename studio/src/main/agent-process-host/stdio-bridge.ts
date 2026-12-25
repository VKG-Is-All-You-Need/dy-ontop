import { readFileSync } from 'node:fs'
import { runProcess } from './orca-source/src/packages/process-host/src/run-process'
import { parseCodex } from './orca-source/src/cli/bot-orchestration-eval/bot-orchestration-eval-agent-stream'

/** The desktop supplies a discovered executable, its working directory and a task-scoped environment. */
async function main(): Promise<void> {
  const { command, input, outputFormat, codex, timeoutMs, maxOutputBytes } = JSON.parse(readFileSync(0, 'utf8'))
  const useCodexJsonl = outputFormat ? outputFormat === 'codex-jsonl' : Boolean(codex)
  const [program, ...args] = command as string[]
  const result = await runProcess({
    program,
    args,
    cwd: process.cwd(),
    env: process.env,
    input,
    timeoutMs,
    maxOutputBytes,
    killOnOutputLimit: true,
    detached: process.platform !== 'win32',
    terminationBarrier: true
  })
  if (result.timedOut) return write({ error: 'timeout' })
  if (result.outputTruncated) return write({ error: 'output' })
  if (result.code !== 0) return write({ error: 'provider', exitCode: result.code })
  write({ reply: useCodexJsonl ? parseCodex(result.stdout).reply : result.stdout })
}

function write(result: object): void {
  process.stdout.write(JSON.stringify(result))
}

// Provider stderr can include user paths and private content. Studio gets status and reply only.
void main().catch(() => write({ error: 'launch' }))
