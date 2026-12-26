import axios from 'axios'
import { ElMessage } from 'element-plus'

const request = axios.create({
  baseURL: '/api',
  timeout: 120000,
  withCredentials: true,
  // add by ydlixd 20261210 SEC-11：写请求统一携带防跨站请求头
  headers: { 'X-Requested-With': 'XMLHttpRequest' }
})
request.interceptors.response.use(
  r => {
    const d = r.data
    if (d && typeof d === 'object' && 'code' in d) {
      if (d.code === 0) return d.data
      if (d.code === 401) {
        ElMessage.error('请先登录')
        if (location.pathname !== '/login') location.href = '/login'
      } else if (d.code === 450) {
        if (location.pathname !== '/activate') location.href = '/activate'
      } else if (d.code === 403) {
        ElMessage.error(d.message || '无权限执行此操作')
      } else {
        ElMessage.error(d.message || '请求失败')
      }
      return Promise.reject(new Error(d.message || '请求失败'))
    }
    return d
  },
  e => {
    // add by ydlixd 20261210 SEC-15：后端已返回真实 401/403，前端按状态码处理
    const status = e.response && e.response.status
    const msg = (e.response && e.response.data && e.response.data.message) || e.message || '网络错误'
    // add by ydlixd 20261223 修复 SEC-24：未激活改为 HTTP 402（body code 仍为 450），
    // 这里按状态码或 body code 任一命中即跳转激活页，兼容新旧两种返回形态。
    const bodyCode = e.response && e.response.data && e.response.data.code
    if (status === 402 || bodyCode === 450) {
      if (location.pathname !== '/activate') location.href = '/activate'
      return Promise.reject(new Error(msg))
    }
    if (status === 401) {
      ElMessage.error(msg || '请先登录')
      if (location.pathname !== '/login') location.href = '/login'
      return Promise.reject(new Error(msg))
    }
    if (status === 403) {
      ElMessage.error(msg || '无权限执行此操作')
      return Promise.reject(new Error(msg))
    }
    ElMessage.error(msg)
    return Promise.reject(e)
  }
)
export default request
