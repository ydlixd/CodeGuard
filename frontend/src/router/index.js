import { createRouter, createWebHistory } from 'vue-router'
import { useUserStore } from '../stores/user'
import request from '../utils/request'
import Layout from '../views/Layout.vue'

const routes = [
  { path: '/login', component: () => import('../views/Login.vue'), meta: { public: true } },
  { path: '/activate', component: () => import('../views/Activate.vue'), meta: { public: true } },
  {
    path: '/', component: Layout, redirect: '/dashboard',
    children: [
      { path: 'dashboard', name: 'dashboard', component: () => import('../views/Dashboard.vue'), meta: { title: '工作台', perm: 'task:view' } },
      { path: 'scan', name: 'scan', component: () => import('../views/Scan.vue'), meta: { title: '扫描任务' } },
      { path: 'projects', name: 'projects', component: () => import('../views/Projects.vue'), meta: { title: '项目管理', perm: 'task:view' } },
      { path: 'repos', name: 'repos', component: () => import('../views/Repos.vue'), meta: { title: '仓库接入', perm: 'task:view' } },
      { path: 'scan-config', name: 'scan-config', component: () => import('../views/ScanConfig.vue'), meta: { title: '扫描配置', perm: 'task:view' } },
      { path: 'issues', name: 'issues', component: () => import('../views/Issues.vue'), meta: { title: '问题列表', perm: 'task:view' } },
      // add by ydlixd 20261210：报告审计（仅联网模式菜单可见；页面内另有离线提示与后端拦截）
      { path: 'audit', name: 'audit', component: () => import('../views/Audit.vue'), meta: { title: '报告审计', perm: 'task:view' } },
      { path: 'tasks', name: 'tasks', component: () => import('../views/Tasks.vue'), meta: { title: '任务记录', perm: 'task:view' } },
      { path: 'compare', name: 'compare', component: () => import('../views/Compare.vue'), meta: { title: '扫描结果对比', perm: 'task:view' } },
      { path: 'fix', redirect: '/tasks' },
      { path: 'analysis', name: 'analysis', component: () => import('../views/Analysis.vue'), meta: { title: '图形化分析', perm: 'task:view' } },
      { path: 'preview', name: 'preview', component: () => import('../views/Preview.vue'), meta: { title: '报告预览', perm: 'task:view' } },
      { path: 'skills', name: 'skills', component: () => import('../views/Skills.vue'), meta: { title: '技能管理', admin: true } },
      { path: 'users', name: 'users', component: () => import('../views/Users.vue'), meta: { title: '用户管理', admin: true } },
      { path: 'system', name: 'system', component: () => import('../views/System.vue'), meta: { title: '系统设置', admin: true } },
      // add by ydlixd 20261209：日志管理（系统日志 / 操作日志），仅管理员可见
      { path: 'logs', name: 'logs', component: () => import('../views/Logs.vue'), meta: { title: '日志管理', admin: true } },
      // add by ydlixd 20261209：模型配置独立节点（联网模式大模型审计）
      { path: 'model-config', name: 'model-config', component: () => import('../views/ModelConfig.vue'), meta: { title: '模型配置', admin: true } },
      // add by ydlixd 20261210：消息中心（AI 复审等后台任务通知）
      { path: 'notices', name: 'notices', component: () => import('../views/Notices.vue'), meta: { title: '消息中心' } },
      { path: 'usage', name: 'usage', component: () => import('../views/Usage.vue'), meta: { title: '使用说明' } }
    ]
  }
]

const router = createRouter({ history: createWebHistory(), routes })

/**
 * /auth/me 结果缓存：避免每次路由跳转都请求。
 * 带 15 秒有效期——权限/账号被管理员改动后，最迟 15 秒或下一次跳转即生效，
 * 不会出现"整页不刷新就一直按旧权限放行"的问题。
 */
const ME_TTL_MS = 15_000
let meCache = null
let meAt = 0
async function ensureMe() {
  const now = Date.now()
  if (meCache && now - meAt < ME_TTL_MS) return meCache
  meCache = request.get('/auth/me').catch(() => null)
  meAt = now
  return meCache
}
export function resetMeCache() { meCache = null; meAt = 0 }

router.beforeEach(async (to) => {
  if (to.meta.public) return true
  // 未激活时禁止进入任何业务页面，直接引导到激活页；
  // 后端暂时不可达（网络/重启）时不误判为"未激活"，停留在当前页并提示。
  let lic = null
  try {
    lic = await request.get('/license/status')
  } catch (e) {
    return true
  }
  if (!lic || !lic.activated) { resetMeCache(); return { path: '/activate' } }
  const store = useUserStore()
  const me = await ensureMe()
  if (!me) { resetMeCache(); return { path: '/login', query: { redirect: to.fullPath } } }
  store.set(me)
  if (!me.activated) return { path: '/activate' }
  if (to.meta.admin && !store.isAdmin) return { path: '/dashboard' }
  if (to.meta.perm && !store.has(to.meta.perm)) return { path: '/dashboard' }
  return true
})
export default router
