import { ElMessage } from 'element-plus'
let csrf = ''
export function token(value: string) {
  csrf = value
}
export async function api<T = any>(
  path: string,
  body?: unknown,
  method?: string,
  rev?: number,
): Promise<T> {
  const headers: Record<string, string> = {
    'X-CSRF-Token': csrf,
    'Idempotency-Key': crypto.randomUUID(),
  }
  if (rev) headers['If-Match'] = String(rev)
  const file = body instanceof FormData
  if (!file && body !== undefined) headers['Content-Type'] = 'application/json'
  const res = await fetch('/api/v1/' + path, {
    credentials: 'same-origin',
    method: method || (body === undefined ? 'GET' : 'POST'),
    headers,
    body: file ? body : JSON.stringify(body),
  })
  const result = await res.json().catch(() => null)
  if (!res.ok) {
    if (res.status === 401 && path !== 'session') window.dispatchEvent(new Event('expired'))
    const message = result?.detail || result?.code || '请求失败 ' + res.status
    if (path !== 'session' || body) ElMessage.error(message)
    throw new Error(message)
  }
  return result?.data
}
export async function download(
  runId: string,
  objectCode: string,
  format = 'CSV',
  selection: Record<string, unknown> = {},
) {
  const job = await api('exports', { runId, objectCode, format, ...selection })
  const link = document.createElement('a')
  link.href = '/api/v1/exports/' + job.jobId + '/content'
  link.click()
}
