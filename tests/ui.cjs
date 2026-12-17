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
      const loginResult = page.waitForResponse(r=>r.request().method()==='POST' && r.url().endsWith('/session'))
      await page.locator('.signin button').click()
      const login = await loginResult
      if (['U-HQ-SUM','U-SOURCE','U-EXAM'].includes(actor) && login.status()===403) {
        if (await page.locator('aside').count()) errors.push([actor,'inactive session'])
        console.log(actor,'disabled')
        continue
      }
      await page.waitForSelector('aside')
      const buttons = page.locator('nav button')
      const count = await buttons.count()
      const labels = await buttons.allInnerTexts()
      if (['U-HQ-INV', 'U-SZ', 'U-GZ'].includes(actor)) {
        const expected = ['AI 智能问答', '业务系统运行监测', '企业知识库', '长期记忆与经验学习']
        if (labels.join('|') !== expected.join('|')) errors.push([actor, 'navigation', labels])
        if (await page.locator('main h1').innerText() !== expected[0]) errors.push([actor, 'landing'])
        const today = page.locator('[aria-label="今日业务运行情况"]')
        await today.locator('small').first().waitFor()
        if (await today.locator('.system-row').count() > 0 &&
            await today.locator('.system-row').count() !== 3) errors.push([actor, 'systems'])
        const draft = page.locator('textarea')
        await draft.fill('切换模块后保留草稿')
        const expand=today.getByRole('button',{name:'查看异常详情'})
        if(await expand.count()){
          await expand.click()
          await today.getByText(/^演练 [a-f0-9]{8}$/).first().waitFor()
          await today.getByRole('button',{name:'收起异常详情'}).click()
        }
        const detail = today.locator('button.alert').first()
        if (await detail.count()) {
          await detail.click()
          await page.locator('.system.selected').waitFor()
          await page.locator('.review').waitFor()
        } else await buttons.nth(1).click()
        await buttons.first().click()
        if (await draft.inputValue() !== '切换模块后保留草稿') errors.push([actor, 'draft'])
        await draft.fill('')
      }
      if (labels.some(s=>['业务总览','个人任务','报告中心','指标分析','文件分析'].includes(s)))
        errors.push([actor, 'retired navigation'])
      for (let i = 0; i < count; i++) {
        const label = await buttons.nth(i).innerText()
        await buttons.nth(i).click()
        await page.waitForTimeout(150)
        if ((await page.locator('main h1').innerText()) !== label) errors.push([actor, label, 'heading'])
        if(label==='企业知识库'){
          await page.locator('.kb-search').waitFor()
          if(actor==='U-KB'){
            await page.getByRole('button',{name:'新建文档'}).click()
            await page.locator('.kb-dialog.draft').waitFor()
            await page.keyboard.press('Escape')
          }
          if(await page.locator('.doc-row').count()){
            await page.locator('.doc-row').first().click()
            await page.locator('.reader article p').first().waitFor()
            if(['U-KB','U-KB-REVIEW'].includes(actor) && await page.getByText('向 AI 提问').count()) errors.push([actor,'question scope'])
            await page.getByLabel('关闭文档').click()
          }
        }
        if (actor === 'U-HQ-INV' && i === 0) {
          await page.screenshot({ path: '.runtime/assistant-home.png' })
        }
        if (actor === 'U-HQ-SUM' && ['异常调查', '数据追溯', '模拟演练'].includes(label))
          errors.push([actor, label, 'scope'])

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
