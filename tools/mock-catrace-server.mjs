#!/usr/bin/env node
// Minimal Catrace Desktop Mobile Bridge mock for development and emulator E2E tests.
// Protocol is documented in docs/protocol.md.

import dgram from 'node:dgram'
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
const PAIR_CODE = String(args.code ?? process.env.MOCK_PAIR_CODE ?? '123456')
const DISCOVERY_PORT = Number(args.discoveryPort ?? process.env.MOCK_DISCOVERY_PORT ?? 26528)
const AUTO_APPROVE = args.autoApprove === true || args.autoApprove === 'true'

const DESKTOP_ID = args.desktopId ?? process.env.MOCK_DESKTOP_ID ?? 'mock-desktop-1'

const state = {
  events: [],
  queue: [],
  waiters: [],
  seq: 0,
  pairRequests: [],
  invites: [],
  syncRecords: new Map(),
  syncRequests: 0,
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
    if (path === '/control/pair-requests' && method === 'GET') {
      return json(res, 200, { requests: state.pairRequests })
    }
    if (path === '/control/pair-respond' && method === 'POST') {
      const body = await readJson(req)
      const request = state.pairRequests.find((item) => item.id === body.requestId)
      if (!request) return json(res, 404, { ok: false, error: 'not found' })
      request.state = body.approve === false ? 'rejected' : 'approved'
      return json(res, 200, { ok: true, request })
    }
    if (path === '/control/invites' && method === 'POST') {
      const body = await readJson(req)
      const deviceId = String(body.deviceId || '')
      const invite = { id: body.id || `inv-${++state.seq}`, deviceId }
      state.invites.push(invite)
      return json(res, 200, { ok: true, invite })
    }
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
      state.pairRequests = []
      state.invites = []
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
        syncRequests: state.syncRequests,
        syncedDevices: [...state.syncRecords.keys()],
      })
    }

    // ---- event bridge API ----
    if (path === '/v1/pair/request' && method === 'POST') {
      const body = await readJson(req)
      const deviceId = typeof body.deviceId === 'string' ? body.deviceId.trim() : ''
      if (!deviceId) return json(res, 400, { ok: false, error: 'missing deviceId' })
      const requestId = `req-${++state.seq}`
      const request = { id: requestId, deviceId, deviceName: String(body.deviceName || 'Android'), state: AUTO_APPROVE ? 'approved' : 'pending' }
      state.pairRequests.push(request)
      log(`pair request ${requestId} from ${request.deviceName} (${deviceId})`)
      return json(res, 200, { ok: true, requestId, desktopName: NAME })
    }

    if (path.startsWith('/v1/pair/request/') && method === 'GET') {
      const id = decodeURIComponent(path.slice('/v1/pair/request/'.length))
      const request = state.pairRequests.find((item) => item.id === id)
      if (!request) return json(res, 404, { ok: false, error: 'not found' })
      if (request.state === 'approved') {
        return json(res, 200, { ok: true, state: 'approved', token: TOKEN, desktopName: NAME, deviceId: DESKTOP_ID, port: PORT })
      }
      return json(res, 200, { ok: true, state: request.state })
    }

    if (path === '/v1/pair/invite' && method === 'GET') {
      const deviceId = url.searchParams.get('deviceId') || ''
      if (!deviceId) return json(res, 400, { ok: false, error: 'missing deviceId' })
      const invite = state.invites.find((item) => item.deviceId === deviceId)
      return json(res, 200, { ok: true, invite: invite ? { id: invite.id, desktopName: NAME } : null })
    }

    if (path === '/v1/pair/invite/confirm' && method === 'POST') {
      const body = await readJson(req)
      const index = state.invites.findIndex((item) => item.id === body.inviteId && item.deviceId === body.deviceId)
      if (index < 0) return json(res, 401, { ok: false, error: '配对请求已过期' })
      state.invites.splice(index, 1)
      return json(res, 200, { ok: true, token: TOKEN, desktopName: NAME, deviceId: DESKTOP_ID, port: PORT })
    }

    if (path === '/v1/pair/invite/reject' && method === 'POST') {
      const body = await readJson(req)
      state.invites = state.invites.filter((item) => !(item.id === body.inviteId && item.deviceId === body.deviceId))
      return json(res, 200, { ok: true })
    }

    if (path === '/v1/ping' && method === 'GET') {
      if (!authorized(req)) return json(res, 401, { ok: false, error: 'unauthorized' })
      return json(res, 200, { ok: true, service: 'catrace-mobile-bridge', version: 1, name: NAME, deviceId: DESKTOP_ID })
    }

    if (path === '/v1/activity/sync' && method === 'POST') {
      if (!authorized(req)) return json(res, 401, { ok: false, error: 'unauthorized' })
      const body = await readJson(req)
      if (!body || typeof body !== 'object' || !Array.isArray(body.records)) {
        return json(res, 400, { ok: false, error: 'invalid sync payload' })
      }
      state.syncRequests += 1
      for (const device of body.records) {
        if (!device || typeof device.deviceId !== 'string' || !device.deviceId.trim()) continue
        if (device.deviceId === DESKTOP_ID) continue
        state.syncRecords.set(device.deviceId, device.days || {})
      }
      state.syncRecords.set(DESKTOP_ID, state.syncRecords.get(DESKTOP_ID) || {})
      const records = [...state.syncRecords.entries()].map(([deviceId, days]) => ({ deviceId, days }))
      log(`activity sync from ${body.deviceId || '(unknown)'} -> ${records.length} device records`)
      return json(res, 200, { ok: true, deviceId: DESKTOP_ID, records })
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

const discovery = dgram.createSocket('udp4')
discovery.on('message', (msg, rinfo) => {
  const text = msg.toString('utf8')
  if (!text.includes('catrace-mobile-discover')) return
  const payload = Buffer.from(
    JSON.stringify({ service: 'catrace-mobile-bridge', version: 1, name: NAME, port: PORT, pairing: true }),
  )
  discovery.send(payload, rinfo.port, rinfo.address)
  log(`discovery reply to ${rinfo.address}:${rinfo.port}`)
})
discovery.on('error', (error) => {
  console.error(`[mock-catrace] discovery error: ${error.message}`)
})
discovery.bind(DISCOVERY_PORT, HOST, () => {
  log(`discovery listening on udp://${HOST}:${DISCOVERY_PORT} pairCode=${PAIR_CODE}`)
})

server.listen(PORT, HOST, () => {
  log(`listening on http://${HOST}:${PORT} token=${TOKEN} name=${NAME}`)
  log(`pairing uri: catrace://pair?url=http%3A%2F%2F<host-ip>%3A${PORT}&token=${encodeURIComponent(TOKEN)}&name=${encodeURIComponent(NAME)}`)
})

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => {
    try { discovery.close() } catch {}
    server.close(() => process.exit(0))
    setTimeout(() => process.exit(0), 500)
  })
}
