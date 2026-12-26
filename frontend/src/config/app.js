import { reactive } from 'vue'
import request from '../utils/request'

/**
 * 系统身份信息：名称 / 版本 / 版权。
 *
 * 页面渲染用这里的默认值兜底，启动后再从后端 GET /api/meta 覆盖，
 * 保证「名称、版本、版权」只在后端配置一处维护（application.yml 的 cpcm.app.*）。
 */
export const appInfo = reactive({
  name: '码盾（CodeGuard）',
  shortName: '码盾',
  nameEn: 'CodeGuard',
  version: 'V2.1.2',
  copyright: '© 2026 码盾（CodeGuard） 版权所有'
})

/**
 * 服务器时钟（add by ydlixd 20261208）
 * offset = 服务器毫秒 - 本机毫秒：之后前端用 Date.now() + offset 推算“当前服务器时间”，
 * 每秒只在本地计算，定期（30s）重新校准一次，避免每秒打接口。
 */
export const serverClock = reactive({
  offset: 0,
  synced: false,
  zone: 'Asia/Shanghai',
  text: ''
})

function tickServerClock () {
  if (!serverClock.synced) return
  const d = new Date(Date.now() + serverClock.offset)
  const p2 = (n) => String(n).padStart(2, '0')
  serverClock.text = `${d.getFullYear()}-${p2(d.getMonth() + 1)}-${p2(d.getDate())} ` +
    `${p2(d.getHours())}:${p2(d.getMinutes())}:${p2(d.getSeconds())}`
}

export async function loadAppInfo () {
  try {
    const meta = await request.get('/meta')
    if (meta && meta.name) Object.assign(appInfo, meta)
    if (meta && Number.isFinite(meta.serverTimeMillis)) {
      serverClock.offset = Number(meta.serverTimeMillis) - Date.now()
      serverClock.synced = true
      if (meta.serverZone) serverClock.zone = meta.serverZone
      // 先用服务端格式化串占位，下一 tick 起本地推算
      if (meta.serverTime) serverClock.text = meta.serverTime
      tickServerClock()
    }
  } catch (e) {
    // add by ydlixd 20261208 原问题：空 catch 静默吞异常（EXC-01）；现补一条 warn 日志说明降级原因——
    // 后端不可达时保留内置默认值，登录页仍可正常展示，失败不影响主流程。
    console.warn('[app] 读取系统信息失败，使用内置默认值：', (e && e.message) ? e.message : e)
  }
  return appInfo
}

/** 顶栏时钟：每秒走动 + 每 30 秒与服务端校准一次；返回停止函数 */
export function startServerClock (intervalMs = 1000, syncMs = 30000) {
  tickServerClock()
  const tick = setInterval(tickServerClock, intervalMs)
  const sync = setInterval(() => { loadAppInfo() }, syncMs)
  return () => { clearInterval(tick); clearInterval(sync) }
}
