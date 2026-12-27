#!/usr/bin/env node
// End-to-end smoke test: builds, installs on the `catrace` emulator, pairs against the
// mock Catrace server, forwards an SMS notification, executes replies and checks screen state.
// Usage: node scripts/e2e.mjs [--skip-build] [--kill-emulator]

import { spawn, spawnSync } from 'node:child_process'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const ROOT = path.resolve(__dirname, '..')
const IS_WIN = process.platform === 'win32'
const JAVA_HOME = process.env.JAVA_HOME || 'D:/tools/jdk-17'
const ANDROID_HOME = process.env.ANDROID_HOME || 'D:/tools/android-sdk'
const ADB = path.join(ANDROID_HOME, 'platform-tools', IS_WIN ? 'adb.exe' : 'adb')
const EMULATOR = path.join(ANDROID_HOME, 'emulator', IS_WIN ? 'emulator.exe' : 'emulator')
const AVD = process.env.AVD || 'catrace'
const PORT = Number(process.env.MOCK_PORT || 26527)
const TOKEN = process.env.MOCK_TOKEN || 'mock-token'
const NAME = 'Mock Catrace'
const APP_ID = 'com.catrace.mobile'
const LISTENER_COMPONENT = `${APP_ID}/${APP_ID}.notify.CatraceNotificationListener`
const APK = path.join(ROOT, 'app', 'build', 'outputs', 'apk', 'debug', 'app-debug.apk')
const ARTIFACTS = path.join(ROOT, 'artifacts')
const SHOTS = path.join(ARTIFACTS, 'screenshots')
fs.mkdirSync(SHOTS, { recursive: true })

const SKIP_BUILD = process.argv.includes('--skip-build')
const KILL_EMULATOR = process.argv.includes('--kill-emulator')
const results = []
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const info = (msg) => console.log(`      ${msg}`)
const pass = (name, detail = '') => {
  results.push({ name, ok: true, detail })
  console.log(`PASS  ${name}${detail ? ` — ${detail}` : ''}`)
}
const fail = (name, detail = '') => {
  results.push({ name, ok: false, detail })
  console.log(`FAIL  ${name}${detail ? ` — ${detail}` : ''}`)
}

function adb(args, options = {}) {
  return spawnSync(ADB, args, { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024, ...options })
}
function shell(command) {
  return adb(['shell', command])
}
function shellOut(command) {
  const res = shell(command)
  return `${res.stdout || ''}${res.stderr || ''}`.trim()
}
function mustShell(command) {
  const res = shell(command)
  if (res.status !== 0) throw new Error(`adb shell failed: ${command}\n${res.stdout}\n${res.stderr}`)
}
function screenshot(name) {
  const res = spawnSync(ADB, ['exec-out', 'screencap', '-p'], { maxBuffer: 64 * 1024 * 1024 })
  if (res.status !== 0 || !res.stdout || res.stdout.length === 0) {
    info(`screenshot failed: ${name}`)
    return false
  }
  const file = path.join(SHOTS, name)
  fs.writeFileSync(file, res.stdout)
  info(`screenshot → artifacts/screenshots/${name}`)
  return true
}

function buildApk() {
  if (SKIP_BUILD && fs.existsSync(APK)) {
    info(`using existing APK: ${APK}`)
    return
  }
  info('building debug APK...')
  const gradlew = path.join(ROOT, IS_WIN ? 'gradlew.bat' : 'gradlew')
  const res = IS_WIN
    ? spawnSync('cmd.exe', ['/c', gradlew, 'assembleDebug', '--console=plain'], {
        cwd: ROOT,
        stdio: 'inherit',
        env: { ...process.env, JAVA_HOME, ANDROID_HOME },
      })
    : spawnSync(gradlew, ['assembleDebug', '--console=plain'], {
        cwd: ROOT,
        stdio: 'inherit',
        env: { ...process.env, JAVA_HOME, ANDROID_HOME },
      })
  if (res.status !== 0) throw new Error('gradle assembleDebug failed')
}

let mock = null
async function startMock() {
  mock = spawn(
    process.execPath,
    [
      path.join(ROOT, 'tools', 'mock-catrace-server.mjs'),
      '--port',
      String(PORT),
      '--token',
      TOKEN,
      '--name',
      NAME,
      '--host',
      '0.0.0.0',
    ],
    { stdio: ['ignore', 'pipe', 'pipe'] },
  )
  mock.stdout.on('data', (chunk) => process.stdout.write(`[mock] ${chunk}`))
  mock.stderr.on('data', (chunk) => process.stderr.write(`[mock!] ${chunk}`))
  for (let i = 0; i < 50; i++) {
    try {
      const res = await fetch(`http://127.0.0.1:${PORT}/control/state`)
      if (res.ok) return
    } catch {
      // keep waiting
    }
    await sleep(200)
  }
  throw new Error('mock server failed to start')
}

function stopMock() {
  if (mock && !mock.killed) {
    mock.kill()
    mock = null
  }
}

async function getEvents() {
  const res = await fetch(`http://127.0.0.1:${PORT}/control/events`)
  const body = await res.json()
  return body.events || []
}
async function sendCommand(command) {
  const res = await fetch(`http://127.0.0.1:${PORT}/control/commands`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify(command),
  })
  return res.json()
}
async function waitFor(predicate, timeoutMs = 30_000) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const events = await getEvents().catch(() => null)
    if (events) {
      for (let i = 0; i < events.length; i++) {
        if (predicate(events[i], i, events)) return events[i]
      }
    }
    await sleep(400)
  }
  return null
}

function listDevices() {
  const out = adb(['devices']).stdout || ''
  return out
    .split(/\r?\n/)
    .slice(1)
    .filter((line) => line.trim().length > 0)
    .map((line) => line.trim().split(/\s+/))
}

async function ensureEmulator() {
  let devices = listDevices()
  if (!devices.some(([, state]) => state === 'device')) {
    if (!devices.some(([id]) => id.startsWith('emulator-'))) {
      info(`starting emulator AVD "${AVD}" headless...`)
      const logFd = fs.openSync(path.join(ARTIFACTS, 'emulator.log'), 'w')
      const child = spawn(
        EMULATOR,
        [
          '-avd',
          AVD,
          '-no-window',
          '-no-audio',
          '-no-boot-anim',
          '-gpu',
          'swiftshader_indirect',
          '-no-snapshot',
          '-netdelay',
          'none',
          '-netspeed',
          'full',
        ],
        {
          detached: true,
          stdio: ['ignore', logFd, logFd],
          env: { ...process.env, ANDROID_HOME, ANDROID_SDK_ROOT: ANDROID_HOME },
        },
      )
      child.unref()
    }
    for (let i = 0; i < 120; i++) {
      devices = listDevices()
      if (devices.some(([, state]) => state === 'device')) break
      await sleep(1000)
    }
  }
  for (let i = 0; i < 180; i++) {
    const state = devices.find(([, s]) => s === 'device')
    if (state) {
      const boot = shellOut('getprop sys.boot_completed')
      if (boot.includes('1')) return
    }
    await sleep(1000)
  }
  throw new Error('emulator did not finish booting')
}

async function waitForDeviceNetwork() {
  for (let i = 0; i < 30; i++) {
    const res = adb([
      'shell',
      `printf 'GET /control/state HTTP/1.0\\r\\nHost: 10.0.2.2\\r\\n\\r\\n' | toybox nc -w 2 10.0.2.2 ${PORT}`,
    ])
    if ((res.stdout || '').includes('"ok":true')) return true
    await sleep(1000)
  }
  return false
}

async function main() {
  buildApk()
  await startMock()
  await ensureEmulator()
  adb(['wait-for-device'])
  await sleep(2000)
  info('emulator ready')

  // Fresh install state. Dismiss any leftover system dialogs (e.g. SMS premium-code confirmations).
  mustShell('input keyevent KEYCODE_WAKEUP')
  mustShell('wm dismiss-keyguard')
  for (let i = 0; i < 4; i++) shell('input keyevent KEYCODE_BACK')
  await sleep(500)
  mustShell('input keyevent KEYCODE_HOME')
  await sleep(500)
  const install = adb(['install', '-r', APK])
  if (install.status !== 0) throw new Error(`adb install failed: ${install.stdout}\n${install.stderr}`)
  mustShell(`pm clear ${APP_ID}`)
  mustShell(`pm grant ${APP_ID} android.permission.POST_NOTIFICATIONS`)
  mustShell(`pm grant ${APP_ID} android.permission.SEND_SMS`)

  // 1. Unpaired pair screen (cold start can take a few seconds on the emulator).
  mustShell(`am start -n ${APP_ID}/.MainActivity`)
  await sleep(8000)
  screenshot('01-pair.png')

  // Listener is granted after the cold start has finished; granting before first launch
  // right after `pm clear` is silently dropped on some emulator images.
  mustShell(`cmd notification allow_listener ${LISTENER_COMPONENT}`)
  await sleep(1500)
  const listeners = shellOut('settings get secure enabled_notification_listeners')
  if (listeners.includes(APP_ID)) pass('setup: notification listener granted')
  else info(`listener grant not reflected in settings yet: ${listeners}`)

  // Emulator NAT may need a moment after boot before 10.0.2.2 reaches the host.
  let host = `http://10.0.2.2:${PORT}`
  if (!(await waitForDeviceNetwork())) {
    info('10.0.2.2 unreachable from emulator; falling back to adb reverse on 127.0.0.1')
    adb(['reverse', `tcp:${PORT}`, `tcp:${PORT}`])
    host = `http://127.0.0.1:${PORT}`
  }

  // 2. Pair via deep link (launch mode singleTask -> onNewIntent).
  const pairUrl = encodeURIComponent(host)
  const link = `catrace://pair?url=${pairUrl}&token=${encodeURIComponent(TOKEN)}&name=${encodeURIComponent(NAME)}`
  mustShell(`am start -a android.intent.action.VIEW -d '${link}' ${APP_ID}`)
  const initialPresence = await waitFor((event) => event.type === 'presence', 25_000)
  if (initialPresence) pass('pairing: service connects and reports initial screen state', `screenOn=${initialPresence.screenOn}`)
  else fail('pairing: service connects and reports initial screen state', 'no presence event received')
  await sleep(1500)
  screenshot('02-home-connected.png')

  // 3. Incoming SMS -> notification listener -> Catrace.
  const smsIn = adb(['emu', 'sms', 'send', '5551234', '今晚回家吃饭吗'])
  if (smsIn.status !== 0) throw new Error(`emu sms send failed: ${smsIn.stdout}\n${smsIn.stderr}`)
  const notification = await waitFor(
    (event) =>
      event.type === 'notification' &&
      (String(event.title || '').includes('5551234') || String(event.body || '').includes('回家吃饭')),
    30_000,
  )
  if (notification) {
    pass(
      'notification forwarded',
      `${notification.appName} / ${notification.title} / ${notification.body} / canReply=${notification.canReply}`,
    )
    // Let the heads-up notification collapse so the screenshot shows the app.
    await sleep(4500)
    screenshot('03-notification-forwarded.png')
  } else {
    fail('notification forwarded', 'no matching notification event received')
  }

  // 4. Reply via notification RemoteInput.
  if (notification && notification.canReply && notification.replyKey) {
    await sendCommand({
      id: 'cmd-remote',
      kind: 'reply',
      channel: 'notification',
      replyKey: notification.replyKey,
      to: '5551234',
      text: '好的，马上到',
    })
    const result = await waitFor(
      (event) => event.type === 'reply-result' && event.commandId === 'cmd-remote',
      25_000,
    )
    if (result && result.ok) pass('reply via notification RemoteInput')
    else fail('reply via notification RemoteInput', JSON.stringify(result))
  } else {
    fail('reply via notification RemoteInput', 'notification was not replyable / missing replyKey')
  }

  // 5. Reply via SmsManager.
  await sendCommand({
    id: 'cmd-sms',
    kind: 'reply',
    channel: 'sms',
    to: '5551234',
    text: '好的，马上到',
  })
  const smsResult = await waitFor(
    (event) => event.type === 'reply-result' && event.commandId === 'cmd-sms',
    30_000,
  )
  if (smsResult && smsResult.ok) pass('reply via SmsManager')
  else fail('reply via SmsManager', JSON.stringify(smsResult))
  const sentStore = shellOut('content query --uri content://sms/sent --projection address,body')
  if (sentStore.includes('好的，马上到')) pass('sent SMS recorded in system SMS store')
  else info(`sent store check (informational): ${sentStore.slice(0, 240).replace(/\s+/g, ' ')}`)

  // 6. Screen off / on transitions.
  mustShell('input keyevent KEYCODE_SLEEP')
  const screenOff = await waitFor((event) => event.type === 'presence' && event.screenOn === false, 20_000)
  if (screenOff) pass('screen off reported')
  else fail('screen off reported', 'no presence(screenOn=false) event')
  const eventsBeforeWake = await getEvents()
  const offIndex = eventsBeforeWake.findIndex((event) => event.type === 'presence' && event.screenOn === false)
  mustShell('input keyevent KEYCODE_WAKEUP')
  mustShell('wm dismiss-keyguard')
  const screenOn = await waitFor(
    (event, index) => event.type === 'presence' && event.screenOn === true && index > offIndex,
    20_000,
  )
  if (screenOn) pass('screen on reported')
  else fail('screen on reported', 'no new presence(screenOn=true) event after wake')
  await sleep(1200)
  screenshot('04-home-final.png')

  const allEvents = await getEvents()
  fs.writeFileSync(path.join(ARTIFACTS, 'e2e-events.json'), JSON.stringify(allEvents, null, 2))
  info(`saved ${allEvents.length} events → artifacts/e2e-events.json`)
}

try {
  await main()
} catch (error) {
  fail('e2e run', String(error?.stack || error))
} finally {
  stopMock()
}

const failed = results.filter((result) => !result.ok)
console.log(`\n${results.length - failed.length}/${results.length} checks passed`)
if (failed.length > 0) process.exit(1)
if (KILL_EMULATOR) {
  adb(['emu', 'kill'])
}
