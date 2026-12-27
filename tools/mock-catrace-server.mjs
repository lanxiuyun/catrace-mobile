#!/usr/bin/env node
// Minimal Catrace Desktop Mobile Bridge mock for development and emulator E2E tests.
// Protocol is documented in docs/protocol.md.

import http from 'node:http'
import { URL } from 'node:url'

function parseArgs(argv) {
  const out = {}
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]
    if (arg.startsWith('--')) {
      const key = arg.slice(2)
      const next = argv[i + 1]
      if (next === undefined || next.startsWith('--')) {
        out[key] = true
      } else {
        out[key] = next
        i++
      }
    }
  }
  return out
}

const args = parseArgs(process.argv.slice(2))
const PORT = Number(args.port ?? process.env.MOCK_PORT ?? 26527)
const HOST = args.host ?? process.env.MOCK_HOST ?? '0.0.0.0'
const TOKEN = args.token ?? process.env.MOCK_TOKEN ?? 'mock-token'
const NAME = args.name ?? process.env.MOCK_NAME ?? 'Mock Catrace'
const QUIET = args.quiet === true || args.quiet === 'true'

const state = {
  events: [],
  queue: [],
  waiters: [],
  seq: 0,
}

function log(...parts) {
  if (!QUIET) console.log(`[mock-catrace] ${new Date().toISOString()}`, ...parts)
}

function json(res, status, value) {
  const body = JSON.stringify(value)
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
  })
  res.end(body)
}

function readJson(req) {
  return new Promise((resolve, reject) => {
    let size = 0
    const chunks = []
    req.on('data', (chunk) => {
      size += chunk.length
      if (size > 128 * 1024) {
        reject(new Error('body too large'))
        req.destroy()
        return
      }
      chunks.push(chunk)
    })
    req.on('end', () => {
      if (chunks.length === 0) return resolve({})
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')))
      } catch {
        reject(new Error('invalid json'))
      }
    })
    req.on('error', reject)
  })
}

function authorized(req) {
  const header = req.headers.authorization || ''
  const value = header.startsWith('Bearer ') ? header.slice(7).trim() : header.trim()
  return value === TOKEN
}

function enqueueCommand(input) {
  const id = input.id || `cmd-${++state.seq}`
  const command = { ...input, id }
  const waiterIndex = state.waiters.findIndex(
    (waiter) => !command.deviceId || !waiter.deviceId || waiter.deviceId === command.deviceId,
  )
  if (waiterIndex >= 0) {
    const waiter = state.waiters.splice(waiterIndex, 1)[0]
    clearTimeout(waiter.timer)
    json(waiter.res, 200, { commands: [stripDevice(command)] })
    log(`delivered command ${id} to waiting device ${waiter.deviceId || '(any)'}`)
  } else {
    state.queue.push(command)
    log(`queued command ${id}`)
  }
  return id
}

function stripDevice(command) {
  const { deviceId: _deviceId, ...rest } = command
  return rest
}

function takeCommandFor(deviceId) {
  const index = state.queue.findIndex((cmd) => !cmd.deviceId || cmd.deviceId === deviceId)
  if (index < 0) return null
  const [command] = state.queue.splice(index, 1)
  return stripDevice(command)
}

function deliverToWaiter(command) {
  const index = state.waiters.findIndex(
    (waiter) => !command.deviceId || !waiter.deviceId || waiter.deviceId === command.deviceId,
  )
  if (index < 0) return false
  const waiter = state.waiters.splice(index, 1)[0]
  clearTimeout(waiter.timer)
  json(waiter.res, 200, { commands: [stripDevice(command)] })
  log(`delivered command ${command.id} to waiting device ${waiter.deviceId || '(any)'}`)
  return true
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`)
  const path = url.pathname
  const method = req.method || 'GET'

  try {
    // ---- control plane (no auth; local testing only) ----
    if (path === '/control/events' && method === 'GET') {
      return json(res, 200, { events: state.events })
    }
    if (path === '/control/commands' && method === 'POST') {
      const body = await readJson(req)
      const input = body.command && typeof body.command === 'object' ? body.command : body
      const id = enqueueCommand(input)
      return json(res, 200, { ok: true, id })
    }
    if (path === '/control/reset' && method === 'POST') {
      state.events = []
      state.queue = []
      for (const waiter of state.waiters.splice(0)) {
        clearTimeout(waiter.timer)
        json(waiter.res, 200, { commands: [] })
      }
      return json(res, 200, { ok: true })
    }
    if (path === '/control/state' && method === 'GET') {
      return json(res, 200, {
        ok: true,
        name: NAME,
        token: TOKEN,
        eventCount: state.events.length,
        queuedCommands: state.queue.length,
        waitingDevices: state.waiters.map((w) => w.deviceId),
      })
    }

    // ---- event bridge API ----
    if (path === '/v1/ping' && method === 'GET') {
      if (!authorized(req)) return json(res, 401, { ok: false, error: 'unauthorized' })
      return json(res, 200, { ok: true, service: 'catrace-mobile-bridge', version: 1, name: NAME })
    }

    if (path === '/v1/mobile/events' && method === 'POST') {
      if (!authorized(req)) return json(res, 401, { ok: false, error: 'unauthorized' })
      const body = await readJson(req)
      if (!body || typeof body !== 'object' || typeof body.type !== 'string' || typeof body.deviceId !== 'string') {
        return json(res, 400, { ok: false, error: 'invalid event' })
      }
      const stored = { ...body, receivedAt: Date.now() }
      state.events.push(stored)
      if (state.events.length > 1000) state.events.splice(0, state.events.length - 1000)
      const summary =
        body.type === 'presence'
          ? `screenOn=${body.screenOn}`
          : body.type === 'notification'
            ? `${body.appName || body.packageName} / ${body.title}`
            : body.type === 'reply-result'
              ? `command=${body.commandId} ok=${body.ok}`
              : ''
      log(`event #${state.events.length} type=${body.type} ${summary}`)
      return json(res, 200, { ok: true })
    }

    if (path === '/v1/mobile/commands' && method === 'GET') {
      if (!authorized(req)) return json(res, 401, { ok: false, error: 'unauthorized' })
      const deviceId = url.searchParams.get('deviceId') || ''
      const wait = Math.min(25, Math.max(0, Number(url.searchParams.get('wait') || 0) || 0))
      const command = takeCommandFor(deviceId)
      if (command) {
        log(`delivered queued command ${command.id} to device ${deviceId || '(any)'}`)
        return json(res, 200, { commands: [command] })
      }
      if (wait <= 0) return json(res, 200, { commands: [] })
      const waiter = {
        deviceId,
        res,
        timer: setTimeout(() => {
          const index = state.waiters.indexOf(waiter)
          if (index >= 0) state.waiters.splice(index, 1)
          if (!res.writableEnded) json(res, 200, { commands: [] })
        }, wait * 1000),
      }
      state.waiters.push(waiter)
      req.on('close', () => {
        const index = state.waiters.indexOf(waiter)
        if (index >= 0) state.waiters.splice(index, 1)
        clearTimeout(waiter.timer)
      })
      return
    }

    json(res, 404, { ok: false, error: 'not found' })
  } catch (error) {
    if (!res.writableEnded) json(res, 400, { ok: false, error: String(error.message || error) })
  }
})

server.listen(PORT, HOST, () => {
  log(`listening on http://${HOST}:${PORT} token=${TOKEN} name=${NAME}`)
  log(`pairing uri: catrace://pair?url=http%3A%2F%2F<host-ip>%3A${PORT}&token=${encodeURIComponent(TOKEN)}&name=${encodeURIComponent(NAME)}`)
})

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => {
    server.close(() => process.exit(0))
    setTimeout(() => process.exit(0), 500)
  })
}
