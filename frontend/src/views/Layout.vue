<template>
  <div>
    <div class="app-header">
      <div class="brand">
        <div class="brand-mark"><ShieldLogo :size="30" /></div>
        <h1>{{ appInfo.shortName }}<span class="brand-en">{{ appInfo.nameEn }}</span></h1>
      </div>
      <div style="display:flex;align-items:center;gap:12px">
        <!-- add by ydlixd 20261208：展示系统服务器时间（每秒走动，30 秒与服务端校准一次） -->
        <span class="server-clock" :title="'系统服务器时间（' + serverClock.zone + '）'">
          <el-icon><Clock /></el-icon>
          <span class="sc-text">{{ serverClock.text || '—' }}</span>
        </span>
        <el-dropdown trigger="click" @command="onThemeCommand">
          <button class="theme-trigger" :title="isDarkMode ? '当前为深色，可切换浅色' : '当前为浅色，可切换深色'">
            <el-icon><component :is="isDarkMode ? Moon : Sunny" /></el-icon>
            <span>{{ isDarkMode ? '深色' : '浅色' }} · {{ themeName }}</span>
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <div class="theme-tip" style="border-top:none">外观模式</div>
              <el-dropdown-item command="mode:light">
                <span class="theme-item">
                  <span class="theme-dot mode-light"></span>
                  <span>浅色</span>
                  <el-icon v-if="!isDarkMode" class="theme-check"><Check /></el-icon>
                </span>
              </el-dropdown-item>
              <el-dropdown-item command="mode:dark">
                <span class="theme-item">
                  <span class="theme-dot mode-dark"></span>
                  <span>深色</span>
                  <el-icon v-if="isDarkMode" class="theme-check"><Check /></el-icon>
                </span>
              </el-dropdown-item>
              <div class="theme-tip">主题色</div>
              <el-dropdown-item v-for="t in THEMES" :key="t.key" :command="t.key">
                <span class="theme-item">
                  <span class="theme-dot" :style="{ background: t.color }"></span>
                  <span>{{ t.name }}</span>
                  <el-icon v-if="colorTheme === t.key" class="theme-check"><Check /></el-icon>
                </span>
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <!-- add by ydlixd 20261210：消息铃铛（未读高亮，点击进入消息中心） -->
        <el-badge :value="unreadCount" :hidden="!unreadCount" :max="99" class="notice-badge">
          <button class="notice-trigger" :class="{ active: unreadCount > 0 }" :title="unreadCount > 0 ? ('有 ' + unreadCount + ' 条未读消息') : '消息中心'" @click="openNotices">
            <el-icon><Bell /></el-icon>
          </button>
        </el-badge>
        <!-- add by ydlixd 20261209：右上角展示登录时自动检测的联网 / 离线模式 -->
        <span class="net-badge" :class="store.isOnline ? 'on' : 'off'" :title="netTip" @click="openModelConfig">
          <i class="net-dot"></i>{{ store.isOnline ? '联网模式' : '离线模式' }}
        </span>
        <!-- add by ydlixd 20261209：用户下拉——修改密码 / 授权信息 / 关于 / 退出登录（迁移自系统设置页） -->
        <el-dropdown trigger="click" popper-class="user-menu" @command="onUserCommand">
          <span class="user-trigger">
            {{ store.username }}（{{ store.roleName }}）
            <el-icon><ArrowDown /></el-icon>
          </span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="password">修改密码</el-dropdown-item>
              <el-dropdown-item command="license">授权信息</el-dropdown-item>
              <el-dropdown-item command="about">关于</el-dropdown-item>
              <el-dropdown-item command="logout">退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </div>
    <div class="layout" :class="{ 'sidebar-collapsed': collapsed }">
      <div class="sidebar">
        <!-- add by ydlixd 20261208：大屏/全屏投屏时左侧菜单可自行收缩为图标栏，腾出内容区 -->
        <div class="side-toggle" role="button" tabindex="0" :title="collapsed ? '展开菜单' : '收起菜单'"
             @click="toggleCollapse" @keyup.enter="toggleCollapse">
          <el-icon><component :is="collapsed ? Expand : Fold" /></el-icon>
          <span v-if="!collapsed">收起菜单</span>
        </div>
        <el-menu :default-active="$route.path" router :collapse="collapsed" :collapse-transition="false">
          <el-menu-item index="/dashboard" v-if="store.has('task:view')"><el-icon><DataBoard /></el-icon><template #title><span>工作台</span></template></el-menu-item>
          <el-menu-item index="/scan"><el-icon><Upload /></el-icon><template #title><span>扫描任务</span></template></el-menu-item>
          <el-menu-item index="/projects" v-if="store.has('task:view')"><el-icon><Folder /></el-icon><template #title><span>项目管理</span></template></el-menu-item>
          <el-menu-item index="/repos" v-if="store.has('task:view')"><el-icon><Link /></el-icon><template #title><span>仓库接入</span></template></el-menu-item>
          <el-menu-item index="/scan-config" v-if="store.has('task:view')"><el-icon><Operation /></el-icon><template #title><span>扫描配置</span></template></el-menu-item>
          <el-menu-item index="/issues" v-if="store.has('task:view')"><el-icon><Warning /></el-icon><template #title><span>问题列表</span></template></el-menu-item>
          <!-- add by ydlixd 20261210：报告审计（仅联网模式可见；联网后大模型出方案并生成暂存修复） -->
          <el-menu-item index="/audit" v-if="store.isOnline && store.has('task:view')"><el-icon><DocumentChecked /></el-icon><template #title><span>报告审计</span></template></el-menu-item>
          <!-- add by ydlixd 20261208：「任务记录」节点暂时隐藏（config/features.js 里 SHOW_TASKS_NAV 改 true 即恢复） -->
          <el-menu-item index="/tasks" v-if="SHOW_TASKS_NAV && store.has('task:view')"><el-icon><List /></el-icon><template #title><span>任务记录</span></template></el-menu-item>
          <el-menu-item index="/skills" v-if="store.isAdmin"><el-icon><Setting /></el-icon><template #title><span>技能管理</span></template></el-menu-item>
          <el-menu-item index="/users" v-if="store.isAdmin"><el-icon><User /></el-icon><template #title><span>用户管理</span></template></el-menu-item>
          <!-- add by ydlixd 20261209：系统设置入口隐藏（授权信息 / 修改密码已迁到右上角用户下拉） -->
          <!-- add by ydlixd 20261209：日志管理（系统日志 / 操作日志） -->          <el-menu-item index="/logs" v-if="store.isAdmin"><el-icon><Document /></el-icon><template #title><span>日志管理</span></template></el-menu-item>
          <!-- add by ydlixd 20261209：模型配置独立节点 -->
          <el-menu-item index="/model-config" v-if="store.isAdmin"><el-icon><Cpu /></el-icon><template #title><span>模型配置</span></template></el-menu-item>
          <el-menu-item index="/usage"><el-icon><QuestionFilled /></el-icon><template #title><span>使用说明</span></template></el-menu-item>
        </el-menu>
        <div class="side-foot" v-if="!collapsed">
          <div>{{ appInfo.shortName }} {{ appInfo.version }}</div>
        </div>
      </div>
      <div class="content">
        <router-view />
      </div>
    </div>

    <!-- add by ydlixd 20261209：修改密码（迁移自系统设置页） -->
    <el-dialog v-model="pwdDialog" title="修改密码" width="440px" append-to-body>
      <el-form :model="pwd" label-position="top" @submit.prevent>
        <el-form-item label="原密码">
          <el-input v-model="pwd.oldPassword" type="password" show-password placeholder="请输入当前密码" />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input v-model="pwd.newPassword" type="password" show-password placeholder="至少 8 位" />
        </el-form-item>
        <el-form-item label="确认新密码">
          <el-input v-model="pwd.confirm" type="password" show-password placeholder="再次输入新密码" @keyup.enter="savePassword" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="pwdDialog = false">取消</el-button>
        <el-button type="primary" :loading="pwdSaving" @click="savePassword">保存</el-button>
      </template>
    </el-dialog>

    <!-- add by ydlixd 20261209：授权信息（迁移自系统设置页） -->
    <el-dialog v-model="licDialog" title="授权信息" width="520px" append-to-body>
      <div v-loading="licLoading">
        <div v-if="!lic.activated" class="banner warn">
          系统尚未激活，未激活前无法登录和使用业务功能。请在激活页复制本机机器码，联系厂商签发授权文件后完成激活。
        </div>
        <div v-else class="kv">
          <div class="k">授权状态</div>
          <div><span class="tag green">已激活</span></div>
          <div class="k">授权客户</div>
          <div>{{ lic.customer || lic.licenseCustomer || '—' }}</div>
          <div class="k">机器码</div>
          <div><span class="code-inline">{{ lic.machineCode || '—' }}</span></div>
          <div class="k">有效期</div>
          <div>{{ licExpireText }}</div>
          <div class="k">签发日期</div>
          <div class="hint">{{ lic.issued || '—' }}</div>
          <div class="k">激活时间</div>
          <div class="hint">{{ lic.activatedAt || '—' }}</div>
        </div>
      </div>
      <template #footer>
        <el-button @click="licDialog = false">关闭</el-button>
        <el-button type="primary" plain @click="$router.push('/activate'); licDialog = false">前往激活</el-button>
      </template>
    </el-dialog>

    <!-- add by ydlixd 20261209：关于（迁移自系统设置页） -->
    <el-dialog v-model="aboutDialog" title="关于" width="480px" append-to-body>
      <div class="kv">
        <div class="k">系统名称</div>
        <div>{{ appInfo.name }}</div>
        <div class="k">版本</div>
        <div>{{ appInfo.version }}</div>
        <div class="k">版权</div>
        <div class="hint">{{ appInfo.copyright }}</div>
      </div>
      <template #footer>
        <el-button type="primary" @click="aboutDialog = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>
<script setup>
import { onMounted, onUnmounted, computed, ref } from 'vue'
import { Upload, List, Setting, Tools, QuestionFilled, User, Brush, Check, Folder, Link, DataBoard, Operation, Warning, Sunny, Moon, Fold, Expand, Clock, Document, Cpu, ArrowDown, Bell, DocumentChecked } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import request from '../utils/request'
import { useUserStore } from '../stores/user'
import { useRouter } from 'vue-router'
import { resetMeCache } from '../router'
import ShieldLogo from '../components/ShieldLogo.vue'
import { appInfo, loadAppInfo, serverClock, startServerClock } from '../config/app'
import { SHOW_TASKS_NAV } from '../config/features'
import { THEMES, colorTheme, colorMode, applyColor, applyMode } from '../utils/theme'

// 外观模式与主题色：统一由 utils/theme.js 管理（localStorage 持久化）
const isDarkMode = computed(() => colorMode.value === 'dark')
const themeName = computed(() => (THEMES.find(t => t.key === colorTheme.value) || THEMES[0]).name)
const onThemeCommand = (cmd) => {
  if (typeof cmd === 'string' && cmd.startsWith('mode:')) applyMode(cmd.slice(5))
  else applyColor(cmd)
}

const router = useRouter()
const store = useUserStore()

// add by ydlixd 20261209：联网 / 离线模式标识（登录时后端已检测，这里定时刷新保持准确）
const netTip = computed(() => {
  const base = store.isOnline
    ? '联网模式：扫描时调用「模型配置」中的大模型做代码与安全审计'
    : '离线模式：扫描只使用本机「技能管理」预置规则，被审代码不出内网'
  const reason = store.netModeReason ? '\n检测结果：' + store.netModeReason : ''
  const model = store.isOnline && store.modelName ? '\n当前模型：' + store.modelName : ''
  const tip = store.isAdmin ? '\n点击进入「系统设置 → 模型配置」' : ''
  return base + reason + model + tip
})
const openModelConfig = () => { if (store.isAdmin) router.push('/model-config') }

// add by ydlixd 20261210：站内消息未读数（铃铛高亮，点击进入消息中心）
// 静默轮询：直接用 fetch 拉取，不经过全局 axios 拦截器（失败不弹提示、不打断操作），
// 只在数值变化时赋值，避免无谓的重新渲染——用户「无感」，但铃铛状态随时是最新的。
const unreadCount = ref(0)
let unreadInFlight = false
const refreshUnread = async () => {
  if (unreadInFlight) return
  if (typeof document !== 'undefined' && document.hidden) return   // 页面不可见时暂停，省资源
  unreadInFlight = true
  try {
    const resp = await fetch('/api/notices/unread', {
      credentials: 'same-origin',
      headers: { 'X-Requested-With': 'XMLHttpRequest', Accept: 'application/json' },
      cache: 'no-store'
    })
    if (resp.ok) {
      const body = await resp.json().catch(() => null)
      const n = body && body.code === 0 && body.data ? Number(body.data.unread || 0) : 0
      if (n !== unreadCount.value) unreadCount.value = n
    }
  } catch (e) {
    /* 网络异常静默忽略：铃铛保持上一次状态，不打扰用户 */
  } finally {
    unreadInFlight = false
  }
}
const openNotices = () => { router.push('/notices') }

/* add by ydlixd 20261209：右上角用户下拉（修改密码 / 授权信息 / 退出登录） */
const pwdDialog = ref(false)
const pwd = ref({ oldPassword: '', newPassword: '', confirm: '' })
const pwdSaving = ref(false)
const licDialog = ref(false)
const licLoading = ref(false)
const lic = ref({})
const aboutDialog = ref(false)
const licExpireText = computed(() => {
  const e = lic.value.expire
  if (!e) return '—'
  return String(e).toUpperCase() === 'NEVER' ? '永久' : String(e)
})
const onUserCommand = (cmd) => {
  if (cmd === 'password') {
    pwd.value = { oldPassword: '', newPassword: '', confirm: '' }
    pwdDialog.value = true
  } else if (cmd === 'license') {
    openLicense()
  } else if (cmd === 'about') {
    aboutDialog.value = true
  } else if (cmd === 'logout') {
    logout()
  }
}
const openLicense = async () => {
  licDialog.value = true
  licLoading.value = true
  try {
    lic.value = await request.get('/license/status')
  } catch (e) { ElMessage.error(e.message) } finally { licLoading.value = false }
}
const savePassword = async () => {
  if (!pwd.value.oldPassword) { ElMessage.error('请输入原密码'); return }
  if (!pwd.value.newPassword || pwd.value.newPassword.length < 8) { ElMessage.error('新密码至少 8 位'); return }
  if (pwd.value.newPassword !== pwd.value.confirm) { ElMessage.error('两次输入的新密码不一致'); return }
  pwdSaving.value = true
  try {
    await request.post('/auth/password', { oldPassword: pwd.value.oldPassword, newPassword: pwd.value.newPassword })
    ElMessage.success('密码修改成功，请重新登录')
    pwdDialog.value = false
    await request.post('/auth/logout').catch(() => {})
    store.clear(); resetMeCache(); router.push('/login')
  } catch (e) { ElMessage.error(e.message) } finally { pwdSaving.value = false }
}
const refreshNetMode = async () => {
  try {
    const s = await request.get('/model/status')
    store.setNetMode(s.mode, s.reason, s.model)
  } catch (e) { /* 状态刷新失败不影响使用 */ }
}
let netTimer = null
// add by ydlixd 20261210：消息未读数轮询定时器
let noticeTimer = null
// add by ydlixd 20261210：路由切换后刷新未读数、页面可见性变化的监听句柄
let routeWatchStop = null
const onVisibilityChange = () => { if (!document.hidden) refreshUnread() }

/* ------------------------- 左侧菜单收缩（大屏/全屏） -------------------------
 * add by ydlixd 20261208：大屏投屏与全屏时，左侧菜单可自行收缩为图标栏，
 * 把宽度让给内容区（208px → 64px）；点击图标仍可切换页面，鼠标悬停显示菜单名。
 *  - 进入浏览器全屏（Dashboard「全屏模式」按钮或 F11）时自动收缩，退出全屏自动恢复；
 *  - 手动点击「收起/展开菜单」优先，选择记入 localStorage，刷新后保持。
 */
const KEY_COLLAPSE = 'cpcm-sidebar-collapsed'
const collapsed = ref(localStorage.getItem(KEY_COLLAPSE) === '1')
/** 进入全屏前的状态，退出全屏时还原 */
let beforeFullscreen = null

const applyCollapse = (next, persist = true) => {
  collapsed.value = next
  if (persist) localStorage.setItem(KEY_COLLAPSE, next ? '1' : '0')
}
const toggleCollapse = () => applyCollapse(!collapsed.value)

const onFullscreenChange = () => {
  const full = !!document.fullscreenElement
  if (full) {
    // 全屏投屏时默认收起，最大化内容区
    if (beforeFullscreen === null) beforeFullscreen = collapsed.value
    if (!collapsed.value) applyCollapse(true, false)
  } else {
    // 退出全屏还原进入前的状态
    if (beforeFullscreen !== null) {
      applyCollapse(beforeFullscreen, false)
      beforeFullscreen = null
    }
  }
}

let stopClock = null
onMounted(() => {
  loadAppInfo()
  // 顶栏服务器时钟：每秒走动 + 每 30 秒校准（add by ydlixd 20261208）
  stopClock = startServerClock(1000, 30000)
  document.addEventListener('fullscreenchange', onFullscreenChange)
  // 页面加载时若已处于全屏（F11 后刷新），同样收起
  if (document.fullscreenElement && !collapsed.value) applyCollapse(true, false)
  // add by ydlixd 20261209：启动即校准联网状态，并每分钟刷新一次
  refreshNetMode()
  netTimer = setInterval(refreshNetMode, 60_000)
  // add by ydlixd 20261210：消息未读数静默轮询（8 秒一次），页面重新可见/窗口聚焦时立即补一次
  refreshUnread()
  noticeTimer = setInterval(refreshUnread, 8_000)
  document.addEventListener('visibilitychange', onVisibilityChange)
  window.addEventListener('focus', refreshUnread)
  // 路由切换（如从消息中心返回）后立刻刷新，保证已读状态即时同步
  routeWatchStop = router.afterEach(() => { setTimeout(refreshUnread, 300) })
})
onUnmounted(() => {
  document.removeEventListener('fullscreenchange', onFullscreenChange)
  document.removeEventListener('visibilitychange', onVisibilityChange)
  window.removeEventListener('focus', refreshUnread)
  if (routeWatchStop) { routeWatchStop(); routeWatchStop = null }
  if (stopClock) { stopClock(); stopClock = null }
  if (netTimer) { clearInterval(netTimer); netTimer = null }
  if (noticeTimer) { clearInterval(noticeTimer); noticeTimer = null }
})

const logout = async () => {
  await request.post('/auth/logout').catch(() => {})
  store.clear(); resetMeCache(); router.push('/login')
}
// loadAppInfo 已在下方 onMounted 中调用（同时注册全屏监听）
</script>

<style scoped>
/* add by ydlixd 20261209：右上角联网 / 离线模式标识 */
.net-badge {
  display: inline-flex; align-items: center; gap: 6px; height: 24px; padding: 0 10px;
  border-radius: 12px; font-size: 12.5px; font-weight: 600; cursor: default; user-select: none;
  border: 1px solid transparent; white-space: nowrap;
}
.net-badge .net-dot { width: 7px; height: 7px; border-radius: 50%; display: inline-block; }
.net-badge.on { background: rgba(46, 160, 87, .18); border-color: rgba(255,255,255,.45); color: #eafff2; }
.net-badge.on .net-dot { background: #52d98a; box-shadow: 0 0 6px #52d98a; }
.net-badge.off { background: rgba(255, 255, 255, .12); border-color: rgba(255,255,255,.3); color: #e8eef6; }
.net-badge.off .net-dot { background: #b9c6d6; }
/* add by ydlixd 20261210：消息铃铛（有未读时高亮） */
.notice-badge { display: inline-flex; align-items: center; }
.notice-trigger {
  display: inline-flex; align-items: center; justify-content: center; width: 30px; height: 28px;
  border-radius: 14px; border: 1px solid rgba(255,255,255,.35); background: rgba(255,255,255,.12);
  color: #fff; cursor: pointer; transition: background .2s, color .2s;
}
.notice-trigger:hover { background: rgba(255,255,255,.26); }
.notice-trigger.active { background: rgba(230,162,60,.38); border-color: rgba(255,214,102,.85); color: #ffe9b8; }
/* add by ydlixd 20261209：右上角用户下拉触发器 */
.user-trigger {
  display: inline-flex; align-items: center; gap: 5px; height: 28px; padding: 0 10px;
  border-radius: 14px; font-size: 13px; cursor: pointer; color: #fff;
  border: 1px solid rgba(255,255,255,.35); background: rgba(255,255,255,.12);
}
.user-trigger:hover { background: rgba(255,255,255,.24); }
.brand { display: flex; align-items: center; gap: 12px; }
.brand-mark {
  width: 38px; height: 38px; border-radius: 10px; flex: none;
  display: flex; align-items: center; justify-content: center;
  background: linear-gradient(150deg, #14314f 0%, #0a1a2e 100%);
  box-shadow: inset 0 0 0 1px rgba(130, 190, 255, .22), 0 2px 8px rgba(6, 18, 34, .35);
}
/* 右上角主题色按钮：改为深色磨砂胶囊，与新图标一致 */
.app-header .theme-trigger {
  border-color: rgba(150, 200, 255, .35);
  background: linear-gradient(180deg, rgba(20, 44, 72, .55), rgba(10, 24, 40, .55));
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, .06);
}
.app-header .theme-trigger:hover {
  border-color: rgba(150, 205, 255, .7);
  background: linear-gradient(180deg, rgba(28, 60, 96, .75), rgba(14, 32, 52, .75));
}
.theme-dot.mode-light { background: linear-gradient(135deg, #ffffff 0%, #dbe6f2 100%); box-shadow: inset 0 0 0 1px rgba(0,0,0,.18); }
.theme-dot.mode-dark { background: linear-gradient(135deg, #1c4a78 0%, #08182b 100%); }
.brand-en { font-size: 17px; font-weight: 500; opacity: .85; margin-left: 10px; letter-spacing: .5px; }
/* add by ydlixd 20261208：顶栏服务器时钟 */
.server-clock {
  display: inline-flex; align-items: center; gap: 6px;
  padding: 4px 10px; border-radius: 14px;
  font-size: 12.5px; font-variant-numeric: tabular-nums;
  color: #dbeafe;
  background: linear-gradient(180deg, rgba(20, 44, 72, .55), rgba(10, 24, 40, .55));
  border: 1px solid rgba(150, 200, 255, .28);
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, .05);
  white-space: nowrap;
}
.server-clock .el-icon { font-size: 13px; opacity: .9; }
.server-clock .sc-text { letter-spacing: .2px; }
.side-foot {
  position: absolute;
  bottom: 10px;
  width: 100%;
  text-align: center;
  font-size: 11.5px;
  color: #a8b3c2;
}
.sidebar { position: relative; padding-bottom: 34px; }

/* add by ydlixd 20261208：菜单收缩（大屏/全屏）——收起后 64px 图标栏 */
.side-toggle {
  display: flex; align-items: center; gap: 8px; justify-content: center;
  margin: 0 8px 8px; padding: 7px 8px; border-radius: 6px; cursor: pointer;
  font-size: 12.5px; color: #8492a6; user-select: none;
  border: 1px dashed transparent;
}
.side-toggle:hover { color: var(--app-primary); background: var(--el-color-primary-light-9); border-color: var(--el-color-primary-light-7); }
.side-toggle .el-icon { font-size: 15px; }
/* add by ydlixd 20261208：深色（大屏）模式下收缩按钮配色，避免深蓝字压在深底上看不清 */
:global(html.dark) .side-toggle { color: #93a7bd; }
:global(html.dark) .side-toggle:hover {
  color: #38bdf8; background: rgba(56, 189, 248, .10); border-color: rgba(56, 189, 248, .35);
}
.layout.sidebar-collapsed .side-toggle { margin: 0 6px 8px; padding: 7px 0; }
/* 收起态：菜单项居中只留图标，悬浮时仍弹出名称提示 */
.layout.sidebar-collapsed :deep(.el-menu-item) { margin: 2px 6px; padding: 0 !important; justify-content: center; }
.layout.sidebar-collapsed :deep(.el-menu-item .el-icon) { margin-right: 0; }
.layout.sidebar-collapsed :deep(.el-menu--collapse) { width: 100%; }
/* 收起态下 Element Plus 的展开浮层不要被裁切 */
.layout.sidebar-collapsed .sidebar { overflow: visible; }

/* 侧栏菜单：与原型一致的选中态（浅底 + 左侧色条 + 主色文字） */
.sidebar :deep(.el-menu) { border-right: 0; }
.sidebar :deep(.el-menu-item) {
  height: 44px; line-height: 44px; margin: 2px 8px; border-radius: 6px;
  font-size: 14px; color: #6b7a8f; border-left: 3px solid transparent;
}
.sidebar :deep(.el-menu-item:hover) { background: var(--el-color-primary-light-9); color: var(--app-primary); }
.sidebar :deep(.el-menu-item.is-active) {
  background: var(--el-color-primary-light-9); color: var(--app-primary);
  font-weight: 600; border-left-color: var(--app-primary);
}
.sidebar :deep(.el-menu-item .el-icon) { margin-right: 10px; }
</style>
