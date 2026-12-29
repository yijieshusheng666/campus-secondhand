// 旧版列表在本地筛选和统计。按接口的分页协议取回完整列表，保留第一页的汇总信息。
export async function getPages(client, url, { fields = ['data'], offset = false, params, ...options } = {}) {
  const size = 100
  let result
  for (let page = 1; page <= 10000; page++) {
    const paging = offset ? { limit: size, offset: (page - 1) * size } : { page, size }
    const { data } = await client.get(url, { ...options, params: { ...params, ...paging } })
    if (data?.success === false) return { data }
    const plain = Array.isArray(data)
    const batch = plain ? { data } : data
    if (!result) {
      result = { ...batch }
      for (const field of fields) result[field] = []
    }
    let more = false
    for (const field of fields) {
      const rows = batch[field]
      if (!Array.isArray(rows)) throw new Error('列表响应格式错误')
      result[field].push(...rows)
      if (rows.length === size) more = true
    }
    if (!more) return { data: plain ? result.data : result }
  }
  throw new Error('列表超出接口分页范围')
}
