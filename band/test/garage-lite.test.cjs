const assert = require('node:assert/strict')
const { existsSync, readFileSync } = require('node:fs')
const path = require('node:path')
const { test } = require('node:test')
const vm = require('node:vm')

const compiled = readFileSync(path.join(__dirname, '../build-lite/pages/garage/index.js'), 'utf8')
  .trim().replace(/^export default /, '')

function startLite(options = {}) {
  const sent = []
  const stored = new Map(Object.entries(options.stored || {}))
  const pulses = []
  const connection = {
    send(message) {
      sent.push(message)
      if (options.send) options.send(message)
    },
    getReadyState({ success }) {
      if (options.alreadyOpen !== false) success({ status: 1 })
    }
  }
  const storage = {
    get({ key, success, fail }) {
      if (stored.has(key)) success(stored.get(key))
      else if (fail) fail()
      else success('')
    },
    set({ key, value, complete }) {
      stored.set(key, value)
      if (complete) complete()
    }
  }
  const deviceInfo = options.deviceInfo || { screenWidth: 336, screenHeight: 480 }
  const native = {
    '@app-module/system.interconnect': { instance: () => connection },
    '@app-module/system.storage': storage,
    '@app-module/system.device': { getInfo: ({ success }) => success(deviceInfo) },
    '@app-module/system.vibrator': { vibrate: ({ mode }) => pulses.push(mode) },
    ...options.native
  }

  let clock = 0
  let timerId = 0
  const timers = new Map()
  const evaluate = value => typeof value === 'function' ? value() : value
  const runtime = {
    aiot: {
      __ce__(tag, { __opts__: opts }, children) {
        return { id: opts.id, text: evaluate(opts.value), classes: evaluate(opts.classList) || [], children }
      },
      __ci__({ __opts__: opts }, build) {
        return evaluate(opts.shown) ? build() : []
      },
      __cf__({ __opts__: opts }, build) {
        const items = evaluate(opts.exp)
        return Array.from(items.__list__ || items).flatMap((item, index) => build(index, item))
      }
    },
    $translateStyle$: value => value,
    ...(options.now === undefined ? {} : {
      Date: class extends Date {
        constructor(...args) { super(...(args.length ? args : [options.now + clock])) }
        static now() { return options.now + clock }
      }
    }),
    $app_require$(name) {
      if (!(name in native)) throw new Error('Unknown native module ' + name)
      return native[name]
    },
    setTimeout(callback, delay) {
      timers.set(++timerId, { callback, due: clock + delay })
      return timerId
    },
    clearTimeout(id) { timers.delete(id) }
  }
  function advance(ms) {
    const end = clock + ms
    while (timers.size) {
      const [id, timer] = [...timers].sort((left, right) => left[1].due - right[1].due)[0]
      if (timer.due > end) break
      timers.delete(id)
      clock = timer.due
      timer.callback()
    }
    clock = end
  }

  const exports = {}
  vm.runInNewContext('(' + compiled + ')', runtime)(runtime, runtime, runtime, exports, null)
  const component = {}
  exports.entry(component)
  const page = Object.assign(component.default, component.default.data)
  for (const [key, fn] of Object.entries(component.default.computed || {})) {
    Object.defineProperty(page, key, { get: fn, enumerable: true, configurable: true })
  }
  page.onInit()
  page.onShow()
  page.onReady()
  if (options.beforeSession) options.beforeSession(page)
  advance(100)

  function receive(reply) {
    connection.onmessage({ data: JSON.stringify(reply) })
  }
  function hello(overrides = {}) {
    receive({ v: 1, id: sent[0].data.id, type: 'hello-reply', phoneApp: '0.2.10',
      protocol: 1, features: ['confirm', 'cancel', 'refresh', 'theme_v1', 'band_display', 'control_icons'], ...overrides })
  }
  function reply(overrides = {}) {
    receive({ v: 1, id: sent.at(-1).data.id, type: 'reply', mode: 'live', status: 'ready',
      mapped: ['climate'], available: ['climate'], controlDirections: { climate: 'open' }, ...overrides })
  }
  return { page, sent, stored, pulses, advance, receive, hello, reply }
}

function walk(nodes) {
  return nodes.flat(Infinity).flatMap(node => [node, ...walk(node.children || [])])
}

test('Lite renders the 9 Pro main screen immediately after homeLayoutReady without phone connection', () => {
  const { page } = startLite({ alreadyOpen: false, deviceInfo: {
    screenWidth: 336, screenHeight: 480, screenShape: 'rect'
  } })
  const render = () => walk([page.template(page)])
  assert.equal(page.homeLayoutReady, true)
  assert.ok(render().some(node => node.text === '待连接'))
  assert.ok(render().some(node => node.text === '连接手机后显示已映射车控'))
  page.openSettings()
  assert.ok(render().every(node => node.id !== 'settingsScroll' && node.text !== '设置'))
  assert.equal(page.settingsOpen, false)
})

test('Lite can render its first frame before reading the layout and caches', () => {
  const reads = []
  const link = startLite({
    native: {
      '@app-module/system.device': { getInfo({ success }) {
        reads.push('display')
        success({ screenWidth: 336, screenHeight: 480 })
      } },
      '@app-module/system.storage': { get({ key, fail }) {
        reads.push(key)
        fail()
      } }
    },
    beforeSession(page) {
      assert.deepEqual(reads, [])
      assert.ok(walk([page.template(page)]).some(node => node.text === '正在载入车况…'))
    }
  })
  assert.equal(link.page.layoutProfile, 'rect')
  assert.ok(reads.includes('display'))
  assert.ok(reads.includes('vehicle-snapshot'))
  assert.ok(reads.includes('car-image-cache'))
})

test('Lite waits for vehicle data and accepts a zero reading after retry', () => {
  const link = startLite({ deviceInfo: { screenWidth: 212, screenHeight: 520, screenShape: 'pill-shaped' } })
  assert.equal(link.page.homePhase, 'loading')
  link.hello()
  assert.equal(link.page.homePhase, 'loading')
  link.reply({ vehicle: { motion: '状态未知' } })
  assert.equal(link.page.homePhase, 'unavailable')
  link.page.retryVehicle()
  assert.equal(link.page.homePhase, 'loading')
  assert.equal(link.sent.at(-1).data.type, 'refresh')
  link.reply({ vehicle: { electricPercent: 0 } })
  assert.equal(link.page.homePhase, 'ready')
})

test('Lite waits for the phone layout before showing cached data', () => {
  const link = startLite({ stored: {
    'vehicle-snapshot': JSON.stringify({ totalKm: 320, updatedAt: 1795482900000 }),
    'rect-two-page': JSON.stringify({ twoPage: false, revision: 2, pending: false })
  } })
  link.advance(700)
  assert.equal(link.page.homePhase, 'loading')
  link.hello({ bandDisplay: { twoPage: true, revision: 3 } })
  assert.equal(link.page.homePhase, 'ready')
  assert.equal(link.page.useTwoPageShell, true)
})

test('Lite opens the phone layout when device and storage callbacks stall', () => {
  const link = startLite({ native: {
    '@app-module/system.device': { getInfo() {} },
    '@app-module/system.storage': { get() {}, set() {} }
  } })
  link.hello({ bandDisplay: { twoPage: true, revision: 3 } })
  link.reply({ vehicle: { totalKm: 320 } })
  assert.equal(link.page.homePhase, 'loading')
  link.advance(350)
  assert.equal(link.page.layoutResolved, true)
  assert.equal(link.page.layoutProfile, 'rect')
  assert.equal(link.page.homePhase, 'loading')
  link.advance(3200)
  assert.equal(link.page.homePhase, 'ready')
  assert.equal(link.page.useTwoPageShell, true)
})

test('Lite syncs and persists screen-off exit duration and switch', () => {
  let exits = 0
  const link = startLite({ now: 1700000000000 })
  link.page.$app = { exit() { exits += 1 } }
  assert.equal(link.page.autoExitSeconds, 10)
  link.hello({ autoExitSeconds: 25 })
  link.reply()
  assert.equal(link.page.autoExitEnabled, true)
  assert.equal(link.stored.get('auto-exit'), '25')
  link.page.onHide()
  link.advance(24999)
  assert.equal(exits, 0)
  link.advance(1)
  assert.equal(exits, 1)

  const reopened = startLite({ now: 1700000100000, stored: { 'auto-exit': '25' } })
  reopened.page.$app = { exit() { exits += 1 } }
  assert.equal(reopened.page.autoExitSeconds, 25)
  reopened.hello()
  reopened.reply({ autoExitSeconds: 0 })
  assert.equal(reopened.page.autoExitEnabled, false)
  assert.equal(reopened.stored.get('auto-exit'), 'off')
  reopened.page.onHide()
  reopened.advance(60000)
  assert.equal(exits, 1)
})

test('Lite ignores phone themes and never requests theme assets', () => {
  const link = startLite()
  const token = '00000000-0000-0000-0000-000000000001'
  const theme = { themeId: 'classic', mode: 'fixed', variant: 'night', dayStartMinute: 360, nightStartMinute: 1080,
    followToken: token, online: { id: 'preview-asset', version: 1, title: 'Preview asset' } }
  link.hello({ features: ['refresh', 'theme_asset', 'theme_sync_status'], theme })
  assert.equal(link.sent.some(request => request.data.type === 'theme_asset'), false)
  assert.equal(link.sent.some(request => Array.isArray(request.data.themeSync)), false)
  assert.equal(link.page.hasThemeSurface, false)
  assert.equal(link.page.themeStage, '')
})

test('Lite keeps the rectangular and capsule band layouts', () => {
  const rect = startLite({ deviceInfo: { screenWidth: 336, screenHeight: 480 } })
  assert.equal(rect.page.layoutProfile, 'rect')
  assert.equal(rect.page.canChangeDisplay, false)
  assert.equal(rect.page.canSyncBandDisplay(), true)
  assert.equal(rect.page.canEditTheme, false)

  const capsule = startLite({ deviceInfo: { screenWidth: 212, screenHeight: 520, screenShape: 'pill-shaped' } })
  assert.equal(capsule.page.layoutProfile, 'capsule')
  assert.equal(capsule.page.canChangeDisplay, false)
  assert.equal(capsule.page.canSyncBandDisplay(), true)

  const square = startLite({ deviceInfo: { screenWidth: 390, screenHeight: 390, screenShape: 'rect' } })
  assert.equal(square.page.layoutProfile, 'rect')
})

test('Lite opens the round watch layout and exposes all four mapped controls', () => {
  for (const deviceInfo of [
    { screenWidth: 466, screenHeight: 466, screenShape: 'circle' },
    { screenWidth: 390, screenHeight: 390 }
  ]) {
    const mapped = ['lock', 'climate', 'find', 'trunk']
    const link = startLite({ deviceInfo })
    link.hello({ bandDisplay: { twoPage: true, revision: 3 } })
    link.reply({ mapped, available: mapped, controlDirections: { lock: 'unlock', climate: 'open' },
      vehicle: { totalKm: 320 } })
    assert.equal(link.page.layoutProfile, 'circle')
    assert.equal(link.page.homePhase, 'ready')
    assert.equal(link.page.useTwoPageShell, true)
    assert.equal(link.page.canSyncBandDisplay(), false)
    assert.match(link.page.watchHomeUi.car, /watch-car-circle/)
    assert.equal(link.page.displayRows.map(row => row.first.id + ',' + row.second.id).join('|'),
      'lock,climate|find,trunk')
    const render = () => walk([link.page.template(link.page)])
    const screen = render()
    assert.ok(screen.some(node => node.id === 'watchSwiper'))
    assert.equal(screen.filter(node => node.classes.includes('watch-cell')).map(node =>
      walk(node.children).find(child => child.classes.includes('watch-cell-label')).text).join('|'),
    '解锁|开空调|寻车|后备箱')

    link.page.setWatchPage(1)
    assert.equal(link.page.watchPage, 1)
    link.page.openSettings()
    assert.equal(link.page.settingsOpen, false)
    assert.ok(render().every(node => node.id !== 'settingsScroll' && node.text !== '设置'))
    link.page.setWatchPage(0)
    assert.equal(link.page.watchPage, 0)
  }
})

test('Lite round watches use the phone layout and restore it on reopen', () => {
  const deviceInfo = { screenWidth: 466, screenHeight: 466, screenShape: 'circle' }
  const link = startLite({ deviceInfo })
  const render = () => walk([link.page.template(link.page)])
  link.hello({ bandDisplay: { twoPage: false, revision: 1 } })
  link.reply({
    mapped: ['lock', 'climate', 'find', 'trunk'], available: ['lock', 'climate', 'find', 'trunk'],
    controlDirections: { lock: 'unlock', climate: 'open' },
    vehicle: { totalKm: 320, electricKm: 80, fuelKm: 240 }
  })

  assert.equal(link.stored.get('circle-two-page'), 'off')

  const screen = render()
  assert.ok(screen.some(node => node.id === 'circleSingleShell'))
  assert.ok(screen.every(node => node.id !== 'watchSwiper'))
  assert.ok(screen.some(node => node.classes.includes('lite-round-total') && node.text.includes('320')))
  assert.equal(screen.filter(node => node.classes.includes('lite-round-tile-label')).map(node => node.text).join('|'),
    '解锁|开空调|寻车|后备箱')

  const reopened = startLite({ deviceInfo, stored: Object.fromEntries(link.stored) })
  assert.equal(reopened.page.useTwoPageShell, false)
  assert.equal(reopened.page.showRoundSingle, true)
  reopened.hello({ bandDisplay: { twoPage: true, revision: 2 } })
  assert.equal(reopened.page.useTwoPageShell, true)
  assert.equal(reopened.stored.get('circle-two-page'), 'on')
})

test('Lite falls back to two pages when the round display preference cannot be read', () => {
  const link = startLite({
    deviceInfo: { screenWidth: 466, screenHeight: 466, screenShape: 'circle' },
    native: { '@app-module/system.storage': {
      get({ key, fail }) { if (key !== 'circle-two-page') fail() },
      set() {}
    } }
  })
  link.hello()
  link.reply({ vehicle: { totalKm: 320 } })
  assert.equal(link.page.homePhase, 'loading')
  link.advance(3200)
  assert.equal(link.page.homePhase, 'ready')
  assert.equal(link.page.useTwoPageShell, true)
})

test('lite stays on classic dark theme regardless of phone theme updates', () => {
  const link = startLite({ now: new Date(2026, 3, 1, 12, 0).getTime() })
  assert.equal(link.page.hasThemeSurface, false)
  assert.equal(link.page.themeStage, '')

  link.hello({ theme: { themeId: 'alpine', mode: 'fixed', variant: 'day', dayStartMinute: 360, nightStartMinute: 1080 } })
  assert.equal(link.page.themeArt, '')
  assert.equal(link.page.hasThemeSurface, false)
  assert.equal(link.page.themeDay, false)
  assert.equal(link.page.themeStage, '')
  assert.equal(link.page.themeIconPath, '/common/images/')

  link.reply({ theme: { themeId: 'alpine', mode: 'fixed', variant: 'night', dayStartMinute: 360, nightStartMinute: 1080 } })
  assert.equal(link.page.themeArt, '')
  assert.equal(link.page.hasThemeSurface, false)
  assert.equal(link.page.themeDay, false)
  assert.equal(link.page.themeStage, '')
  assert.equal(link.page.themeIconPath, '/common/images/')
})

test('lite disables local settings and syncs preferences from the phone', () => {
  const link = startLite({
    stored: {
      'rect-two-page': JSON.stringify({ twoPage: false, revision: 1, pending: true }),
      'control-haptics': 'on'
    }
  })
  assert.equal(link.page.displayPending, false)
  link.page.openSettings()
  link.page.openThemeEditor()
  assert.equal(link.page.settingsOpen, false)
  assert.equal(link.page.themeEditorOpen, false)
  assert.equal(link.page.onBackPress(), false)

  link.hello({ haptics: false, bandDisplay: { twoPage: true, revision: 2 } })
  assert.equal(link.page.hapticsEnabled, false)
  assert.equal(link.stored.get('control-haptics'), 'off')
  assert.equal(link.page.rectTwoPage, true)
  assert.equal(link.page.useTwoPageShell, true)

  // Status sent by lite never pushes local displayPending back to phone.
  const statusReq = link.sent.find(item => item.data.type === 'status')
  assert.equal(statusReq.data.bandDisplay, undefined)

  link.page.select('climate')
  assert.deepEqual(link.pulses, [])

  link.reply({ haptics: true, bandDisplay: { twoPage: false, revision: 0 } })
  assert.equal(link.page.hapticsEnabled, true)
  assert.equal(link.stored.get('control-haptics'), 'on')
  assert.equal(link.page.rectTwoPage, false)

  link.page.select('climate')
  assert.deepEqual(link.pulses, ['short'])

  const liteSource = readFileSync(path.join(__dirname, '../src/pages/garage/lite.ux'), 'utf8')
  assert.equal(/focusable=|enableswipe=|position:\s*absolute|letter-spacing:|transform:/.test(liteSource), false)
  assert.match(liteSource, /正在载入车况…/)
  const { package: appPackage } = require('../src/manifest.json')
  const { versionName } = require('../lite-version.json')
  assert.equal(existsSync(path.join(__dirname, `../dist/${appPackage}.lite.${versionName}.rpk`)), true)
})

test('wearable motion dots distinguish parked, driving, charging, warning and unknown states', () => {
  const link = startLite()
  for (const [motion, color] of [
    ['已驻车', '#53b9f5'], ['行驶中', '#55d8c8'], ['正在充电', '#c7a7ff'],
    ['已驻车 · 车窗未关', '#ffb16a'], ['状态未知', '#8999a6']
  ]) {
    link.page.showVehicle({ motion })
    assert.equal(link.page.motionDotColor, color)
  }
})
