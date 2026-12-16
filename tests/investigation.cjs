// 7.4. End-to-end rehearsal through the public SIM ingress only.
const { chromium } = require('../.tools/browser/node_modules/playwright-core')
const executable = require('../.tools/browser/node_modules/@sparticuz/chromium')
const fs = require('fs')
const assert = require('node:assert/strict')
const url = 'http://127.0.0.1:18745/'
const passwords = Object.fromEntries(
  fs
    .readFileSync('.secrets/users', 'utf8')
    .trim()
    .split('\n')
    .map((r) => r.split('=')),
)
async function login(page, user) {
  await page.locator('input[autocomplete=username]').fill(user)
  await page.locator('input[type=password]').fill(passwords[user])
  await page.locator('.signin button').click()
  await page.waitForSelector('aside')
}
async function rehearse(page) {
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  await page.route('**/*', (r) => (r.request().url().startsWith(url) ? r.continue() : r.abort()))
  await page.goto(url)
  await login(page, 'U-SIM')
  await page.locator('select.grow').selectOption('F1_PROOF')
  const output = page.waitForResponse(
    (r) => r.url().endsWith('/simulations') && r.request().method() === 'POST',
  )
  await page.getByRole('button', { name: '生成演练场景' }).click()
  const scope = (await (await output).json()).data.id
  const row = page.locator('table tr').filter({ hasText: scope.slice(0, 8) })
  await row.getByText('已发布').waitFor()
  await page.locator('button[title="退出登录"]').click()
  await login(page, 'U-HQ-INV')
  await page.getByText('发现 2 项需关注的核对结果', { exact: false }).waitFor()
  await page.screenshot({ path: '.runtime/demo.png' })
  await page.locator('nav button').filter({ hasText: '智能助手' }).click()
  await page.getByRole('heading', { name: '业务问答' }).waitFor()
  await page.getByRole('button', { name: '新建会话' }).click()
  assert.equal(await page.getByLabel('选择快照').count(), 0)
  assert.equal(await page.getByText('仅外发脱敏模拟摘要', { exact: false }).count(), 0)
  async function ask(question) {
    await page.locator('textarea').fill(question)
    await page.getByRole('button', { name: '发送问题' }).click()
  }
  await ask('你能帮我做什么')
  await page.locator('.bubble:not(.ask)').filter({ hasText: /查账|账务|对账/ }).first().waitFor()
  await ask('用元显示转出的本金是多少？')
  await page.getByText('转出本金为 1200.00 元', { exact: false }).waitFor()
  assert.equal(await page.getByText('OUT_PRINCIPAL', { exact: false }).count(), 0)
  await ask('查询手续费净额')
  await page.getByText('手续费净额为 2.00 元', { exact: false }).waitFor()
  await ask('当前快照有哪些异常？')
  await page.getByText('A · 重复接收', { exact: true }).waitFor()
  await page.getByText('B · 接口遗漏', { exact: true }).waitFor()
  await ask('A')
  const identified = page.getByText('业务 A 在对账中标记了 1 项', { exact: false })
  await identified.waitFor()
  assert.equal(await page.getByText('查看调查进度与证据').count(), 0)
  const draft = '再看一下接口遗漏的业务'
  await page.locator('textarea').fill(draft)
  await page.getByRole('button', { name: '业务总览' }).click()
  await page.getByRole('navigation').getByRole('button', { name: '智能助手' }).click()
  await identified.waitFor()
  assert.equal(await page.locator('textarea').inputValue(), draft)
  await page.reload()
  await page.getByRole('navigation').getByRole('button', { name: '智能助手' }).click()
  await identified.waitFor()
  let releaseRequest, requestArrived
  const intercepted = new Promise((resolve) => { requestArrived = resolve })
  const resumeRequest = new Promise((resolve) => { releaseRequest = resolve })
  await page.route('**/conversations/*/messages', async (route) => {
    requestArrived()
    await resumeRequest
    await route.fallback()
  }, { times: 1 })
  await ask('同时用元查转出本金和手续费净额')
  await intercepted
  await page.getByRole('button', { name: '业务总览' }).click()
  releaseRequest()
  await page.getByRole('navigation').getByRole('button', { name: '智能助手' }).click()
  const combined = page.locator('.bubble').filter({ hasText: '转出本金为 1200.00 元' })
    .filter({ hasText: '手续费净额为 2.00 元' })
  await combined.waitFor()
  const execution = combined.locator('..').getByText('执行记录', { exact: true })
  await execution.click()
  await combined.locator('..').getByText('查询转出本金', { exact: true }).waitFor()
  await combined.locator('..').getByText('查询手续费净额', { exact: true }).waitFor()
  await ask('调查 A 为什么重复')
  await page.getByText('查看调查进度与证据').click()
  await page.getByText('核心仅发起一次', { exact: false }).waitFor()
  await page.getByText('查看取证步骤（只读）').click()
  await page.getByText('search_operation_logs', { exact: true }).waitFor()
  await page.getByRole('navigation').getByRole('button', { name: '智能助手' }).click()
  await identified.waitFor()
  await page.getByRole('button', { name: '删除本会话' }).click()
  await page.getByRole('button', { name: '删除本会话' }).waitFor({ state: 'hidden' })
  assert.deepEqual(errors, [])
  console.log(
    'UI rehearsal passed. Scope:',
    scope.slice(0, 8),
    'Conversation restored, multiple authorized tools executed, read-only investigation passed',
  )
}
async function main() {
  const browser = await chromium.launch({
    executablePath: await executable.executablePath(),
    headless: true,
    args: [
      '--disable-dev-shm-usage',
      '--no-first-run',
      '--disable-gpu',
      '--disable-background-networking',
    ],
  })
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 940 } })
    page.setDefaultTimeout(18000)
    await rehearse(page)
  } finally {
    await browser.close()
  }
}
main().catch((e) => {
  console.error(e.message)
  process.exitCode = 1
})
