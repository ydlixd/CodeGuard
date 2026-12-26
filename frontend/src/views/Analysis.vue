<template>
  <div>
    <!-- 面包屑 -->
    <div class="crumb">首页 / 任务记录 / <b>图形分析</b></div>

    <!-- 任务头：项目 + 类型 + 任务信息 + 报告操作 -->
    <div class="card">
      <div class="card-head">
        <div>
          <h3 style="margin:0 0 6px">
            {{ task.projectLabel || task.projectName || '—' }}
            <span class="tag" :class="typeClass(task.scanType)" style="margin-left:6px">{{ typeText(task.scanType) }}</span>
          </h3>
          <div class="hint">
            任务 <span class="code-inline">{{ task.id || taskId || '—' }}</span>
            <span v-if="task.gitBranch"> · {{ task.sourceType === 'svn' ? '路径' : '分支' }} <b>{{ task.gitBranch }}</b></span>
            <span v-if="shasText"> · {{ task.sourceType === 'svn' ? '版本' : '提交' }} {{ shasText }}</span>
            <span v-else-if="task.gitShortSha"> · {{ task.sourceType === 'svn' ? '版本' : '提交' }} <b>{{ task.gitShortSha }}</b><template v-if="task.gitCommitAuthor">（{{ task.gitCommitAuthor }}<template v-if="task.gitCommitDate"> {{ task.gitCommitDate }}</template>）</template></span>
            · {{ task.scanMode === 'online' ? '在线（AI 复核）' : '离线（本地规则）' }}
            · 第 {{ task.runNo || 1 }} 次
            · {{ task.startedAt || task.createdAt || '—' }}
            · 状态 <span class="tag" :class="statusClass(task.status)">{{ statusText(task.status) }}</span>
          </div>
        </div>
        <div class="row">
          <!-- add by ydlixd 20261208：返回按来源页跳转（扫描任务/任务记录/工作台…），不再固定回任务记录 -->
          <el-button @click="goBack">返回</el-button>
          <el-button :disabled="!taskId" @click="$router.push({ path: '/scan', query: { task: task.id || taskId, stay: '1' } })">扫描过程</el-button>
          <!-- add by ydlixd 20261209：Word/Excel 合并为「下载报告」，弹框自定义名称与类型（Word/Excel/PDF） -->
          <el-button type="primary" plain :disabled="!canDownload" @click="openDownload">⤓ 下载报告</el-button>
        </div>
      </div>
    </div>

    <!-- 错误 / 报告权限提示 -->
    <div v-if="loadError" class="banner warn">{{ loadError }}</div>
    <div v-else-if="loaded && !canDownload" class="banner info">{{ downloadHint }}</div>

    <!-- add by ydlixd 20261209：AI 复审汇总（图形分析页展示复审总数） -->
    <div v-if="task.aiReviewed" class="banner info" style="margin-top:10px">
      AI 复审：已复核 <b>{{ task.aiReviewed }}</b> 条中危及以上问题，确认 <b>{{ task.aiConfirmed || 0 }}</b> 条，
      疑似误报 <b>{{ task.aiFalsePositive || 0 }}</b> 条；问题清单与报告中已标注复核结论。
    </div>

    <!-- 五项指标 -->
    <!-- add by ydlixd 20261208：6 个指标卡（总数/高/中/低/提示/风险等级）固定一行展示 -->
    <div class="stats eight">
      <div class="stat">
        <div class="label">问题总数</div>
        <div class="value">{{ fmt(total) }}</div>
        <div class="sub">含提示级别</div>
      </div>
      <div class="stat">
        <div class="label">高危</div>
        <div class="value danger">{{ fmt(counts.high) }}</div>
        <div class="sub">占比 {{ highRatio }}% · 必须修复</div>
      </div>
      <div class="stat">
        <div class="label">中危</div>
        <div class="value" style="color:var(--warn)">{{ fmt(counts.mid) }}</div>
        <div class="sub">必须修复</div>
      </div>
      <div class="stat">
        <div class="label">低危</div>
        <div class="value small" style="color:var(--info)">{{ fmt(counts.low) }}</div>
        <div class="sub">可延后</div>
      </div>
      <!-- add by ydlixd 20261210：审计状态统计（待审计 / 已确认 / 已忽略），一个方框内展示三种状态；
           统计口径已排除「已忽略」的问题，此处展示复审造成的状态分布 -->
      <div class="stat audit-stat">
        <div class="label">审计状态</div>
        <div class="audit-row">
          <span class="audit-item"><i class="dot pending"></i>待审计 <b>{{ fmt(audit.pending) }}</b></span>
          <span class="audit-item"><i class="dot confirmed"></i>已确认 <b>{{ fmt(audit.confirmed) }}</b></span>
          <span class="audit-item"><i class="dot ignored"></i>已忽略 <b>{{ fmt(audit.ignored) }}</b></span>
        </div>
        <div class="sub">已忽略不计入统计</div>
      </div>
      <!-- add by ydlixd 20261208：提示级别也要统计展示（为 0 时同样显示） -->
      <div class="stat">
        <div class="label">提示</div>
        <div class="value small" style="color:var(--muted,#909399)">{{ fmt(counts.tip) }}</div>
        <div class="sub">优化建议 · 不阻断发版</div>
      </div>
      <!-- add by ydlixd 20261210：未使用代码总数（提示级、不参与技能规则扫描），点击查看明细 -->
      <div class="stat unused-stat" role="button" tabindex="0" title="点击查看未使用代码明细"
           @click="goUnused" @keyup.enter="goUnused">
        <div class="label">未使用代码</div>
        <div class="value small" style="color:#2e75b6">{{ fmt(unused.total) }}</div>
        <div class="sub">方法 {{ unused.methods }} · 字段 {{ unused.fields }} · 导入 {{ unused.imports }}</div>
      </div>
      <div class="stat">
        <div class="label">风险等级</div>
        <div class="value small" :style="{ color: riskColor }">{{ riskLevel }}</div>
        <div class="sub">中危及以上均须处置</div>
      </div>
    </div>

    <!-- 三张图：严重级别 / 问题分类 / 整改优先级 -->
    <div class="grid3">
      <div class="chart-box">
        <h4>严重级别</h4>
        <div class="donut-wrap">
          <svg class="donut" viewBox="0 0 200 200" aria-hidden="true">
            <circle class="track" cx="100" cy="100" r="70" fill="none" stroke-width="22" />
            <circle v-for="s in sevArcs" :key="s.key" cx="100" cy="100" r="70" fill="none"
                    :stroke="s.color" stroke-width="22" :stroke-dasharray="s.dash" :stroke-dashoffset="s.offset"
                    transform="rotate(-90 100 100)" stroke-linecap="butt" />
          </svg>
          <div class="donut-center">
            <div class="n">{{ fmt(total) }}</div>
            <div class="l">问题总数</div>
          </div>
        </div>
        <div class="legend">
          <div class="li" v-for="s in sevItems" :key="s.key">
            <span class="dot" :style="{ background: s.color }"></span>
            <span class="nm">{{ s.label }}</span>
            <span class="vl">{{ fmt(s.value) }}</span>
            <span class="pc">{{ pctText(s.value, total) }}</span>
          </div>
          <div class="empty" v-if="!total">暂无问题数据</div>
        </div>
      </div>

      <div class="chart-box">
        <h4>问题分类<span class="hint" style="font-weight:400;margin-left:8px">全部 {{ catTotal }} 类 · 合计 {{ fmt(catSum) }} 项</span></h4>
        <div class="bars scroll-bars" v-if="catItems.length">
          <div class="bar" v-for="(c, i) in catItems" :key="c.name">
            <div class="bl">
              <span :title="c.name">{{ c.name }}</span>
              <span>{{ fmt(c.value) }}</span>
            </div>
            <div class="bt"><i :style="{ width: barPct(c.value, catMax) + '%', background: CAT_COLORS[i % CAT_COLORS.length] }"></i></div>
          </div>
        </div>
        <div class="empty" v-else>暂无问题数据</div>
      </div>

      <div class="chart-box">
        <h4>整改优先级</h4>
        <div class="banner warn" style="font-size:12.5px">中危及以上必须修复；低危 / 提示可先不处理。</div>
        <div class="bars">
          <div class="bar" v-for="p in priorityItems" :key="p.name">
            <div class="bl"><span>{{ p.name }}</span><span>{{ fmt(p.value) }}</span></div>
            <div class="bt"><i :style="{ width: barPct(p.value, prioMax) + '%', background: p.color }"></i></div>
          </div>
        </div>
        <div class="hint" style="margin-top:8px">
          当前中高危存量 <b>{{ fmt(counts.high + counts.mid) }}</b> 项；组件类问题 {{ fmt(components.length) }} 项。
        </div>
      </div>
    </div>

    <!-- 组件扫描：组件漏洞清单 -->
    <div class="card" v-if="components.length" style="margin-top:16px">
      <div class="card-head">
        <h3>组件漏洞清单（{{ components.length }} 项）</h3>
        <span class="hint">依据本地离线组件漏洞库比对真实依赖树；含传递依赖</span>
      </div>
      <div class="table-wrap" style="margin-top:12px;max-height:460px">
        <table class="table">
          <thead>
            <tr>
              <th>级别</th><th>组件</th><th>当前版本</th><th>建议版本</th>
              <th>漏洞编号</th><th>漏洞详情</th><th>依赖路径</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(f, i) in components" :key="'c' + (f.id || i)" class="clickable" @click="openDetail(f)">
              <td><span class="tag" :class="sevClass(f.severity)">{{ f.severity || '—' }}</span></td>
              <td><b>{{ f.componentName }}</b></td>
              <td><span class="code-inline">{{ f.componentVersion || '—' }}</span></td>
              <td class="fix-ver">{{ f.fixVersion || '—' }}</td>
              <td><span class="tag line">{{ f.cveId || '—' }}</span></td>
              <td class="ell hint" :title="f.description || ''">{{ f.description || '—' }}</td>
              <td class="ell hint" :title="depPath(f)">{{ depPath(f) || '—' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="hint" style="margin-top:10px">
        说明：组件版本与 CVE 依据本地离线漏洞库（NVD 基线快照）比对，传递依赖来自 package-lock.json / mvn -o dependency:tree；
        命中表示版本落在已知问题区间，是否可利用需结合实际调用路径评估。
      </div>
    </div>

    <!-- 问题明细 -->
    <div class="card" style="margin-top:16px">
      <div class="card-head">
        <h3>问题明细（{{ findingsTotal }} 条）</h3>
        <div class="row">
          <el-button v-for="t in sevTabs" :key="t.key" size="small"
                     :type="sevFilter === t.key ? 'primary' : 'default'" @click="sevFilter = t.key">
            {{ t.label }}
          </el-button>
        </div>
      </div>
      <div class="table-wrap" style="margin-top:12px">
        <table class="table">
          <thead>
            <tr><th>编号</th><th>级别</th><th>问题标题</th><th>类别</th><th>文件</th><th class="ops">操作</th></tr>
          </thead>
          <tbody>
            <tr v-for="(f, i) in pagedFindings" :key="'f' + (f.id || i)" class="clickable" @click="openDetail(f)">
              <td><span class="code-inline">{{ f.ruleId || f.skillId || '—' }}</span></td>
              <td><span class="tag" :class="sevClass(f.severity)">{{ f.severity || '—' }}</span></td>
              <td class="ell" :title="f.title || ''">{{ f.title || '—' }}</td>
              <td><span class="tag gray">{{ f.category || '—' }}</span></td>
              <td class="ell hint" :title="findingPath(f)">{{ findingPath(f) }}</td>
              <td class="ops" @click.stop>
                <el-button link type="primary" size="small" @click="openDetail(f)">详情</el-button>
              </td>
            </tr>
            <tr v-if="!pagedFindings.length">
              <td colspan="6" class="empty">该级别没有问题</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="pager" v-if="findingsTotal">
        <el-pagination background layout="total, sizes, prev, pager, next, jumper"
                       :total="findingsTotal" :current-page="page" :page-size="pageSize"
                       :page-sizes="[20, 50, 100]"
                       @current-change="onPageChange" @size-change="onSizeChange" />
      </div>
    </div>

    <!-- 问题详情 -->
    <el-dialog v-model="detailVisible" :title="detailTitle" width="900px" top="6vh" append-to-body>
      <div v-loading="detailLoading" v-if="detail">
        <div class="kv">
          <div class="k">级别</div>
          <div><span class="tag" :class="sevClass(detail.severity)">{{ detail.severity || '—' }}</span></div>
          <div class="k">类别</div>
          <div>{{ detail.category || '—' }}　<span class="tag gray">{{ detail.side || '后端' }}</span></div>
          <div class="k">问题标题</div>
          <div><b>{{ detail.title || '—' }}</b></div>
          <template v-if="detail.componentName">
            <div class="k">组件</div>
            <div><b>{{ detail.componentName }}</b></div>
            <div class="k">当前版本</div>
            <div><span class="code-inline">{{ detail.componentVersion || '—' }}</span></div>
            <div class="k">建议版本</div>
            <div class="fix-ver">{{ detail.fixVersion || '—' }}</div>
            <div class="k">漏洞编号</div>
            <div>{{ detail.cveId || '—' }}</div>
          </template>
          <div class="k">位置</div>
          <div class="code-inline">{{ findingPath(detail) }}</div>
          <div class="k">依据</div>
          <div class="hint">{{ detail.basis || '—' }}</div>
        </div>
        <div class="divider"></div>
        <div v-if="detail.description" style="margin-bottom:12px">
          <b style="font-size:13px">漏洞详情</b>
          <div class="hint" style="margin-top:6px">{{ detail.description }}</div>
        </div>
        <div style="margin-bottom:12px">
          <b style="font-size:13px">证据</b>
          <pre class="diff" style="margin-top:6px">{{ detail.evidence || detail.snippet || '—' }}</pre>
        </div>
        <div v-if="detail.snippet && detail.snippet !== detail.evidence" style="margin-bottom:12px">
          <b style="font-size:13px">代码片段</b>
          <pre class="diff" style="margin-top:6px">{{ detail.snippet }}</pre>
        </div>
        <div>
          <b style="font-size:13px">整改建议</b>
          <div class="banner ok" style="margin:6px 0 0">{{ detail.remediation || '—' }}</div>
        </div>
      </div>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <!-- add by ydlixd 20261209：下载报告弹框（名称 + 类型 Word/Excel/PDF，模板不变）。
         :lock-scroll="false" 避免 Element Plus 锁滚动时给 body 加 padding 导致整页抖动。 -->
    <el-dialog v-model="downloadDialog" title="下载报告" width="560px" align-center append-to-body
               :lock-scroll="false" :close-on-click-modal="false">
      <el-form label-width="86px" @submit.prevent>
        <el-form-item label="报告名称">
          <el-input v-model="downloadName" maxlength="80" show-word-limit
                    :placeholder="defaultReportName" @keyup.enter="doDownload" />
        </el-form-item>
        <el-form-item label="文件类型">
          <el-radio-group v-model="downloadType">
            <el-radio value="docx">Word（.docx）</el-radio>
            <el-radio value="xlsx">Excel（.xlsx）</el-radio>
            <el-radio value="pdf">PDF（.pdf）</el-radio>
          </el-radio-group>
        </el-form-item>
        <!-- add by ydlixd 20261209：按问题级别 / 分类筛选导出，多选，留空为全部 -->
        <el-form-item label="问题级别">
          <el-select v-model="downloadSeverities" multiple collapse-tags clearable
                     placeholder="全部级别" style="width:100%">
            <el-option v-for="(n, k) in facets.severities" :key="k" :label="k + '（' + n + '）'" :value="k" />
          </el-select>
        </el-form-item>
        <el-form-item label="问题分类">
          <el-select v-model="downloadCategories" multiple collapse-tags filterable clearable
                     placeholder="全部分类" style="width:100%">
            <el-option v-for="(n, k) in facets.categories" :key="k" :label="k + '（' + n + '）'" :value="k" />
          </el-select>
        </el-form-item>
        <div class="hint" style="padding-left:86px">
          报告模板与系统默认报告一致{{ downloadType === 'pdf' ? '；PDF 由同一份报告渲染，首次生成可能需要几秒。' : '。' }}
        </div>
      </el-form>
      <template #footer>
        <el-button @click="downloadDialog = false">取消</el-button>
        <el-button type="primary" :loading="downloading" @click="doDownload">下载</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import request from '../utils/request'
import { useUserStore } from '../stores/user'

const route = useRoute()
const router = useRouter()
const store = useUserStore()

/** 任务号只接受服务端生成格式，避免把 URL 参数直接拼进请求地址。 */
const taskId = computed(() => {
  const v = route.query.task
  return typeof v === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(v) ? v : ''
})
const task = ref({})
const a = ref({})
const findings = ref([])
const loadError = ref('')
const loaded = ref(false)
const sevFilter = ref('all')
const detail = ref(null)
const detailVisible = ref(false)
const page = ref(1)
const pageSize = ref(20)
// add by ydlixd 20261208：明细改为服务端分页，总数由接口返回
const findingsTotal = ref(0)

const fmt = (v) => (Number(v) || 0).toLocaleString('zh-CN')
const pctText = (v, total) => {
  const t = Number(total) || 0
  return t > 0 ? (100 * (Number(v) || 0) / t).toFixed(1) + '%' : '0.0%'
}
const barPct = (v, max) => Math.max(2, Math.round(100 * (Number(v) || 0) / (Number(max) || 1)))
const CAT_COLORS = ['#e6a23c', '#c0392b', '#2c5282', '#2e75b6', '#2e9e5b', '#8e7cc3']

const statusText = (s) => ({ PENDING: '等待中', RUNNING: '扫描中', DONE: '已完成', FAILED: '失败' }[s] || s || '—')
const statusClass = (s) => ({ DONE: 'green', RUNNING: 'blue', FAILED: 'red', PENDING: 'gray' }[s] || 'gray')
const typeText = (t) => {
  const KEY = { security: '安全扫描', code: '代码扫描', component: '组件扫描' }
  const list = String(t || 'code').split(',').filter(Boolean).map(k => KEY[k] || k)
  return list.length ? list.join(' + ') : '代码扫描'
}
const typeClass = (t) => {
  const s = String(t || 'code')
  if (s.includes('code')) return 'blue'
  if (s.includes('security')) return 'red'
  if (s.includes('component')) return 'orange'
  return 'gray'
}
const sevClass = (s) => ({ 高: 'red', 中: 'orange', 低: 'blue', 提示: 'gray' }[s] || 'gray')
const findingPath = (f) => (f && f.filePath ? f.filePath + (f.lineNo ? ':' + f.lineNo : '') : '—')
// 服务端已在 analytics 里解析好依赖路径（depPath），前端不再解析 evidence
const depPath = (row) => (row && (row.depPath || row.filePath)) || ''
const shasText = computed(() => {
  const raw = task.value.gitShas || ''
  const list = raw.split(',').map(s => s.trim()).filter(Boolean)
  if (!list.length) return ''
  const short = list.map(s => (s.length > 8 ? s.slice(0, 8) : s))
  return short.slice(0, 3).join('、') + (short.length > 3 ? ' 等 ' + short.length + ' 个提交' : '')
})

/* ---------------------------- 报告与修复 ---------------------------- */
const canDownload = computed(() => task.value.status === 'DONE' && store.has('report:download'))
const downloadHint = computed(() => (task.value.status && task.value.status !== 'DONE'
  ? '任务尚未完成，报告生成后即可下载。'
  : '当前账号无报告下载权限（report:download），请联系管理员分配。'))

/* add by ydlixd 20261209：下载报告弹框（名称 + 类型），合并原来的 Word/Excel 两个按钮 */
const downloadDialog = ref(false)
const downloadName = ref('')
const downloadType = ref('docx')
const downloading = ref(false)
const downloadSeverities = ref([])
const downloadCategories = ref([])
const facets = ref({ severities: {}, categories: {} })
const defaultReportName = computed(() => {
  const p = task.value.projectName || task.value.projectLabel || '代码审计'
  return p + '_代码审计报告'
})
const openDownload = async () => {
  downloadName.value = defaultReportName.value
  downloadType.value = 'docx'
  downloadSeverities.value = []
  downloadCategories.value = []
  downloadDialog.value = true
  // 级别 / 分类选项按任务实际命中项加载
  try {
    if (taskId.value) facets.value = await request.get('/tasks/' + taskId.value + '/finding-facets')
  } catch (e) { /* 拉取失败不影响导出 */ }
}
const doDownload = () => {
  const id = taskId.value
  if (!id) return
  const name = (downloadName.value || '').trim() || defaultReportName.value
  const qs = ['name=' + encodeURIComponent(name)]
  if (downloadSeverities.value.length) qs.push('severities=' + encodeURIComponent(downloadSeverities.value.join(',')))
  if (downloadCategories.value.length) qs.push('categories=' + encodeURIComponent(downloadCategories.value.join(',')))
  const url = (downloadType.value === 'pdf'
    ? '/api/report/' + id + '/pdf?'
    : '/api/report/' + id + '/' + downloadType.value + '?') + qs.join('&')
  downloading.value = true
  // 用隐藏 a 标签触发下载：不打开新窗口，也不会引起页面重排/抖动
  const a = document.createElement('a')
  a.href = url
  a.rel = 'noopener'
  a.style.display = 'none'
  document.body.appendChild(a)
  a.click()
  setTimeout(() => {
    a.remove()
    downloading.value = false
    downloadDialog.value = false
  }, 700)
}

/* ---------------------------- 统计与图表 ---------------------------- */
// add by ydlixd 20261208：统计口径必须是「整个任务」，不能用当前分页的 20 条。
// 后端 /analytics 的 severity 已包含 高/中/低/提示 四个键（缺省为 0），这里直接取用。
const total = computed(() => {
  const t = Number(a.value && a.value.total)
  if (Number.isFinite(t) && t > 0) return t
  return Number(findingsTotal.value || findings.value.length || 0)
})
const counts = computed(() => {
  const m = (a.value && a.value.severity) || {}
  return {
    high: Number(m['高'] || 0),
    mid: Number(m['中'] || 0),
    low: Number(m['低'] || 0),
    tip: Number(m['提示'] || 0)
  }
})
const highRatio = computed(() => (a.value.highRatio != null
  ? a.value.highRatio
  : (total.value ? (Math.round(counts.value.high * 1000 / total.value) / 10) : 0)))

// add by ydlixd 20261210：审计状态分布（待审计/已确认/已忽略），由后端 /analytics 的 audit 字段提供
const audit = computed(() => {
  const x = (a.value && a.value.audit) || {}
  return {
    pending: Number(x.pending || 0),
    confirmed: Number(x.confirmed || 0),
    ignored: Number(x.ignored || 0)
  }
})

// add by ydlixd 20261210：未使用代码总数（提示级、不参与技能规则扫描），由后端 /analytics 的 unused 字段提供
const unused = computed(() => {
  const u = (a.value && a.value.unused) || {}
  return {
    total: Number(u.total || 0),
    methods: Number(u.methods || 0),
    fields: Number(u.fields || 0),
    imports: Number(u.imports || 0),
    classes: Number(u.classes || 0)
  }
})
/** 点击「未使用代码」卡片 → 问题列表按类别筛选 */
const goUnused = () => {
  const query = { category: '未使用代码' }
  if (taskId.value) query.taskId = taskId.value
  router.push({ path: '/issues', query })
}

// 四个级别恒定展示（数量为 0 也显示，避免"提示级别不见了"的误解）
const sevItems = computed(() => [
  { key: 'high', label: '高危', value: counts.value.high, color: '#c0392b' },
  { key: 'mid', label: '中危', value: counts.value.mid, color: '#e6a23c' },
  { key: 'low', label: '低危', value: counts.value.low, color: '#2e75b6' },
  { key: 'tip', label: '提示', value: counts.value.tip, color: '#909399' }
])
const sevArcs = computed(() => {
  const C = 2 * Math.PI * 70
  const base = total.value || 1
  let offset = 0
  return sevItems.value.map(s => {
    const len = Math.max(0, (s.value / base) * C)
    const seg = { key: s.key, color: s.color, dash: `${len} ${Math.max(0, C - len)}`, offset: -offset }
    offset += len
    return seg
  })
})

/**
 * add by ydlixd 20261208：问题分类必须统计「整个任务的全部类别」。
 * 原来从当前分页的 20 条明细里数、还 slice(0,6)，类别会被截断、数字也偏小；
 * 现在直接取后端 /analytics 的 category（已按数量降序，覆盖全部类别）。
 */
const catItems = computed(() => {
  const src = (a.value && a.value.category) || []
  const items = src.map(c => ({ name: c.name || '未分类', value: Number(c.count) || 0 }))
  return items.filter(c => c.value > 0)
})
const catTotal = computed(() => Number((a.value && a.value.categoryTotal) || catItems.value.length))
const catSum = computed(() => catItems.value.reduce((n, c) => n + c.value, 0))
const catMax = computed(() => Math.max(1, ...catItems.value.map(c => c.value)))

const priorityItems = computed(() => [
  { name: 'P0 高危及凭据泄露（1 周内）', value: counts.value.high, color: '#c0392b' },
  { name: 'P1 中危（本迭代）', value: counts.value.mid, color: '#e6a23c' },
  { name: 'P2 低危（可延后）', value: counts.value.low, color: '#2e75b6' },
  { name: 'P3 提示（随版本优化）', value: counts.value.tip, color: '#909399' }
])
const prioMax = computed(() => Math.max(1, ...priorityItems.value.map(p => p.value)))

const riskLevel = computed(() => a.value.riskLevel || (counts.value.high >= 5 ? '高风险' : (counts.value.high > 0 ? '中风险' : '低风险')))
const riskColor = computed(() => (riskLevel.value === '高风险' ? 'var(--danger)' : (riskLevel.value === '中风险' ? 'var(--warn)' : 'var(--ok)')))

/* ---------------------------- 明细与详情 ---------------------------- */
// add by ydlixd 20261208：组件清单由 /analytics 一并返回，不必为了拿组件而下载全量明细
const components = computed(() => (a.value && a.value.components) || [])
// 四个级别标签固定展示，数量为 0 也可点（列表显示空态）
const sevTabs = computed(() => [
  { key: 'all', label: '全部' },
  { key: '高', label: '高危' },
  { key: '中', label: '中危' },
  { key: '低', label: '低危' },
  { key: '提示', label: '提示' }
])
// add by ydlixd 20261208：服务端分页——当前页数据即 findings，总数用 findingsTotal
const filteredFindings = computed(() => findings.value)
const pagedFindings = computed(() => findings.value)
const onPageChange = (p) => { page.value = p; loadFindings() }
const onSizeChange = (n) => { pageSize.value = n; page.value = 1; loadFindings() }

watch(sevFilter, () => { page.value = 1; loadFindings() })

const detailTitle = computed(() => '问题详情　' + (detail.value && detail.value.ruleId ? detail.value.ruleId : ''))
const detailLoading = ref(false)
/**
 * add by ydlixd 20261208：列表只带短字段，点开时再按需拉取完整详情
 * （描述/证据/代码片段/整改建议），既保证详情完整又不拖慢列表加载。
 */
const openDetail = async (f) => {
  detail.value = f || null
  detailVisible.value = true
  if (!f || !f.id) return
  detailLoading.value = true
  try {
    const d = await request.get('/issues/' + f.id)
    if (detail.value && detail.value.id === f.id && d && d.issue) detail.value = d.issue
  } catch (e) {
    /* 拉取失败时保留列表行的基础信息，不阻断查看 */
  } finally {
    detailLoading.value = false
  }
}

/* ---------------------------- 加载 ---------------------------- */
/* ---------------------------- 返回来源页 ----------------------------
 * add by ydlixd 20261208：从哪个页面点「分析」进来，返回就回哪个页面。
 *   from=scan        → 扫描任务（带回 task 参数，继续看扫描过程）
 *   from=tasks       → 任务记录列表
 *   from=dashboard   → 工作台
 *   from=fix         → 修复复核（会重定向到任务记录）
 *   from=preview     → 报告预览（回上一页即可）
 * 没有来源标记（直接粘贴链接等）时：有浏览历史就返回上一页，否则回任务记录。
 * ------------------------------------------------------------------ */
const FROM_MAP = { tasks: '/tasks', dashboard: '/dashboard', issues: '/issues', fix: '/fix' }
const goBack = () => {
  const from = String(route.query.from || '')
  const fromTask = String(route.query.fromTask || '')
  if (from === 'scan') {
    // 回到扫描任务列表即可；若带上 task 参数，Scan.vue 会因“已完成任务自动跳分析”而弹回来
    router.push('/scan')
    return
  }
  if (from === 'preview') {
    router.back()
    return
  }
  if (FROM_MAP[from]) {
    router.push(FROM_MAP[from])
    return
  }
  // 无来源标记：优先浏览器历史，其次回任务记录
  if (window.history.state && window.history.state.back) router.back()
  else router.push('/tasks')
}

let loadToken = 0

/** 明细分页加载：只拉当前页（服务端已裁剪字段），切换级别/页码时单独调用 */
const loadFindings = async () => {
  const id = taskId.value
  if (!id) return
  const token = loadToken
  try {
    const fs = await request.get('/findings/' + id, {
      params: { page: page.value, size: pageSize.value, severity: sevFilter.value }
    })
    if (token !== loadToken) return
    findings.value = (fs && fs.findings) || []
    findingsTotal.value = (fs && fs.total) || 0
  } catch (e) {
    if (token !== loadToken) return
    findings.value = []
    findingsTotal.value = 0
  }
}

const load = async () => {
  // 切换任务时先清空，避免上一任务的统计/清单残留在当前页面
  const id = taskId.value
  const token = ++loadToken
  task.value = {}; a.value = {}; findings.value = []; findingsTotal.value = 0; loadError.value = ''
  loaded.value = false; sevFilter.value = 'all'; page.value = 1
  detail.value = null; detailVisible.value = false
  if (!id) { loadError.value = '缺少任务参数，请从「任务记录」进入'; return }
  try {
    // 统计与任务信息并行；明细单独按页拉取（大任务不再一次性下载数 MB）
    const [t, analytics] = await Promise.all([
      request.get('/tasks/' + id),
      request.get('/tasks/' + id + '/analytics')
    ])
    if (token !== loadToken) return
    task.value = t || {}
    a.value = analytics || {}
    loaded.value = true
    await loadFindings()
  } catch (e) {
    if (token !== loadToken) return
    loadError.value = (e && e.message) || '加载任务分析失败'
  }
}

// 同一路由只改 query 时组件会被复用，必须监听参数变化重新加载
watch(() => route.query.task, load, { immediate: true })
</script>

<style scoped>
/* add by ydlixd 20261208：问题分类展示全部类别，超出高度时内部滚动 */
.scroll-bars { max-height: 268px; overflow-y: auto; padding-right: 4px; }
.scroll-bars::-webkit-scrollbar { width: 8px; }
.scroll-bars::-webkit-scrollbar-thumb { background: #dfe6ef; border-radius: 4px; }
/* add by ydlixd 20261208：指标卡一行展示（6 列等宽，数值与说明不折行） */
.stats.eight { grid-template-columns: repeat(8, minmax(0, 1fr)); gap: 12px; margin-bottom: 16px; }
/* add by ydlixd 20261210：审计状态卡片（低危后新增一列，共 7 列）；未使用代码卡片再做一列，共 8 列 */
.stats.eight { grid-template-columns: repeat(8, minmax(0, 1fr)); }
/* add by ydlixd 20261210：未使用代码卡片可点击跳转问题列表 */
.unused-stat { cursor: pointer; transition: border-color .15s, box-shadow .15s; }
.unused-stat:hover { border-color: #c6d2e1; box-shadow: 0 2px 10px rgba(30, 58, 95, .08); }
.audit-stat .audit-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-top: 2px; }
.audit-stat .audit-item { display: inline-flex; align-items: center; gap: 4px; font-size: 12px; color: var(--text-2, #6b7a8f); white-space: nowrap; }
.audit-stat .audit-item b { font-size: 15px; color: var(--text, #22303f); }
.audit-stat .dot { width: 7px; height: 7px; border-radius: 50%; display: inline-block; }
.audit-stat .dot.pending { background: #2e75b6; }
.audit-stat .dot.confirmed { background: #2e9e5b; }
.audit-stat .dot.ignored { background: #b0b8c4; }
.stats.eight .stat { padding: 14px 14px; min-width: 0; }
.stats.eight .stat .label { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; margin-bottom: 6px; }
.stats.eight .stat .value { white-space: nowrap; font-size: 26px; }
.stats.eight .stat .value.small { font-size: 19px; }
.stats.eight .stat .sub { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; margin-top: 4px; }
/* 窄屏（<1180px）才退化为两行，避免数字被压得看不清 */
@media (max-width: 1180px) {
  .stats.eight { grid-template-columns: repeat(4, minmax(0, 1fr)); }
}
.pager { display: flex; justify-content: flex-end; margin-top: 14px; }

/* 环形图底色 */
.donut .track { stroke: #eef2f7; }

/* 建议版本统一用通过色 */
.fix-ver { color: var(--ok); font-weight: 600; }

/* 表格行可点击查看详情 */
.clickable { cursor: pointer; }

/* 同级 el-button 由 .row 的 gap 控制间距，避免叠加 Element Plus 默认 margin */
.row :deep(.el-button + .el-button) { margin-left: 0; }

/* 优先级卡片内的 banner 需要留出下方间距 */
.chart-box .banner { margin: 0 0 12px; }
</style>
