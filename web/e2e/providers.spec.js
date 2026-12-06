import { test, expect } from '@playwright/test'

test('供应商修改跨页面生效，编辑不回显密钥', async ({ page, context, request }) => {
  const original = (await (await request.get('/api/v1/providers')).json()).data.items.find(item => item.isDefault)
  let added
  try {
    await page.goto('/')
    await page.getByRole('button', { name: '设置', exact: true }).click()
    await page.getByRole('button', { name: '模型供应商', exact: true }).click()
    await page.getByRole('button', { name: '添加供应商' }).click()
    await page.getByLabel('名称', { exact: true }).fill('第二个模型')
    await page.getByLabel('服务地址').selectOption('http://127.0.0.1:18081')
    await page.getByLabel('接口协议').selectOption('/v1/messages')
    await page.getByLabel('模型 ID').fill('second-browser-model')
    await page.getByLabel('API Key').fill('fixture-key')
    await page.getByLabel('上下文窗口').fill('120000')
    await page.getByRole('button', { name: '保存', exact: true }).click()
    const row = page.getByRole('listitem').filter({ hasText: '第二个模型' })
    await expect(row).toBeVisible()
    added = (await (await request.get('/api/v1/providers')).json()).data.items.find(item => item.name === '第二个模型').id
    await row.getByRole('button', { name: '测试连接' }).click()
    await expect(page.getByText('模型已响应')).toBeVisible()
    await row.getByRole('button', { name: '设为默认' }).click()
    await expect(row).toContainText('默认')
    const another = await context.newPage()
    await another.goto('/')
    await another.getByRole('button', { name: '设置', exact: true }).click()
    await another.getByRole('button', { name: '模型供应商', exact: true }).click()
    const synced = another.getByRole('listitem').filter({ hasText: '第二个模型' })
    await expect(synced).toContainText('默认')
    await synced.getByRole('button', { name: '编辑' }).click()
    await expect(another.getByLabel('API Key')).toHaveValue('')
    expect((await (await request.get('/api/v1/system/capabilities')).json()).data.modelId).toBe('second-browser-model')
  } finally {
    if (original) await request.post(`/api/v1/providers/${original.id}/default`)
    if (added) await request.delete(`/api/v1/providers/${added}`)
  }
})
