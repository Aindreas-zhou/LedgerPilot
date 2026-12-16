// Browser smoke tests are deliberately restricted to project-owned loopback endpoints.
const { chromium } = require('../.tools/browser/node_modules/playwright-core')
const executable = require('../.tools/browser/node_modules/@sparticuz/chromium')
const fs = require('fs')
const passwords = Object.fromEntries(
  fs
    .readFileSync('.secrets/users', 'utf8')
    .trim()
    .split('\n')
    .map((row) => row.split('=')),
)
const flags = [
  '--disable-dev-shm-usage',
  '--no-first-run',
  '--disable-gpu',
  '--disable-background-networking',
]
async function main() {
  const browser = await chromium.launch({
    executablePath: await executable.executablePath(),
    args: flags,
    headless: true,
  })
  const page = await browser.newPage({ viewport: { width: 1440, height: 940 } })
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  page.on('response', (r) => {
    if (r.status() >= 400 && !r.url().endsWith('/session')) errors.push([r.status(), r.url()])
  })
  await page.route('**/*', (r) =>
    r.request().url().startsWith('http://127.0.0.1:18745/') ? r.continue() : r.abort(),
  )
  page.setDefaultTimeout(6000)
  try {
    await page.goto('http://127.0.0.1:18745/')
    for (const actor of [
      'U-HQ-INV',
      'U-SZ',
      'U-HQ-SUM',
      'U-SIM',
      'U-AUDIT',
      'U-AUTH',
      'U-DATA',
      'U-KB',
      'U-KB-REVIEW',
      'U-OPS',
      'U-REVIEW',
      'U-GZ',
      'U-SOURCE',
      'U-EXAM',
    ]) {
      await page.locator('input[autocomplete=username]').fill(actor)
      await page.locator('input[type=password]').fill(passwords[actor])
      await page.locator('.signin button').click()
      await page.waitForSelector('aside')
      const buttons = page.locator('nav button')
      const count = await buttons.count()
      for (let i = 0; i < count; i++) {
        const label = await buttons.nth(i).innerText()
        await buttons.nth(i).click()
        await page.waitForTimeout(150)
        if ((await page.locator('main h1').innerText()) !== label) errors.push([actor, label, 'heading'])
        if (actor === 'U-HQ-INV' && i === 0) {
          await page.screenshot({ path: '.runtime/overview.png' })
        }
        if (actor === 'U-HQ-SUM' && ['异常调查', '数据追溯', '模拟演练'].includes(label))
          errors.push([actor, label, 'scope'])
        if (actor === 'U-HQ-INV' && label === '数据追溯') {
          await page.getByText('查看链路').first().click()
          await page.getByText('来源链路').waitFor()
        }
      }
      console.log(actor, count, 'pages')
      await page.locator('button[title="退出登录"]').click()
    }
  } finally {
    await browser.close()
    console.log('browser errors:', errors)
    if (errors.length) process.exitCode = 1
  }
}
main().catch((e) => {
  console.error(e.message)
  process.exitCode = 1
})
