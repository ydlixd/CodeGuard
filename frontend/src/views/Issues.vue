<template>
  <div>
    <div class="crumb">
      首页 / <b>问题列表</b>
      <!-- add by ydlixd 20261209：从工作台穿透进来时提示当前筛选 -->
      <span v-if="fromDrill && drillText" class="drill-tip">
        已按工作台筛选：{{ drillText }}
        <el-button link type="primary" size="small" @click="clearDrill">清除</el-button>
      </span>
    </div>

    <!-- 统计 -->
    <div class="stats">
      <div class="stat">
        <div class="label">问题总数</div>
        <div class="value">{{ fmt(s.total) }}</div>
        <div class="sub">当前筛选范围</div>
      </div>
      <div class="stat">
        <div class="label">待审计</div>
        <div class="value">{{ fmt(s.byStatus?.PENDING) }}</div>
        <div class="sub">未处理</div>
      </div>
      <div class="stat">
        <div class="label">已确认</div>
        <div class="value ok">{{ fmt(s.byStatus?.CONFIRMED) }}</div>
        <div class="sub">确认为真实问题</div>
      </div>
      <div class="stat">
        <div class="label">已忽略</div>
        <div class="value">{{ fmt(s.byStatus?.IGNORED) }}</div>
        <div class="sub">误报或暂不处理</div>
      </div>
      <div class="stat">
        <div class="label">高危</div>
        <div class="value danger">{{ fmt(s.bySeverity?.高) }}</div>
        <div class="sub">须 1 周内处置</div>
      </div>
      <div class="stat">
        <div class="label">中危</div>
        <div class="value" style="color:var(--warn)">{{ fmt(s.bySeverity?.中) }}</div>
        <div class="sub">须修复</div>
      </div>
    </div>

    <!-- 查询条件 -->
    <div class="card">
      <div class="card-head">
        <div class="inline-form">
          <div class="field">
            <label>项目</label>
            <el-select v-model="filter.projectId" placeholder="全部项目" clearable style="width:180px" @change="onProjectChange">
              <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
            </el-select>
          </div>
          <div class="field">
            <label>任务</label>
            <el-select v-model="filter.taskId" placeholder="全部任务" clearable filterable style="width:230px" @change="search">
              <el-option v-for="t in taskOptions" :key="t.id" :label="t.label" :value="t.id" />
            </el-select>
          </div>
          <div class="field">
            <label>级别</label>
            <el-select v-model="filter.severity" placeholder="全部级别" clearable style="width:120px" @change="search">
              <el-option label="高" value="高" />
              <el-option label="中" value="中" />
              <el-option label="低" value="低" />
              <el-option label="提示" value="提示" />
            </el-select>
          </div>
          <div class="field">
            <!-- add by ydlixd 20261208：新增类别筛选，选项来自当前项目/任务范围内的实际类别 -->
            <label>类别</label>
            <el-select v-model="filter.category" placeholder="全部类别" clearable filterable
                       style="width:160px" @change="search">
              <el-option v-for="c in categoryOptions" :key="c.category"
                         :label="c.category + '（' + c.count + '）'" :value="c.category" />
            </el-select>
          </div>
          <div class="field">
            <label>审计状态</label>
            <el-select v-model="filter.auditStatus" placeholder="全部状态" clearable style="width:130px" @change="search">
              <el-option label="待审计" value="PENDING" />
              <el-option label="已确认" value="CONFIRMED" />
              <el-option label="已忽略" value="IGNORED" />
            </el-select>
          </div>
          <div class="field">
            <label>关键字</label>
            <el-input v-model="filter.keyword" placeholder="标题 / 文件 / 规则" clearable style="width:200px"
                      @keyup.enter="search" @clear="search" />
          </div>
          <el-button type="primary" :loading="loading" @click="search">查询</el-button>
          <el-button @click="reset">重置</el-button>
        </div>
      </div>
    </div>

    <!-- 列表 -->
    <div class="card">
      <div class="card-head">
        <h3 style="margin:0">扫描问题（{{ total }} 条）</h3>
        <div class="row" v-if="canAudit">
          <span class="hint">已选 {{ selected.length }} 条</span>
          <el-button size="small" type="success" :disabled="!selected.length" :loading="auditing" @click="batchAudit('CONFIRMED')">批量确认</el-button>
          <el-button size="small" type="warning" plain :disabled="!selected.length" :loading="auditing" @click="batchAudit('IGNORED')">批量忽略</el-button>
          <el-button size="small" :disabled="!selected.length" :loading="auditing" @click="batchAudit('PENDING')">重置为待审计</el-button>
        </div>
      </div>

      <el-table :data="rows" size="small" style="margin-top:12px" v-loading="loading" row-key="id"
                :header-cell-style="{ background: '#f7f9fc', color: '#6b7a8f', fontWeight: 600 }"
                @selection-change="onSelect">
        <el-table-column type="selection" width="44" reserve-selection />
        <el-table-column label="级别" width="80">
          <template #default="{ row }"><span class="tag" :class="sevClass(row.severity)">{{ row.severity || '—' }}</span></template>
        </el-table-column>
        <el-table-column label="规则" width="130">
          <template #default="{ row }"><span class="code-inline">{{ row.ruleId || row.skillId || '—' }}</span></template>
        </el-table-column>
        <el-table-column label="问题" min-width="240" show-overflow-tooltip>
          <template #default="{ row }">{{ row.title || '—' }}</template>
        </el-table-column>
        <el-table-column label="类别" width="120" show-overflow-tooltip>
          <template #default="{ row }">{{ row.category || '—' }}</template>
        </el-table-column>
        <el-table-column label="项目" width="140" show-overflow-tooltip>
          <template #default="{ row }">{{ row.projectName || '—' }}</template>
        </el-table-column>
        <el-table-column label="文件" min-width="240" show-overflow-tooltip>
          <template #default="{ row }"><span class="hint">{{ pathOf(row) }}</span></template>
        </el-table-column>
        <el-table-column label="任务号" width="185">
          <template #default="{ row }"><span class="code-inline">{{ row.taskId }}</span></template>
        </el-table-column>
        <!-- add by ydlixd 20261209：AI 复审结论列 -->
        <el-table-column label="AI 复审" width="104" fixed="right">
          <template #default="{ row }">
            <el-tooltip v-if="row.aiVerdict" :content="row.aiReason || 'AI 复审结论'" placement="top">
              <span class="tag" :class="row.aiVerdict === 'CONFIRMED' ? 'orange' : 'gray'">
                {{ row.aiVerdict === 'CONFIRMED' ? '确认存在' : '疑似误报' }}
              </span>
            </el-tooltip>
            <span v-else class="hint">未复审</span>
          </template>
        </el-table-column>
        <!-- add by ydlixd 20261209：审计状态列固定到右侧并加宽。
             原实现该列不固定，表格列总宽超出容器出现横向滚动时，它会被右侧固定的「操作」列压住，
             界面表现为「审计状态」显示不全；固定后与操作列一起常驻右侧。 -->
        <el-table-column label="审计状态" width="110" fixed="right">
          <template #default="{ row }">
            <span class="tag" :class="auditClass(row.auditStatus)">{{ auditText(row.auditStatus) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <div class="empty">没有符合条件的问题</div>
        </template>
      </el-table>

      <div class="pager">
        <el-pagination background layout="total, sizes, prev, pager, next, jumper"
                       :total="total" :current-page="page" :page-size="size" :page-sizes="[20, 50, 100]"
                       @current-change="onPageChange" @size-change="onSizeChange" />
      </div>
    </div>

    <!-- 详情 -->
    <el-drawer v-model="detailVisible" :title="'问题详情　' + (detail.ruleId || detail.skillId || '')" size="46%">
      <template v-if="detail && detail.id">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="级别"><span class="tag" :class="sevClass(detail.severity)">{{ detail.severity }}</span></el-descriptions-item>
          <el-descriptions-item label="类别">{{ detail.category || '—' }}</el-descriptions-item>
          <el-descriptions-item label="项目">{{ detail.projectName || '—' }}</el-descriptions-item>
          <el-descriptions-item label="任务">{{ detail.taskId }}</el-descriptions-item>
          <el-descriptions-item label="适用端">{{ detail.side || '—' }}</el-descriptions-item>
          <el-descriptions-item label="审计状态">
            <span class="tag" :class="auditClass(detail.auditStatus)">{{ auditText(detail.auditStatus) }}</span>
            <span class="hint" v-if="detail.auditBy">　{{ detail.auditBy }} {{ detail.auditAt }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="AI 复审">
            <template v-if="detail.aiVerdict">
              <span class="tag" :class="detail.aiVerdict === 'CONFIRMED' ? 'orange' : 'gray'">
                {{ detail.aiVerdict === 'CONFIRMED' ? '确认存在' : '疑似误报' }}
              </span>
              <span class="hint" v-if="detail.aiReviewedAt">　{{ detail.aiReviewedAt }}</span>
            </template>
            <span v-else class="hint">未复审</span>
          </el-descriptions-item>
          <el-descriptions-item label="复审理由" :span="2" v-if="detail.aiReason">
            <span class="hint">{{ detail.aiReason }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="文件" :span="2">
            <span class="code-inline">{{ pathOf(detail) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="问题标题" :span="2">{{ detail.title || '—' }}</el-descriptions-item>
        </el-descriptions>

        <h4>证据</h4>
        <pre class="code-block">{{ detail.evidence || '—' }}</pre>
        <h4>问题描述</h4>
        <p class="para">{{ detail.description || '—' }}</p>
        <h4>规范依据</h4>
        <p class="para">{{ detail.basis || '—' }}</p>

        <h4>整改建议</h4>
        <p class="para">{{ detail.remediation || '—' }}</p>

        <!-- add by ydlixd 20261208：按二次审计要求补充「详细风险说明 + 可执行修复方案」 -->
        <h4>
          风险详解
          <span class="tag blue" style="margin-left:6px;font-weight:400">风险原理 / 影响面 / 触发条件 / 验证方法</span>
        </h4>
        <div class="kb">
          <div class="kb-row"><div class="kb-k">风险原理</div><div class="kb-v">{{ knowledge.risk || '—' }}</div></div>
          <div class="kb-row"><div class="kb-k">影响面</div><div class="kb-v">{{ knowledge.impact || '—' }}</div></div>
          <div class="kb-row"><div class="kb-k">触发条件</div><div class="kb-v">{{ knowledge.trigger || '—' }}</div></div>
          <div class="kb-row"><div class="kb-k">如何验证</div><div class="kb-v pre">{{ knowledge.verify || '—' }}</div></div>
        </div>

        <h4>
          详细修复方案
          <span class="tag green" v-if="knowledge.matched !== false" style="margin-left:6px;font-weight:400">规则专项</span>
          <span class="tag gray" v-else style="margin-left:6px;font-weight:400">分类通用</span>
        </h4>
        <el-steps :active="0" direction="vertical" class="kb-steps" v-if="(knowledge.steps || []).length">
          <el-step v-for="(st, i) in knowledge.steps" :key="'k' + i" :title="st.title">
            <template #description>
              <div class="kb-step-desc">{{ st.detail }}</div>
            </template>
          </el-step>
        </el-steps>
        <p class="para" v-else>{{ detail.remediation || '—' }}</p>

        <div v-if="(knowledge.commands || []).length" class="sample">
          <div class="sample-label">可直接执行的命令</div>
          <pre class="code-block">{{ knowledge.commands.join('\n') }}</pre>
        </div>

        <div class="sample" v-if="knowledge.before || knowledge.after">
          <div class="sample-label">改动前后对照</div>
          <div class="sample-label bad" style="margin-top:6px">当前 / 修复前</div>
          <pre class="code-block">{{ knowledge.before || '—' }}</pre>
          <div class="sample-label good" style="margin-top:6px">修复后</div>
          <pre class="code-block good-code">{{ knowledge.after || '—' }}</pre>
        </div>

        <div v-if="(knowledge.references || []).length" class="sample">
          <div class="sample-label">参考标准 / 链接</div>
          <ul class="kb-refs">
            <li v-for="(rf, i) in knowledge.references" :key="'r' + i">
              <a v-if="rf.url" :href="rf.url" target="_blank" rel="noopener noreferrer">{{ rf.label }}</a>
              <span v-else>{{ rf.label }}</span>
            </li>
          </ul>
        </div>

        <h4>
          具体修复建议
          <span class="tag" :class="advice.matched ? 'green' : 'gray'" style="margin-left:6px;font-weight:400">
            {{ advice.matched ? '规则样例' : '分类通用模板' }}
          </span>
        </h4>
        <pre class="steps">{{ advice.steps || '—' }}</pre>

        <h4>样例参考</h4>
        <div class="sample">
          <div class="sample-label bad">修复前（反例）</div>
          <pre class="code-block">{{ advice.beforeCode || detail.evidence || '—' }}</pre>
        </div>
        <div class="sample" v-if="advice.currentCode && advice.currentCode !== advice.beforeCode">
          <div class="sample-label">本次问题实际代码</div>
          <pre class="code-block">{{ advice.currentCode }}</pre>
        </div>
        <div class="sample">
          <div class="sample-label good">修复后（推荐写法）</div>
          <pre class="code-block good-code">{{ advice.afterCode || '—' }}</pre>
        </div>
        <p class="para" v-if="advice.reference"><b>规范参考：</b>{{ advice.reference }}</p>

        <div v-if="canAudit" class="row" style="margin-top:18px">
          <el-button type="success" size="small" :loading="auditing" @click="auditOne('CONFIRMED')">确认问题</el-button>
          <el-button type="warning" plain size="small" :loading="auditing" @click="auditOne('IGNORED')">标记忽略</el-button>
          <el-button size="small" :loading="auditing" @click="auditOne('PENDING')">重置为待审计</el-button>
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import { useRoute } from 'vue-router'
import request from '../utils/request'
import { useUserStore } from '../stores/user'

const store = useUserStore()
const route = useRoute()
const canAudit = computed(() => store.has('issue:audit'))

const projects = ref([])
const tasks = ref([])
const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const auditing = ref(false)
const selected = ref([])
const s = ref({ total: 0, byStatus: {}, bySeverity: {} })
const categoryOptions = computed(() => (s.value && Array.isArray(s.value.categories) ? s.value.categories : []))
const filter = ref({ projectId: null, taskId: '', severity: '', category: '', auditStatus: '', keyword: '' })

const detail = ref({})
const detailVisible = ref(false)

const fmt = (v) => (Number(v) || 0).toLocaleString('zh-CN')
const sevClass = (v) => ({ 高: 'red', 中: 'orange', 低: 'blue', 提示: 'gray' }[v] || 'gray')
const auditText = (v) => ({ CONFIRMED: '已确认', IGNORED: '已忽略' }[v] || '待审计')
const auditClass = (v) => ({ CONFIRMED: 'green', IGNORED: 'gray' }[v] || 'blue')
const pathOf = (row) => (row && row.filePath ? row.filePath + (row.lineNo ? ':' + row.lineNo : '') : '—')

const taskOptions = computed(() => {
  const list = filter.value.projectId
    ? tasks.value.filter(t => t.projectId === filter.value.projectId)
    : tasks.value
  return list.slice(0, 300).map(t => ({
    id: t.id,
    label: `${t.id}（${t.projectName || t.projectLabel || '—'}，${t.findingCount || 0} 条）`
  }))
})

const params = () => ({
  projectId: filter.value.projectId || undefined,
  taskId: filter.value.taskId || undefined,
  severity: filter.value.severity || undefined,
  category: filter.value.category || undefined,
  auditStatus: filter.value.auditStatus || undefined,
  keyword: filter.value.keyword || undefined,
  page: page.value,
  size: size.value
})

const load = async () => {
  loading.value = true
  try {
    const d = (await request.get('/issues', { params: params() })) || {}
    rows.value = d.items || []
    total.value = d.total || 0
  } catch (e) { ElMessage.error(e.message) } finally { loading.value = false }
}

const loadStats = async () => {
  try {
    s.value = (await request.get('/issues/stats', {
      params: { projectId: filter.value.projectId || undefined, taskId: filter.value.taskId || undefined }
    })) || { total: 0, byStatus: {}, bySeverity: {} }
  } catch (e) { /* ignore */ }
}

const search = async () => { page.value = 1; await Promise.all([load(), loadStats()]) }
const reset = async () => {
  filter.value = { projectId: null, taskId: '', severity: '', category: '', auditStatus: '', keyword: '' }
  await search()
}
const onProjectChange = async () => { filter.value.taskId = ''; await search() }
const onPageChange = (p) => { page.value = p; load() }
const onSizeChange = (n) => { size.value = n; page.value = 1; load() }
const onSelect = (rowsSel) => { selected.value = rowsSel || [] }

const advice = ref({})
const knowledge = ref({})
const openDetail = async (row) => {
  try {
    const d = (await request.get('/issues/' + row.id)) || {}
    detail.value = d.issue || row
    advice.value = d.advice || {}
    knowledge.value = d.knowledge || {}
    detailVisible.value = true
  } catch (e) { ElMessage.error(e.message) }
}

/** 清除穿透筛选并回到完整列表 */
const clearDrill = () => {
  filter.value.severity = ''
  filter.value.category = ''
  filter.value.auditStatus = ''
  filter.value.keyword = ''
  filter.value.taskId = ''
  page.value = 1
  fromDrill.value = false
  search()
}

const doAudit = async (ids, status) => {
  auditing.value = true
  try {
    const r = await request.post('/issues/audit', { ids, status })
    ElMessage.success(`已更新 ${r.updated || 0} 条问题为「${auditText(status)}」`)
    detailVisible.value = false
    await Promise.all([load(), loadStats()])
  } catch (e) { ElMessage.error(e.message) } finally { auditing.value = false }
}

const batchAudit = (status) => doAudit(selected.value.map(r => r.id), status)
const auditOne = (status) => doAudit([detail.value.id], status)

/**
 * add by ydlixd 20261209：支持从工作台穿透进来时携带筛选条件
 * 支持参数：severity（高/中/低/提示）、category、auditStatus（audited/pending/CONFIRMED/IGNORED/PENDING）、
 *          projectId、taskId、keyword、page
 */
const applyRouteQuery = () => {
  const q = route.query || {}
  const str = (v) => (typeof v === 'string' ? v : '')
  const sev = str(q.severity)
  const cat = str(q.category)
  const audit = str(q.auditStatus)
  const kw = str(q.keyword)
  if (sev) filter.value.severity = sev
  if (cat) filter.value.category = cat
  if (audit) filter.value.auditStatus = audit
  if (kw) filter.value.keyword = kw
  if (str(q.taskId)) filter.value.taskId = str(q.taskId)
  const pid = Number(str(q.projectId))
  if (Number.isFinite(pid) && pid > 0) filter.value.projectId = pid
  const pg = Number(str(q.page))
  if (Number.isFinite(pg) && pg > 1) page.value = pg
  return !!(sev || cat || audit || kw || str(q.taskId) || (Number.isFinite(pid) && pid > 0))
}

/** 当前是否由穿透带入筛选（页面顶部给一个可清除的提示） */
const fromDrill = ref(false)
const drillText = computed(() => {
  const parts = []
  if (filter.value.severity) parts.push('级别 ' + filter.value.severity)
  if (filter.value.category) parts.push('类别 ' + filter.value.category)
  if (filter.value.auditStatus === 'audited') parts.push('已审计')
  else if (filter.value.auditStatus === 'pending') parts.push('待审计')
  else if (filter.value.auditStatus) parts.push(auditText(filter.value.auditStatus))
  if (filter.value.keyword) parts.push('关键字「' + filter.value.keyword + '」')
  return parts.join(' · ')
})

onMounted(async () => {
  try { projects.value = (await request.get('/projects')) || [] } catch (e) { /* ignore */ }
  try { tasks.value = (await request.get('/tasks')) || [] } catch (e) { /* ignore */ }
  fromDrill.value = applyRouteQuery()
  await search()
})
</script>

<style scoped>
/* add by ydlixd 20261209：穿透筛选提示 */
.drill-tip {
  margin-left: 12px; font-size: 12.5px; color: var(--app-primary);
  background: var(--el-color-primary-light-9); padding: 2px 8px; border-radius: 10px;
}
.pager { display: flex; justify-content: flex-end; margin-top: 14px; }
.code-block {
  background: #0f1723; color: #c9d6e5; border-radius: 8px; padding: 12px 14px; font-size: 12.5px;
  line-height: 1.7; overflow: auto; max-height: 260px; white-space: pre-wrap; word-break: break-all;
  font-family: Consolas, "Courier New", monospace;
}
.para { font-size: 13px; line-height: 1.8; color: #4b5866; white-space: pre-wrap; }
.steps {
  background: #f7f9fc; border: 1px solid #e8edf3; border-radius: 8px; padding: 10px 14px;
  font-size: 12.5px; line-height: 1.9; color: #40505f; white-space: pre-wrap;
  font-family: inherit;
}
.sample { margin-bottom: 10px; }
.sample-label { font-size: 12px; color: #6b7a8f; margin-bottom: 4px; }
.sample-label.bad { color: #c0392b; }
.sample-label.good { color: #2e9e5b; }
.good-code { background: #0f2a1e; color: #b8f0cf; }
/* add by ydlixd 20261208：风险详解与分步修复样式 */
.kb { border: 1px solid #e8edf3; border-radius: 8px; overflow: hidden; margin-bottom: 6px; }
.kb-row { display: flex; border-bottom: 1px solid #eef2f7; }
.kb-row:last-child { border-bottom: 0; }
.kb-k { flex: none; width: 92px; padding: 8px 12px; background: #f7f9fc; font-size: 12.5px; color: #6b7a8f; }
.kb-v { flex: 1; padding: 8px 12px; font-size: 12.8px; line-height: 1.8; color: #3d4a58; white-space: pre-wrap; }
.kb-v.pre { white-space: pre-wrap; }
.kb-steps { margin: 8px 0 4px; }
.kb-step-desc { font-size: 12.8px; line-height: 1.8; color: #4b5866; white-space: pre-wrap; }
.kb-refs { margin: 4px 0 0 18px; padding: 0; font-size: 12.8px; line-height: 1.9; }
.kb-refs a { color: #2e75b6; text-decoration: none; }
.kb-refs a:hover { text-decoration: underline; }
h4 { margin: 16px 0 6px; font-size: 13.5px; color: #2c5282; }
</style>
