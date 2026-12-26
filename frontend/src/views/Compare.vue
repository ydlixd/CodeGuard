<template>
  <div>
    <div class="crumb">首页 / <b>扫描结果对比</b></div>
    <div class="card">
      <div class="head">
        <div>
          <h3 style="margin:0">扫描结果对比</h3>
          <div class="hint" v-if="base.id || target.id">
            基准：{{ base.id }}（第{{ base.runNo }}次 · {{ base.createdAt }}）
            &nbsp;→&nbsp;
            本次：{{ target.id }}（第{{ target.runNo }}次 · {{ target.createdAt }}）
          </div>
          <div class="hint" v-else>选择同一项目的两次扫描进行对比</div>
        </div>
        <div style="display:flex;gap:8px;align-items:center;flex-wrap:wrap">
          <el-select v-model="baseId" placeholder="基准扫描" style="width:260px" filterable>
            <el-option v-for="t in candidates" :key="t.id" :value="t.id"
                       :label="label(t)" :disabled="t.id === targetId" />
          </el-select>
          <span class="hint">对比</span>
          <el-select v-model="targetId" placeholder="本次扫描" style="width:260px" filterable>
            <el-option v-for="t in candidates" :key="t.id" :value="t.id"
                       :label="label(t)" :disabled="t.id === baseId" />
          </el-select>
          <el-button type="primary" :loading="loading" @click="run">开始对比</el-button>
          <!-- add by ydlixd 20261208：任务记录入口隐藏后，「返回」改为回上一页（来源可能是扫描任务或工作台） -->
      <el-button @click="$router.back()">返回</el-button>
        </div>
      </div>
      <el-alert v-if="error" :title="error" type="error" show-icon style="margin-top:12px" />
    </div>

    <template v-if="result">
      <div class="stats five">
        <div class="stat"><div class="label">新增问题</div><div class="value danger">{{ s.added ?? 0 }}</div>
          <div class="sub">其中高危 {{ s.addedHigh ?? 0 }}</div></div>
        <div class="stat"><div class="label">已修复</div><div class="value ok">{{ s.fixed ?? 0 }}</div>
          <div class="sub">其中高危 {{ s.fixedHigh ?? 0 }}</div></div>
        <div class="stat"><div class="label">仍存在</div><div class="value">{{ s.same ?? 0 }}</div></div>
        <div class="stat"><div class="label">问题总数</div><div class="value small">{{ s.baseTotal ?? 0 }} → {{ s.targetTotal ?? 0 }}</div>
          <div class="sub" :class="s.delta > 0 ? 'danger-text' : 'ok-text'">{{ s.delta > 0 ? '+' : '' }}{{ s.delta ?? 0 }}</div></div>
        <div class="stat"><div class="label">高危数量</div><div class="value small">{{ sev('baseBySeverity') }} → {{ sev('targetBySeverity') }}</div></div>
      </div>

      <div class="card">
        <div style="display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:10px">
          <h3 style="margin:0">差异明细</h3>
          <div style="display:flex;gap:10px;align-items:center">
            <el-radio-group v-model="statusFilter" size="small">
              <el-radio-button value="">全部</el-radio-button>
              <el-radio-button value="新增">新增</el-radio-button>
              <el-radio-button value="已修复">已修复</el-radio-button>
              <el-radio-button value="仍存在">仍存在</el-radio-button>
            </el-radio-group>
            <el-checkbox v-model="highOnly" label="仅高危" />
            <span class="hint">共 {{ filtered.length }} 条</span>
          </div>
        </div>
        <el-table :data="filtered" size="small" style="margin-top:12px" max-height="560">
          <el-table-column label="状态" width="90">
            <template #default="{row}">
              <el-tag size="small" :type="tagType(row.status)">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="ruleId" label="编号" width="130" />
          <el-table-column label="级别" width="120">
            <template #default="{row}">
              <span v-if="row.status === '仍存在'">
                <el-tag size="small" :type="sevType(row.severityNow)">{{ row.severityNow }}</el-tag>
                <span v-if="row.changed" class="hint">（原 {{ row.severityBefore }}）</span>
              </span>
              <el-tag v-else size="small" :type="sevType(row.status === '新增' ? row.severityNow : row.severityBefore)">
                {{ row.status === '新增' ? row.severityNow : row.severityBefore }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="title" label="问题标题" min-width="220" show-overflow-tooltip />
          <el-table-column prop="category" label="类别" width="130" />
          <el-table-column label="文件" min-width="260" show-overflow-tooltip>
            <template #default="{row}">{{ row.filePath }}<span v-if="row.lineNo">:{{ row.lineNo }}</span></template>
          </el-table-column>
        </el-table>
        <div class="hint" v-if="s.truncated" style="margin-top:8px">
          差异过多，明细仅展示前 {{ result.items.length }} 条；完整结果请分别下载两次报告查看。
        </div>
      </div>
    </template>
  </div>
</template>

<script setup>
import { ref, computed, watch, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import request from '../utils/request'

const route = useRoute()
const router = useRouter()
// add by ydlixd 20261210 FE-QA-06：base / target 会拼进 /tasks/{id} 与 /compare 请求，project 会参与查询；
// 原实现直接取 route.query 原值，构造 ?target=../xxx 之类即可改变请求目标。现统一白名单校验，
// 非法值一律视为空、不参与任何请求拼接（与 Preview.vue / Fix.vue 同一风格）。
const SAFE_ID_RE = /^[A-Za-z0-9_-]{1,64}$/
const safeId = (raw) => {
  const v = typeof raw === 'string' ? raw.trim() : ''
  if (!SAFE_ID_RE.test(v)) {
    if (v) console.warn('[Compare] 忽略非法扫描号参数：', v)
    return ''
  }
  return v
}
const safeProjectId = (raw) => {
  const v = typeof raw === 'string' ? raw.trim() : ''
  if (!/^[1-9][0-9]{0,17}$/.test(v)) return null
  const n = Number(v)
  return Number.isSafeInteger(n) ? n : null
}
const loading = ref(false)
const error = ref('')
const result = ref(null)
const candidates = ref([])
const baseId = ref(safeId(route.query.base))
const targetId = ref(safeId(route.query.target))
const statusFilter = ref('')
const highOnly = ref(false)

const base = computed(() => (result.value && result.value.base) || {})
const target = computed(() => (result.value && result.value.target) || {})
const s = computed(() => (result.value && result.value.summary) || {})
const sev = (key) => {
  const m = (s.value && s.value[key]) || {}
  return m['高'] ?? 0
}

const label = (t) => `第${t.runNo || 1}次 · ${t.createdAt || ''} · ${t.status === 'DONE' ? (t.findingCount ?? 0) + '项' : t.status}`

const filtered = computed(() => {
  const items = (result.value && result.value.items) || []
  return items.filter(it => {
    if (statusFilter.value && it.status !== statusFilter.value) return false
    if (highOnly.value) {
      const sevNow = it.severityNow || ''
      const sevBefore = it.severityBefore || ''
      if (sevNow !== '高' && sevBefore !== '高') return false
    }
    return true
  })
})

const tagType = (st) => st === '新增' ? 'danger' : (st === '已修复' ? 'success' : 'info')
const sevType = (v) => ({ 高: 'danger', 中: 'warning', 低: 'success', 提示: 'info' }[v] || 'info')

const loadCandidates = async (projectId) => {
  try {
    const url = projectId ? '/tasks?projectId=' + projectId : '/tasks'
    const all = await request.get(url)
    candidates.value = (all || []).filter(t => t.status === 'DONE')
  } catch (e) { /* ignore */ }
}

const run = async () => {
  if (!baseId.value || !targetId.value) { ElMessage.error('请选择基准扫描与本次扫描'); return }
  loading.value = true
  error.value = ''
  try {
    result.value = await request.get('/compare', { params: { base: baseId.value, target: targetId.value } })
    router.replace({ path: '/compare', query: { base: baseId.value, target: targetId.value } })
    await loadCandidates(result.value.base.projectId)
  } catch (e) {
    error.value = e.message
    result.value = null
  } finally { loading.value = false }
}

onMounted(async () => {
  // 从任务列表点「对比」进来时只带了 target：自动取同项目的上一次扫描作为基准
  if (targetId.value && !baseId.value) {
    try {
      const t = await request.get('/tasks/' + encodeURIComponent(targetId.value))
      if (t) {
        await loadCandidates(t.projectId)
        const pair = await request.get('/compare/latest', { params: t.projectId ? { projectId: t.projectId } : {} })
        const other = [pair && pair.base, pair && pair.target]
          .filter(Boolean).filter(x => x.id !== targetId.value)
        if (other.length) baseId.value = other[0].id
        else error.value = '该项目还没有其它已完成扫描可用于对比，请先重扫一次'
      }
    } catch (e) { error.value = e.message }
  }
  if (!baseId.value || !targetId.value) {
    const projectId = safeProjectId(route.query.project)
    await loadCandidates(projectId)
    if (!baseId.value || !targetId.value) {
      // 未指定对比对象时，默认取该项目最近两次已完成扫描
      try {
        const pair = await request.get('/compare/latest', { params: projectId ? { projectId } : {} })
        if (pair && pair.base && pair.target) {
          baseId.value = pair.base.id
          targetId.value = pair.target.id
        }
      } catch (e) { /* ignore */ }
    }
  }
  if (baseId.value && targetId.value) await run()
})

watch(() => route.query, (q) => {
  // add by ydlixd 20261210：地址栏变化同样先过白名单，非法值不触发对比请求
  const nextBase = safeId(q.base)
  const nextTarget = safeId(q.target)
  if (nextBase && nextTarget && (nextBase !== baseId.value || nextTarget !== targetId.value)) {
    baseId.value = nextBase
    targetId.value = nextTarget
    run()
  }
})
</script>

<style scoped>
.head { display:flex; align-items:flex-start; justify-content:space-between; gap:12px; flex-wrap:wrap; }
.danger-text { color:#c0392b; }
.ok-text { color:#2e9e5b; }
</style>
