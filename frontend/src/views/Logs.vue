<template>
  <div>
    <div class="crumb">首页 / <b>日志管理</b></div>

    <div class="card">
      <div class="card-head">
        <div>
          <h3>日志管理</h3>
          <div class="hint">
            系统日志记录账号登录 / 退出 / 登录失败；操作日志记录扫描任务等业务操作（谁、何时、对什么做了什么、结果如何）。
          </div>
        </div>
        <el-button size="small" :loading="loading" @click="load">⟳ 刷新</el-button>
      </div>

      <el-tabs v-model="tab" class="log-tabs" @tab-change="onTabChange">
        <el-tab-pane label="系统日志" name="system" />
        <el-tab-pane label="操作日志" name="operation" />
        <!-- add by ydlixd 20261209：模型日志——每次调用大模型的详细记录 -->
        <el-tab-pane label="模型日志" name="model" />
      </el-tabs>

      <!-- 查询条件：一行显示 -->
      <div class="inline-form log-filter">
        <div class="field" v-if="tab === 'system'">
          <label>类型</label>
          <el-select v-model="filter.systemAction" clearable placeholder="全部类型" style="width:130px">
            <el-option label="登录" value="LOGIN" />
            <el-option label="退出" value="LOGOUT" />
            <el-option label="登录失败" value="LOGIN_FAIL" />
          </el-select>
        </div>
        <div class="field" v-else-if="tab === 'operation'">
          <label>模块</label>
          <el-select v-model="filter.module" clearable placeholder="全部模块" style="width:130px">
            <el-option v-for="m in modules" :key="m" :label="m" :value="m" />
          </el-select>
        </div>
        <template v-else>
          <div class="field">
            <label>场景</label>
            <el-select v-model="filter.modelAction" clearable placeholder="全部场景" style="width:130px">
              <el-option label="扫描复核" value="REVIEW" />
              <el-option label="测试连接" value="TEST" />
            </el-select>
          </div>
          <div class="field">
            <label>状态</label>
            <el-select v-model="filter.modelStatus" clearable placeholder="全部状态" style="width:120px">
              <el-option label="成功" value="SUCCESS" />
              <el-option label="失败" value="FAIL" />
            </el-select>
          </div>
        </template>
        <div class="field">
          <label>关键字</label>
          <el-input v-model="filter.keyword" clearable :placeholder="tab === 'model' ? '任务号 / 模型 / 错误' : '账号 / IP / 对象 / 详情'" style="width:220px"
                    @keyup.enter="search" />
        </div>
        <div class="field">
          <label>时间</label>
          <el-date-picker v-model="filter.range" type="daterange" value-format="YYYY-MM-DD"
                          start-placeholder="开始日期" end-placeholder="结束日期" style="width:240px" />
        </div>
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </div>

      <!-- 系统日志 -->
      <el-table v-if="tab === 'system'" :data="systemRows" size="small" v-loading="loading"
                :header-cell-style="headerCellStyle" style="margin-top:12px">
        <el-table-column label="时间" width="165">
          <template #default="{ row }"><span class="code-inline">{{ row.ts }}</span></template>
        </el-table-column>
        <el-table-column label="账号" width="120" show-overflow-tooltip>
          <template #default="{ row }"><b>{{ row.username || '—' }}</b></template>
        </el-table-column>
        <el-table-column label="类型" width="110">
          <template #default="{ row }">
            <span class="tag" :class="sysActionCls(row.action)">{{ sysActionText(row.action) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="IP" width="130">
          <template #default="{ row }"><span class="code-inline">{{ row.ip || '—' }}</span></template>
        </el-table-column>
        <el-table-column label="终端" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">{{ uaText(row.userAgent) }}</template>
        </el-table-column>
        <el-table-column label="详情" min-width="220" show-overflow-tooltip>
          <template #default="{ row }"><span class="hint">{{ row.detail || '—' }}</span></template>
        </el-table-column>
        <template #empty><div class="empty">暂无系统日志</div></template>
      </el-table>

      <!-- 操作日志 -->
      <el-table v-else-if="tab === 'operation'" :data="operationRows" size="small" v-loading="loading"
                :header-cell-style="headerCellStyle" style="margin-top:12px">
        <el-table-column label="时间" width="165">
          <template #default="{ row }"><span class="code-inline">{{ row.ts }}</span></template>
        </el-table-column>
        <el-table-column label="操作人" width="110" show-overflow-tooltip>
          <template #default="{ row }"><b>{{ row.username || '—' }}</b></template>
        </el-table-column>
        <el-table-column label="模块" width="110">
          <template #default="{ row }"><span class="tag gray">{{ row.module || '—' }}</span></template>
        </el-table-column>
        <el-table-column label="操作" width="120">
          <template #default="{ row }">{{ row.action || '—' }}</template>
        </el-table-column>
        <el-table-column label="对象" min-width="190" show-overflow-tooltip>
          <template #default="{ row }"><span class="code-inline">{{ row.target || '—' }}</span></template>
        </el-table-column>
        <el-table-column label="结果" width="90">
          <template #default="{ row }">
            <span class="tag" :class="row.result === 'SUCCESS' ? 'green' : 'red'">
              {{ row.result === 'SUCCESS' ? '成功' : '失败' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="详情" min-width="240" show-overflow-tooltip>
          <template #default="{ row }"><span class="hint">{{ row.detail || '—' }}</span></template>
        </el-table-column>
        <el-table-column label="IP" width="120">
          <template #default="{ row }"><span class="code-inline">{{ row.ip || '—' }}</span></template>
        </el-table-column>
        <template #empty><div class="empty">暂无操作日志</div></template>
      </el-table>

      <!-- add by ydlixd 20261209：模型日志 -->
      <el-table v-else :data="modelRows" size="small" v-loading="loading"
                :header-cell-style="headerCellStyle" style="margin-top:12px">
        <el-table-column label="时间" width="165">
          <template #default="{ row }"><span class="code-inline">{{ row.ts }}</span></template>
        </el-table-column>
        <el-table-column label="场景" width="110">
          <template #default="{ row }"><span class="tag gray">{{ modelActionText(row.action) }}</span></template>
        </el-table-column>
        <el-table-column label="任务号" width="190" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-inline">{{ row.taskId || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="模型" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">{{ row.model || '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <span class="tag" :class="row.status === 'SUCCESS' ? 'green' : 'red'">
              {{ row.status === 'SUCCESS' ? '成功' : '失败' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="耗时" width="90">
          <template #default="{ row }">{{ row.durationMs == null ? '—' : row.durationMs + ' ms' }}</template>
        </el-table-column>
        <el-table-column label="请求/响应" width="130">
          <template #default="{ row }">
            <span class="hint">{{ row.requestChars || 0 }} / {{ row.responseChars || 0 }} 字符</span>
          </template>
        </el-table-column>
        <el-table-column label="错误" min-width="180" show-overflow-tooltip>
          <template #default="{ row }"><span class="hint">{{ row.error || '—' }}</span></template>
        </el-table-column>
        <el-table-column label="操作" width="80" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openModelDetail(row)">详情</el-button>
          </template>
        </el-table-column>
        <template #empty><div class="empty">暂无模型日志</div></template>
      </el-table>

      <div class="pager">
        <el-pagination background layout="total, sizes, prev, pager, next, jumper"
                       :total="total" v-model:current-page="page" v-model:page-size="size"
                       :page-sizes="[20, 50, 100]" @change="load" />
      </div>
    </div>

    <!-- 模型日志详情（add by ydlixd 20261209：只展示关键信息，排版整齐） -->
    <el-dialog v-model="modelDetailVisible" title="模型调用详情" width="760px" align-center append-to-body
               :lock-scroll="false">
      <div v-if="modelDetail" class="model-detail">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="调用时间">{{ modelDetail.ts || '—' }}</el-descriptions-item>
          <el-descriptions-item label="场景">{{ modelActionText(modelDetail.action) }}</el-descriptions-item>
          <el-descriptions-item label="任务号">{{ modelDetail.taskId || '—' }}</el-descriptions-item>
          <el-descriptions-item label="模型">{{ modelDetail.model || '—' }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <span class="tag" :class="modelDetail.status === 'SUCCESS' ? 'green' : 'red'">
              {{ modelDetail.status === 'SUCCESS' ? '成功' : '失败' }}
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="耗时">{{ modelDetail.durationMs || 0 }} ms</el-descriptions-item>
          <el-descriptions-item label="请求字符">{{ modelDetail.requestChars || 0 }}</el-descriptions-item>
          <el-descriptions-item label="响应字符">{{ modelDetail.responseChars || 0 }}</el-descriptions-item>
        </el-descriptions>

        <template v-if="modelDetail.error">
          <div class="block-label">错误信息</div>
          <div class="err-box">{{ shortText(modelDetail.error, 600) }}</div>
        </template>

        <div class="block-label">请求摘要</div>
        <pre class="brief">{{ shortText(modelDetail.prompt, 500) }}</pre>

        <div class="block-label">响应摘要</div>
        <pre class="brief">{{ shortText(modelDetail.response, 700) }}</pre>

        <div class="hint" style="margin-top:8px">此处仅展示调用摘要；完整请求/响应已按最多 4000 字符留存在模型日志中，便于后续排查。</div>
      </div>
    </el-dialog>

    <div class="banner info">
      日志只追加不修改，用于安全审计与问题追溯；查询与查看仅管理员有权限。
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import request from '../utils/request'

const tab = ref('system')
const loading = ref(false)
const systemRows = ref([])
const operationRows = ref([])
const modelRows = ref([])
const systemTotal = ref(0)
const operationTotal = ref(0)
const modelTotal = ref(0)
const page = ref(1)
const size = ref(20)
const filter = reactive({
  systemAction: '', module: '', keyword: '', range: [],
  modelAction: '', modelStatus: ''
})
const modules = ref(['扫描任务', '报告', '项目管理', '仓库接入'])
const headerCellStyle = { background: '#f7f9fc', color: '#6b7a8f', fontWeight: 600 }
const modelDetailVisible = ref(false)
const modelDetail = ref(null)

const total = computed(() => (tab.value === 'system' ? systemTotal.value
  : tab.value === 'operation' ? operationTotal.value : modelTotal.value))

const sysActionText = (a) => ({ LOGIN: '登录', LOGOUT: '退出', LOGIN_FAIL: '登录失败' }[a] || a || '—')
const sysActionCls = (a) => ({ LOGIN: 'green', LOGOUT: 'gray', LOGIN_FAIL: 'red' }[a] || 'gray')
const modelActionText = (a) => ({ REVIEW: '扫描复核', TEST: '测试连接' }[a] || a || '—')

/** 终端信息做轻度可读化，完整 UA 放在悬停提示里 */
const uaText = (ua) => {
  if (!ua) return '—'
  const s = String(ua)
  const browser = /Edg\//.test(s) ? 'Edge' : /Chrome\//.test(s) ? 'Chrome'
    : /Firefox\//.test(s) ? 'Firefox' : /Safari\//.test(s) ? 'Safari' : '其他'
  const os = /Windows/.test(s) ? 'Windows' : /Mac OS X/.test(s) ? 'macOS'
    : /Android/.test(s) ? 'Android' : /iPhone|iPad/.test(s) ? 'iOS' : /Linux/.test(s) ? 'Linux' : '未知'
  return browser + ' · ' + os
}

const params = () => {
  const p = { page: page.value, size: size.value }
  if (filter.keyword.trim()) p.keyword = filter.keyword.trim()
  if (filter.range && filter.range.length === 2) {
    p.from = filter.range[0]
    p.to = filter.range[1]
  }
  if (tab.value === 'system') {
    if (filter.systemAction) p.action = filter.systemAction
  } else if (tab.value === 'operation') {
    if (filter.module) p.module = filter.module
  } else {
    if (filter.modelAction) p.action = filter.modelAction
    if (filter.modelStatus) p.status = filter.modelStatus
  }
  return p
}

const load = async () => {
  loading.value = true
  try {
    if (tab.value === 'system') {
      const r = await request.get('/logs/system', { params: params() })
      systemRows.value = r.list || []
      systemTotal.value = r.total || 0
    } else if (tab.value === 'operation') {
      const r = await request.get('/logs/operation', { params: params() })
      operationRows.value = r.list || []
      operationTotal.value = r.total || 0
    } else {
      const r = await request.get('/logs/model', { params: params() })
      modelRows.value = r.list || []
      modelTotal.value = r.total || 0
    }
  } catch (e) { /* 拦截器已提示 */ } finally { loading.value = false }
}

/** 模型日志详情：按需拉取完整请求/响应摘要 */
const openModelDetail = async (row) => {
  try {
    modelDetail.value = await request.get('/logs/model/' + row.id)
    modelDetailVisible.value = true
  } catch (e) { /* 拦截器已提示 */ }
}

/** 详情里只展示关键摘要：超长内容截断并加省略号（add by ydlixd 20261209） */
const shortText = (text, max) => {
  const s = text == null ? '' : String(text).trim()
  if (!s) return '—'
  return s.length > max ? s.slice(0, max) + ' …' : s
}

const search = () => { page.value = 1; load() }
const reset = () => {
  filter.systemAction = ''
  filter.module = ''
  filter.modelAction = ''
  filter.modelStatus = ''
  filter.keyword = ''
  filter.range = []
  page.value = 1
  load()
}
const onTabChange = () => { page.value = 1; load() }

onMounted(load)
</script>

<style scoped>
.log-tabs { margin-top: 6px; }
.log-tabs :deep(.el-tabs__header) { margin-bottom: 10px; }
.log-filter { margin-top: 4px; align-items: center !important; gap: 8px; }
.log-filter .field { margin-bottom: 0; }
.pager { display: flex; justify-content: flex-end; margin-top: 14px; }
/* add by ydlixd 20261209：模型日志详情 */
.model-detail :deep(.el-descriptions__label) { width: 96px; color: var(--text-3); }
.block-label { margin: 14px 0 6px; font-weight: 600; font-size: 13px; color: var(--text-2); }
.brief {
  margin: 0; padding: 10px 12px; max-height: 170px; overflow: auto; white-space: pre-wrap; word-break: break-all;
  background: #f7f9fc; border: 1px solid #e8edf3; border-radius: 6px; font-size: 12px; line-height: 1.7; color: #4a5a70;
}
.err-box {
  padding: 10px 12px; border-radius: 6px; font-size: 12.5px; line-height: 1.7; word-break: break-all;
  background: #fef0f0; border: 1px solid #fde2e2; color: #c0392b;
}
</style>
