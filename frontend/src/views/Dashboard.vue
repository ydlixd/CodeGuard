<template>
  <div class="board" :class="{ 'board-dark': dark }">
    <!-- 面包屑 + 数据范围 -->
    <div class="crumb">
      首页 / <b>工作台</b>　<span class="hint">数据范围：{{ scopeText }}　|　更新时间 {{ dataUpdatedAt || d.generatedAt || '—' }}</span>
      <span class="hint refresh-state">
        <span v-if="refreshSec > 0">自动刷新：{{ refreshLabel }}<template v-if="countdown > 0">（{{ countdown }}s 后）</template></span>
        <span v-else>自动刷新：已关闭</span>
        <template v-if="lastRefresh">　|　上次刷新 {{ lastRefresh }}</template>
      </span>
      <!-- add by ydlixd 20261208：大屏/全屏（投屏）时「查询条件 + 操作按钮」整行默认收起，点此展开 -->
      <el-button link type="primary" size="small" class="filter-toggle" @click="toggleFilters">
        {{ filtersShown ? '收起查询与操作 ▴' : '展开查询与操作 ▾' }}
      </el-button>
    </div>

    <!-- 查询条件 + 操作按钮：一行展示（项目 / 扫描类型 / 时间范围 / 刷新 / 大屏 / 全屏 / 导出）
         add by ydlixd 20261208：大屏与全屏模式下整行默认收起，把屏幕让给指标与图表 -->
    <div class="card filters-card" v-show="filtersShown">
      <div class="card-head nowrap-head">
        <div class="inline-form one-line">
          <div class="field">
            <label>项目</label>
            <el-select v-model="filter.projectId" placeholder="全部项目" clearable style="width:200px" @change="load">
              <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
            </el-select>
          </div>
          <div class="field">
            <label>扫描类型</label>
            <el-select v-model="filter.scanType" placeholder="全部类型" clearable style="width:160px" @change="load">
              <el-option label="安全扫描" value="security" />
              <el-option label="代码扫描" value="code" />
              <el-option label="组件扫描" value="component" />
            </el-select>
          </div>
          <div class="field">
            <label>时间范围</label>
            <el-select v-model="rangeKey" style="width:140px" @change="load">
              <el-option label="近 30 天" value="30" />
              <el-option label="近 7 天" value="7" />
              <el-option label="近 90 天" value="90" />
              <el-option label="全部" value="all" />
            </el-select>
          </div>
        </div>
        <div class="row">
          <!-- add by ydlixd 20261208：首页自动刷新可设置间隔；大屏/全屏模式使用同一套定时器，同样生效 -->
          <el-select v-model="refreshSec" style="width:150px" class="refresh-select" @change="onRefreshChange">
            <template #prefix><el-icon><Timer /></el-icon></template>
            <el-option v-for="o in REFRESH_OPTIONS" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
          <el-button :loading="loading" @click="load()">⟳ 立即刷新</el-button>
          <el-button :type="dark ? 'primary' : 'default'" @click="toggleDark">{{ dark ? '☀ 退出大屏' : '◐ 大屏模式' }}</el-button>
          <el-button :type="isFull ? 'primary' : 'default'" @click="toggleFull">{{ isFull ? '⤢ 退出全屏' : '⤢ 全屏模式' }}</el-button>
          <el-button type="primary" plain @click="exportPdf">⤓ 导出 PDF</el-button>
        </div>
      </div>
    </div>

    <!-- 六项总览 -->
    <div class="stats">
      <div class="stat">
        <div class="label">接入项目</div>
        <div class="value">{{ fmt(kpi.projects) }}</div>
        <div class="sub">仓库 {{ fmt(kpi.repos) }} 个</div>
      </div>
      <div class="stat">
        <div class="label">累计扫描</div>
        <div class="value">{{ fmt(kpi.tasks) }}</div>
        <div class="sub">{{ rangeLabel }}</div>
      </div>
      <!-- add by ydlixd 20261209：四张卡片可点击穿透到「问题列表」，并带上对应筛选条件 -->
      <div class="stat clickable" title="点击查看全部问题" @click="goIssues({})">
        <div class="label">问题总数 <span class="drill">详情 ›</span></div>
        <div class="value">{{ fmt(kpi.findings) }}</div>
        <div class="sub">全部级别 · 点击穿透</div>
      </div>
      <div class="stat clickable" title="点击只看高危" @click="goIssues({ severity: '高' })">
        <div class="label">高危 <span class="drill">详情 ›</span></div>
        <div class="value danger">{{ fmt(kpi.high) }}</div>
        <div class="sub">须 1 周内处置</div>
      </div>
      <div class="stat clickable" title="点击只看中危" @click="goIssues({ severity: '中' })">
        <div class="label">中危 <span class="drill">详情 ›</span></div>
        <div class="value" style="color:var(--warn)">{{ fmt(kpi.mid) }}</div>
        <div class="sub">须修复</div>
      </div>
      <div class="stat clickable" title="点击查看已审计问题" @click="goIssues({ auditStatus: 'audited' })">
        <div class="label">已审计 <span class="drill">详情 ›</span></div>
        <div class="value ok">{{ fmt(kpi.audited) }}</div>
        <div class="sub">
          审计率 {{ auditRate }}% ·
          <span class="link" @click.stop="goIssues({ auditStatus: 'pending' })">待审计 {{ fmt(kpi.pendingAudit) }} 项</span>
        </div>
      </div>
    </div>

    <!-- 三张图：严重级别 / 分类 TOP 6 / 收敛趋势 -->
    <div class="grid3">
      <div class="chart-box">
        <h4>严重级别分布</h4>
        <div class="donut-wrap">
          <svg class="donut" viewBox="0 0 200 200" aria-hidden="true">
            <circle class="track" cx="100" cy="100" r="70" fill="none" stroke-width="22" />
            <!-- 悬停放大该扇区并加粗，点击穿透到问题列表对应级别 -->
            <g v-for="s in sevArcs" :key="s.key" class="arc-g" :class="{ 'arc-hover': hoverSev === s.key }"
               @mouseenter="hoverSev = s.key" @mouseleave="hoverSev = null"
               @click="goIssues({ severity: s.severity })">
              <circle cx="100" cy="100" r="70" fill="none"
                      :stroke="s.color" :stroke-width="hoverSev === s.key ? 30 : 22"
                      :stroke-dasharray="s.dash" :stroke-dashoffset="s.offset"
                      transform="rotate(-90 100 100)" stroke-linecap="butt" />
            </g>
          </svg>
          <div class="donut-center">
            <div class="n">{{ fmt(sevTotal) }}</div>
            <div class="l">问题总数</div>
          </div>
        </div>
        <div class="legend">
          <div class="li clickable" v-for="s in sevItems" :key="s.key"
               :class="{ 'li-hover': hoverSev === s.key }"
               @mouseenter="hoverSev = s.key" @mouseleave="hoverSev = null"
               @click="goIssues({ severity: s.severity })">
            <span class="dot" :style="{ background: s.color }"></span>
            <span class="nm">{{ s.label }}</span>
            <span class="vl">{{ fmt(s.value) }}</span>
            <span class="pc">{{ pctText(s.value, sevTotal) }}</span>
          </div>
        </div>
      </div>

      <div class="chart-box">
        <h4>问题分类 TOP 6 <span class="hint" style="font-weight:400">（点击分类可穿透）</span></h4>
        <div class="bars" v-if="catItems.length">
          <!-- 悬停放大高亮，点击穿透到问题列表对应类别 -->
          <div class="bar clickable" v-for="(c, i) in catItems" :key="c.category"
               :title="'查看「' + c.category + '」类问题'"
               @click="goIssues({ category: c.category })">
            <div class="bl">
              <span :title="c.category">{{ c.category }}</span>
              <span>{{ fmt(c.cnt) }}</span>
            </div>
            <div class="bt"><i :style="{ width: barPct(c.cnt, catMax) + '%', background: CAT_COLORS[i % CAT_COLORS.length] }"></i></div>
          </div>
        </div>
        <div class="empty" v-else>暂无问题数据</div>
      </div>

      <div class="chart-box">
        <h4>问题收敛趋势</h4>
        <svg class="trend" viewBox="0 0 620 180" preserveAspectRatio="none" aria-hidden="true">
          <polygon v-if="trend.area" :points="trend.area" fill="var(--primary)" opacity=".08" />
          <polyline v-if="trend.poly" :points="trend.poly" fill="none" stroke="var(--primary)"
                    stroke-width="2.4" stroke-linejoin="round" stroke-linecap="round" />
          <template v-for="(p, i) in trend.pts" :key="'pt' + i">
            <circle :cx="p.x" :cy="p.y" r="3.5" fill="#fff" stroke="var(--primary)" stroke-width="2" />
            <text v-if="p.v > 0" class="tv" :x="p.x" :y="p.y - 10" font-size="10.5" text-anchor="middle">{{ p.v }}</text>
          </template>
        </svg>
        <div class="axis axis-x">
          <span v-for="(day, i) in trendDays" :key="'d' + i" v-show="i % 2 === 0" :style="{ left: axisLeft(i) }">{{ day }}</span>
        </div>
        <div class="hint" style="margin-top:8px">
          治理建议：<b>中危及以上必须修复</b>，低危可先不处理；当前中高危存量 {{ fmt(highMid) }} 项。
        </div>
      </div>
    </div>

    <!-- 最近扫描任务 -->
    <div class="card" style="margin-top:16px">
      <div class="card-head">
        <h3>最近扫描任务</h3>
        <el-button v-if="SHOW_TASKS_NAV" class="btn sm plain" size="small" @click="$router.push('/tasks')">查看全部</el-button>
      </div>
      <div class="table-wrap" style="margin-top:12px">
        <table class="table">
          <thead>
            <tr>
              <th>任务号</th><th>项目</th><th>仓库</th><th>类型</th><th>分支 / 提交</th>
              <th>状态</th><th>问题</th><th>完成时间</th><th class="ops">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in recent" :key="r.id">
              <td><span class="code-inline">{{ r.id }}</span></td>
              <td class="ell" :title="r.project">{{ r.project || '—' }}</td>
              <!-- add by ydlixd 20261209：仓库名称列（压缩包任务显示「—」） -->
              <td class="ell" :title="r.repoName || ''">{{ r.repoName || '—' }}</td>
              <td><span class="tag" :class="typeClass(r.scanType)">{{ typeLabel(r.scanType) }}</span></td>
              <td class="ell" :title="commitTitle(r)">{{ commitText(r) }}</td>
              <td><span class="tag" :class="statusClass(r.status)">{{ statusText(r.status) }}</span></td>
              <td>{{ r.findings ? fmt(r.findings) : '—' }}</td>
              <td class="hint">{{ r.finishedAt || r.createdAt || '—' }}</td>
              <td class="ops">
                <el-button link type="primary" size="small" @click="openTask(r)">分析</el-button>
              </td>
            </tr>
            <tr v-if="!recent.length">
              <td colspan="9" class="empty">暂无扫描任务，前往「扫描任务」新建一次扫描</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <div class="hint" style="text-align:center;margin:8px 0 16px">{{ appInfo.copyright }}　{{ appInfo.version }}</div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import request from '../utils/request'
import { appInfo } from '../config/app'
import { SHOW_TASKS_NAV } from '../config/features'
import { colorMode, applyMode } from '../utils/theme'

const router = useRouter()
const d = ref({})
const projects = ref([])
const loading = ref(false)
const filter = ref({ projectId: null, scanType: '' })
const rangeKey = ref('30')
// 深色由右上角「主题色 → 深色」统一控制，工作台大屏模式与之同步
const dark = computed(() => colorMode.value === 'dark')
const isFull = ref(false)
// 严重级别扇区悬停态（放大 + 图例联动）
const hoverSev = ref(null)

/* ------------------------------------------------------------------
 * 查询条件行的收起/展开（add by ydlixd 20261208）
 * 大屏模式（深色投屏）或浏览器全屏时，顶部「查询条件 + 操作按钮」整行默认收起，
 * 把首屏空间让给指标卡与图表；点面包屑右侧「展开查询与操作 ▾」可临时展开。
 * 退出大屏/全屏后自动恢复为常显，避免普通办公场景下多一次点击。
 * ------------------------------------------------------------------ */
const projectionMode = computed(() => dark.value || isFull.value)
/** null 表示跟随模式（投屏收起、普通展开）；true/false 为用户手动指定 */
const filterOverride = ref(null)
const filtersShown = computed(() =>
  filterOverride.value === null ? !projectionMode.value : filterOverride.value)
const toggleFilters = () => { filterOverride.value = !filtersShown.value }

/* ------------------------------------------------------------------
 * 自动刷新（add by ydlixd 20261208）
 * 支持 关闭 / 10 秒 / 30 秒 / 1 分钟 / 5 分钟 / 15 分钟；选择记入 localStorage。
 * 大屏模式（深色）与全屏模式不影响定时器，投屏时数据会持续自动更新；
 * 页面不可见（切到其他标签）时暂停倒计时与请求，回到前台立即补刷一次。
 * ------------------------------------------------------------------ */
const REFRESH_KEY = 'cpcm-dashboard-refresh'
const REFRESH_OPTIONS = [
  { label: '自动刷新：关闭', value: 0 },
  { label: '自动刷新：10 秒', value: 10 },
  { label: '自动刷新：30 秒', value: 30 },
  { label: '自动刷新：1 分钟', value: 60 },
  { label: '自动刷新：5 分钟', value: 300 },
  { label: '自动刷新：15 分钟', value: 900 }
]
// 未设置过时默认 30 秒；localStorage 里的 0 表示用户主动关闭，要保留
const rawSaved = localStorage.getItem(REFRESH_KEY)
const savedSec = rawSaved === null ? 30 : Number(rawSaved)
const refreshSec = ref(Number.isFinite(savedSec) && savedSec >= 0 ? savedSec : 30)
const refreshLabel = computed(() => {
  const o = REFRESH_OPTIONS.find(x => x.value === refreshSec.value)
  return o ? o.label.replace('自动刷新：', '') : refreshSec.value + ' 秒'
})
const lastRefresh = ref('')
// add by ydlixd 20261208：本次数据渲染时刻（每次刷新都会变，避免只看服务端串以为没刷新）
const dataUpdatedAt = ref('')
const countdown = ref(0)
let timer = null
let ticker = null

/* ---------------------------- 展示工具 ---------------------------- */
const fmt = (v) => (Number(v) || 0).toLocaleString('zh-CN')
const pctText = (v, total) => {
  const t = Number(total) || 0
  return t > 0 ? (100 * (Number(v) || 0) / t).toFixed(1) + '%' : '0.0%'
}
const barPct = (v, max) => Math.max(2, Math.round(100 * (Number(v) || 0) / (Number(max) || 1)))
const sevColor = (sev) => ({ 高: '#c0392b', 中: '#e6a23c', 低: '#2e75b6', 提示: '#909399' }[sev] || 'var(--primary)')
const statusText = (s) => ({ DONE: '已完成', RUNNING: '扫描中', FAILED: '失败', PENDING: '等待中' }[s] || s || '—')
const statusClass = (s) => ({ DONE: 'green', RUNNING: 'blue', FAILED: 'red', PENDING: 'gray' }[s] || 'gray')
const statusColor = (s) => ({ DONE: '#2e9e5b', RUNNING: '#2e75b6', FAILED: '#c0392b', PENDING: '#909399' }[s] || '#909399')

const CAT_COLORS = ['#c0392b', '#e6a23c', '#2c5282', '#2e75b6', '#2e9e5b', '#8e7cc3']

/* ---------------------------- 指标与图表 ---------------------------- */
const kpi = computed(() => d.value.kpi || {})
const recent = computed(() => (Array.isArray(d.value.recent) ? d.value.recent.slice(0, 5) : []))
const highMid = computed(() => (Number(kpi.value.high) || 0) + (Number(kpi.value.mid) || 0))
const waiting = computed(() => {
  const rows = Array.isArray(d.value.fixByStatus) ? d.value.fixByStatus : []
  const row = rows.find(x => x && x.status === 'READY')
  return row ? Number(row.cnt) || 0 : 0
})

/** 严重级别环形：按 kpi.high / mid / low 绘制，占比以问题总数为基数（提示级别留作灰色底环） */
const sevTotal = computed(() => Math.max(0, Number(kpi.value.findings) || 0))
// add by ydlixd 20261209：四个级别都可点击穿透，故补上提示级别与中文 severity
const sevItems = computed(() => {
  const tip = Number(sevMap.value['提示']) || Math.max(0, (Number(kpi.value.findings) || 0)
    - (Number(kpi.value.high) || 0) - (Number(kpi.value.mid) || 0) - (Number(kpi.value.low) || 0))
  return [
    { key: 'high', label: '高危', severity: '高', value: Number(kpi.value.high) || 0, color: '#c0392b' },
    { key: 'mid', label: '中危', severity: '中', value: Number(kpi.value.mid) || 0, color: '#e6a23c' },
    { key: 'low', label: '低危', severity: '低', value: Number(kpi.value.low) || 0, color: '#2e75b6' },
    { key: 'tip', label: '提示', severity: '提示', value: tip, color: '#909399' }
  ]
})
/** 后端 severity 分布（键是中文级别） */
const sevMap = computed(() => d.value.severity || {})
/** 审计率 = 已审计 / 问题总数 */
const auditRate = computed(() => {
  const t = Number(kpi.value.findings) || 0
  const a = Number(kpi.value.audited) || 0
  return t > 0 ? Math.round(a * 1000 / t) / 10 : 0
})
const sevArcs = computed(() => {
  const C = 2 * Math.PI * 70
  const total = sevTotal.value || 1
  let offset = 0
  return sevItems.value.map(s => {
    const len = Math.max(0, (s.value / total) * C)
    // severity 必须带上：饼图点击穿透时要用中文级别作为筛选条件
    const seg = { key: s.key, severity: s.severity, color: s.color,
      dash: `${len} ${Math.max(0, C - len)}`, offset: -offset }
    offset += len
    return seg
  })
})

const catItems = computed(() => (Array.isArray(d.value.topCategories) ? d.value.topCategories.slice(0, 6) : []))
const catMax = computed(() => Math.max(1, ...catItems.value.map(c => Number(c.cnt) || 0)))

const trendDays = computed(() => (Array.isArray(d.value.days) ? d.value.days : []))
const trend = computed(() => {
  const vals = (Array.isArray(d.value.dayFindings) ? d.value.dayFindings : []).map(v => Number(v) || 0)
  const w = 620, h = 180, pad = 26
  const n = Math.max(1, trendDays.value.length - 1)
  const max = Math.max(1, ...vals) * 1.18
  const pts = vals.map((v, i) => ({
    x: pad + (w - pad * 2) * i / n,
    y: h - pad - (v / max) * (h - pad * 2),
    v
  }))
  const poly = pts.map(p => p.x.toFixed(1) + ',' + p.y.toFixed(1)).join(' ')
  const area = pts.length ? `${pad},${h - pad} ${poly} ${w - pad},${h - pad}` : ''
  return { pts, poly, area }
})
const axisLeft = (i) => (100 * i / Math.max(1, trendDays.value.length - 1)).toFixed(2) + '%'

const projectRank = computed(() => (Array.isArray(d.value.projectRank) ? d.value.projectRank.slice(0, 8) : []))
const rankMax = computed(() => Math.max(1, ...projectRank.value.map(p => Number(p.findings) || 0)))
const topRules = computed(() => (Array.isArray(d.value.topRules) ? d.value.topRules.slice(0, 8) : []))
const ruleMax = computed(() => Math.max(1, ...topRules.value.map(r => Number(r.cnt) || 0)))

const sourceBars = computed(() => Object.entries(d.value.bySource || {}).map(([name, value]) => ({ name, value })))
const sourceMax = computed(() => Math.max(1, ...sourceBars.value.map(s => Number(s.value) || 0)))
const statusBars = computed(() => Object.entries(d.value.byStatus || {}).map(([name, value]) => ({ name, value })))
const statusMax = computed(() => Math.max(1, ...statusBars.value.map(s => Number(s.value) || 0)))

const rangeLabel = computed(() => ({ 30: '近 30 天', 7: '近 7 天', 90: '近 90 天', all: '全部' }[rangeKey.value] || '近 30 天'))
const scopeText = computed(() => rangeLabel.value)

/** 时间范围选择 → from 日期（含当天） */
const fromDate = () => {
  const k = rangeKey.value
  if (k === 'all') return ''
  const days = Number(k) || 30
  const d0 = new Date()
  d0.setDate(d0.getDate() - (days - 1))
  const p = (n) => String(n).padStart(2, '0')
  return `${d0.getFullYear()}-${p(d0.getMonth() + 1)}-${p(d0.getDate())}`
}

/* ---------------------------- 数据加载 ---------------------------- */
const load = async () => {
  if (loading.value) return          // 防重入：上一次请求未回来时跳过本轮，避免请求堆积
  loading.value = true
  try {
    const params = {
      projectId: filter.value.projectId || undefined,
      scanType: filter.value.scanType || undefined,
      from: fromDate() || undefined
    }
    // 加 _t 时间戳：即使经过代理/浏览器缓存层，也保证每次都是新数据
    d.value = (await request.get('/dashboard', { params: { ...params, _t: Date.now() } })) || {}
    // 记录最近一次成功刷新的时间，供页面显示（手动刷新与自动刷新都会更新）
    lastRefresh.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
    // 「更新时间」直接取本次刷新时刻：与后端返回的 generatedAt 一起存在时以本机渲染时刻为准，
    // 保证任何一次自动刷新都能在界面上看到时间变化
    const n = new Date()
    const p2 = (x) => String(x).padStart(2, '0')
    dataUpdatedAt.value = `${n.getFullYear()}-${p2(n.getMonth() + 1)}-${p2(n.getDate())} ` +
      `${p2(n.getHours())}:${p2(n.getMinutes())}:${p2(n.getSeconds())}`
    countdown.value = Number(refreshSec.value) || 0
  } catch (e) { ElMessage.error(e.message) } finally { loading.value = false }
}

const exportPdf = () => {
  const p = new URLSearchParams()
  if (filter.value.projectId) p.set('projectId', filter.value.projectId)
  if (filter.value.scanType) p.set('scanType', filter.value.scanType)
  if (fromDate()) p.set('from', fromDate())
  window.open('/api/dashboard/pdf?' + p.toString(), '_blank', 'noopener')
}

const typeLabel = (t) => {
  const KEY = { security: '安全扫描', code: '代码扫描', component: '组件扫描' }
  const list = String(t || 'code').split(',').filter(Boolean).map(k => KEY[k] || k)
  return list.length ? list.join(' + ') : '代码扫描'
}
const typeClass = (t) => {
  const s0 = String(t || 'code')
  if (s0.includes('code')) return 'blue'
  if (s0.includes('security')) return 'red'
  if (s0.includes('component')) return 'orange'
  return 'gray'
}
const shasText = (csv) => {
  const list = String(csv || '').split(',').filter(Boolean)
  if (!list.length) return ''
  const short = list.slice(0, 2).map(x => x.slice(0, 7))
  return short.join('、') + (list.length > 2 ? ' 等 ' + list.length + ' 个' : '')
}
const commitText = (r) => {
  const many = shasText(r.shas)
  if (many) return many
  if (r.branch) return r.branch
  return r.source === 'Git' ? '—' : '—'
}
const commitTitle = (r) => [r.branch, r.shas].filter(Boolean).join(' / ')

/** 全屏模式：进入浏览器全屏，便于投屏；退出时同步按钮状态 */
const toggleFull = () => {
  if (!document.fullscreenElement) {
    document.documentElement.requestFullscreen?.().then(() => { isFull.value = true }).catch(() => {
      isFull.value = false
      ElMessage.warning('当前浏览器不允许进入全屏，请用 F11')
    })
  } else {
    document.exitFullscreen?.().then(() => { isFull.value = false }).catch(() => { isFull.value = false })
  }
}
const onFullscreenChange = () => {
  isFull.value = !!document.fullscreenElement
  // 进入/退出全屏后回到该模式的默认展示（大屏/全屏收起，普通展开）
  filterOverride.value = null
}
const onVisibility = () => {
  if (document.visibilityState !== 'visible') return
  countdown.value = Number(refreshSec.value) || 0
  load()
}

const openTask = (row) => { if (row && row.id) router.push({ path: '/analysis', query: { task: row.id, from: 'dashboard' } }) }

/**
 * 穿透到「问题列表」（add by ydlixd 20261209）
 * q 支持：severity（高/中/低/提示）、category、auditStatus（audited/pending）
 * 工作台若选了项目，一并带上 projectId，保证穿透后的范围与当前统计一致。
 */
const goIssues = (q = {}) => {
  const query = {}
  if (filter.value.projectId) query.projectId = filter.value.projectId
  if (q.severity) query.severity = q.severity
  if (q.category) query.category = q.category
  if (q.auditStatus) query.auditStatus = q.auditStatus
  router.push({ path: '/issues', query })
}

/** 大屏模式：切换全局深色投屏版式（与右上角「主题色 → 深色」是同一状态），PDF 导出仍按浅色生成 */
const toggleDark = () => {
  const next = applyMode(colorMode.value === 'dark' ? 'light' : 'dark')
  filterOverride.value = null   // 进入/退出大屏时恢复默认展示状态
  ElMessage.success(next === 'dark' ? '已切换为大屏模式（深色），PDF 仍按浅色导出' : '已退出大屏模式（浅色）')
}

/** 依据当前设置重建轮询与倒计时 */
const startRefresh = () => {
  clearInterval(timer); timer = null
  clearInterval(ticker); ticker = null
  countdown.value = 0
  const sec = Number(refreshSec.value) || 0
  if (sec <= 0) return
  countdown.value = sec
  ticker = setInterval(() => {
    if (document.visibilityState !== 'visible') return
    countdown.value = countdown.value > 1 ? countdown.value - 1 : sec
  }, 1000)
  timer = setInterval(() => {
    if (document.visibilityState !== 'visible') return
    countdown.value = sec
    load()
  }, sec * 1000)
}
const onRefreshChange = (v) => {
  localStorage.setItem(REFRESH_KEY, String(v))
  startRefresh()
  ElMessage.success(v > 0 ? `已开启自动刷新：每 ${refreshLabel.value}` : '已关闭自动刷新')
}

onMounted(async () => {
  try { projects.value = await request.get('/projects') } catch (e) { /* ignore */ }
  await load()
  startRefresh()
  document.addEventListener('visibilitychange', onVisibility)
  document.addEventListener('fullscreenchange', onFullscreenChange)
})
onUnmounted(() => {
  clearInterval(timer); timer = null
  clearInterval(ticker); ticker = null
  document.removeEventListener('fullscreenchange', onFullscreenChange)
  document.removeEventListener('visibilitychange', onVisibility)
  // 深浅色由全局主题控制，离开工作台不改变外观
})
</script>

<style scoped>
/* add by ydlixd 20261208：查询条件折叠过渡与切换按钮 */
.filter-toggle { margin-left: 10px; }


/* add by ydlixd 20261209：工作台穿透交互（卡片 / 饼图 / 分类条） */
.stat.clickable { cursor: pointer; transition: transform .12s ease, box-shadow .12s ease; }
.stat.clickable:hover { transform: translateY(-2px); box-shadow: 0 6px 18px rgba(31, 78, 121, .12); }
.stat.clickable:hover .drill { opacity: 1; }
.stat .drill { font-size: 11px; color: var(--app-primary); opacity: 0; transition: opacity .12s ease; }
.stat .link { color: var(--app-primary); text-decoration: underline; cursor: pointer; }
.arc-g { cursor: pointer; transition: opacity .12s ease; }
/* 环心只做文字展示，不能挡住扇区的 hover/click（add by ydlixd 20261209） */
:deep(.donut-center), .donut-center { pointer-events: none; }
.arc-g circle { transition: stroke-width .12s ease; }
.legend .li.clickable { cursor: pointer; border-radius: 6px; padding: 2px 4px; transition: background .12s ease; }
.legend .li.li-hover { background: var(--el-color-primary-light-9); }
.bars .bar.clickable { cursor: pointer; transition: transform .12s ease; }
.bars .bar.clickable:hover { transform: scale(1.02); }
.bars .bar.clickable:hover .bl span:first-child { color: var(--app-primary); font-weight: 600; }

/* 环形图底色（深色模式跟随大屏配色） */
.donut .track { stroke: #eef2f7; }
.board-dark .donut .track { stroke: #16324c; }

/* 趋势图：X 轴标签按点的真实位置定位，保证与折线严格对齐 */
.axis-x { position: relative; display: block; height: 16px; padding: 0; margin-top: 2px; }
.axis-x span { position: absolute; top: 0; transform: translateX(-50%); white-space: nowrap; }
.board-dark .axis-x { color: #8fa6bf; }
.trend text.tv { fill: #6b7a8f; }
.board-dark .trend text.tv { fill: #8fa6bf; }

/* 最近任务表：行可点击 */
.clickable { cursor: pointer; }
.high-num { color: var(--danger); font-weight: 600; }
.board-dark .high-num { color: #ff7b72; }

/* 同级 el-button 由 .row 的 gap 控制间距，避免叠加 Element Plus 默认 margin */
.row :deep(.el-button + .el-button), .inline-form :deep(.el-button + .el-button) { margin-left: 0; }

/* 查询条件：三项固定一行，不换行 */
.nowrap-head { flex-wrap: nowrap; align-items: flex-end; }
.one-line { flex-wrap: nowrap; }
.one-line .field { margin-bottom: 0; }
@media (max-width: 1100px) {
  .nowrap-head { flex-wrap: wrap; }
  .one-line { flex-wrap: wrap; }
}

/* 大屏模式：最近扫描任务等区块内的任务号、标签、按钮也改为深色底 + 浅色字，避免整块白色 */
.board-dark .code-inline {
  background: #16324c;
  color: #cfe3ff;
  border: 1px solid #1f3b57;
}
.board-dark .tag { border-color: #1f3b57; color: #cbd5e1; background: #16324c; }
.board-dark .tag.blue { background: rgba(56, 189, 248, .16); color: #7dd3fc; border-color: rgba(56, 189, 248, .35); }
.board-dark .tag.green { background: rgba(52, 211, 153, .16); color: #6ee7b7; border-color: rgba(52, 211, 153, .35); }
.board-dark .tag.orange { background: rgba(251, 191, 36, .16); color: #fcd34d; border-color: rgba(251, 191, 36, .35); }
.board-dark .tag.red { background: rgba(248, 113, 113, .18); color: #fca5a5; border-color: rgba(248, 113, 113, .35); }
.board-dark .tag.gray { background: rgba(148, 163, 184, .18); color: #cbd5e1; border-color: rgba(148, 163, 184, .3); }
.board-dark :deep(.el-button) {
  background: #16324c;
  border-color: #1f3b57;
  color: #cfe3ff;
}
.board-dark :deep(.el-button:hover) {
  background: #1d4463;
  border-color: #2b5c82;
  color: #e6f2ff;
}
.board-dark :deep(.el-button--primary) {
  background: var(--primary);
  border-color: var(--primary);
  color: #fff;
}
.board-dark :deep(.el-button--primary.is-plain) {
  background: rgba(56, 189, 248, .14);
  border-color: #2b5c82;
  color: #7dd3fc;
}
.board-dark :deep(.el-button.is-text),
.board-dark :deep(.el-button.is-link) { background: transparent; border-color: transparent; }
.board-dark :deep(.el-input__wrapper),
.board-dark :deep(.el-select__wrapper) {
  background: #16324c;
  box-shadow: 0 0 0 1px #1f3b57 inset;
}
.board-dark :deep(.el-input__inner),
.board-dark :deep(.el-select__placeholder) { color: #cfe3ff; }
</style>
