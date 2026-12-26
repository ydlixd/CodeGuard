<template>
  <div>
    <div class="crumb">首页 / <b>任务记录</b></div>

    <div class="card">
      <div class="card-head">
        <div class="inline-form">
          <div>
            <label>项目</label>
            <el-select v-model="projectFilter" placeholder="全部项目" clearable style="width:200px" @change="load">
              <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
            </el-select>
          </div>
          <div>
            <label>类型</label>
            <el-select v-model="typeFilter" style="width:160px">
              <el-option label="全部类型" value="" />
              <el-option label="安全扫描" value="security" />
              <el-option label="代码扫描" value="code" />
              <el-option label="组件扫描" value="component" />
            </el-select>
          </div>
          <div>
            <label>状态</label>
            <el-select v-model="statusFilter" style="width:130px">
              <el-option label="全部状态" value="" />
              <el-option label="已完成" value="DONE" />
              <el-option label="扫描中" value="RUNNING" />
              <el-option label="等待中" value="PENDING" />
              <el-option label="失败" value="FAILED" />
            </el-select>
          </div>
        </div>
        <el-button type="primary" @click="$router.push('/scan')">＋ 新建扫描</el-button>
      </div>

      <div class="table-wrap" style="margin-top:14px">
        <el-table :data="filteredTasks" size="small" row-key="id" :header-cell-style="headerCellStyle">
          <el-table-column label="任务号" width="205">
            <template #default="{ row }">
              <span class="code-inline">{{ row.id }}</span>
              <div class="mini-note">第 {{ row.runNo || 1 }} 次</div>
            </template>
          </el-table-column>
          <el-table-column label="项目" min-width="150" show-overflow-tooltip>
            <template #default="{ row }">{{ row.projectLabel || row.projectName || '—' }}</template>
          </el-table-column>
          <el-table-column label="类型" width="130">
            <template #default="{ row }">
              <span class="tag" :class="typeCls(row.scanType)">{{ typeText(row.scanType) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="来源" width="95">
            <template #default="{ row }">{{ sourceText(row) }}</template>
          </el-table-column>
          <el-table-column label="分支/路径 · 提交/版本" min-width="190">
            <template #default="{ row }">
              <div>{{ row.gitBranch || '—' }}</div>
              <div v-if="commitText(row)" class="mini-note" :title="commitTitle(row)">
                {{ row.sourceType === 'svn' ? '版本 ' : '提交 ' }}{{ commitText(row) }}
              </div>
              <!-- add by ydlixd 20261214：标注扫描口径，避免「选了提交却扫全量」时无法核对 -->
              <div v-if="row.scanScope === 'commit'" class="mini-note" title="按提交增量：只扫描所选提交改动的文件">
                <span class="tag">增量</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <span class="tag" :class="statusCls(row.status)">{{ statusText(row.status) }}</span>
              <div v-if="row.status === 'RUNNING'" class="progress" style="margin-top:5px;width:88px">
                <i :style="{ width: (row.progress || 0) + '%' }"></i>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="问题（高/中/低）" width="130">
            <template #default="{ row }">
              <template v-if="row.findingCount">
                <b>{{ row.findingCount.toLocaleString() }}</b>
                <div class="mini-note">{{ row.highCount || 0 }} / {{ row.midCount || 0 }} / {{ row.lowCount || 0 }}</div>
              </template>
              <span v-else class="hint">—</span>
            </template>
          </el-table-column>
          <el-table-column label="开始时间" width="150">
            <template #default="{ row }">
              <span class="hint" :title="'创建 ' + (row.createdAt || '—')">{{ startText(row) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="280" fixed="right">
            <template #default="{ row }">
              <div class="ops-links">
                <el-button link type="primary" @click="goAnalysis(row)">分析</el-button>
                <el-dropdown trigger="click" @command="c => onMore(c, row)">
                  <el-button link type="info">更多</el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item command="download" :disabled="row.status !== 'DONE' || !store.has('report:download')">下载 Word 报告</el-dropdown-item>
                      <el-dropdown-item command="rescan" :disabled="row.status === 'RUNNING' || !store.has('scan:create')" divided>重扫</el-dropdown-item>
                      <el-dropdown-item command="compare" :disabled="row.status !== 'DONE'">与上次扫描对比</el-dropdown-item>
                      <el-dropdown-item v-if="store.isAdmin" command="rebuild" :disabled="row.status !== 'DONE'" divided>重建报告</el-dropdown-item>
                      <el-dropdown-item v-if="store.isAdmin" command="delete"
                                        :disabled="row.status === 'RUNNING' || row.status === 'PENDING'">删除任务</el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
                <el-button v-if="store.isAdmin" link type="danger"
                           :disabled="row.status === 'RUNNING' || row.status === 'PENDING'" @click="remove(row)">删除</el-button>
              </div>
            </template>
          </el-table-column>
          <template #empty>
            <div class="empty">暂无任务，点右上角「新建扫描」开始一次代码审计</div>
          </template>
        </el-table>
      </div>
    </div>

    <div class="banner info">
      说明：任务记录保留每一次扫描（含复扫、修复后复扫）；可查看分析、下载报告，也可发起重扫与结果对比。
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../utils/request'
import { useUserStore } from '../stores/user'

const store = useUserStore()
const router = useRouter()
const tasks = ref([])
const projects = ref([])
const projectFilter = ref(null)
const typeFilter = ref('')
const statusFilter = ref('')
const headerCellStyle = { background: '#f7f9fc', color: '#6b7a8f', fontWeight: 600 }

const load = async () => {
  try {
    const url = projectFilter.value ? '/tasks?projectId=' + projectFilter.value : '/tasks'
    tasks.value = await request.get(url)
  } catch (e) { /* ignore */ }
}

const filteredTasks = computed(() => tasks.value.filter(t => {
  if (typeFilter.value) {
    const arr = String(t.scanType || 'code').split(',')
    if (!arr.includes(typeFilter.value)) return false
  }
  if (statusFilter.value && t.status !== statusFilter.value) return false
  return true
}))

const statusText = s => ({ PENDING: '等待中', RUNNING: '扫描中', DONE: '已完成', FAILED: '失败' }[s] || s)
const statusCls = s => ({ DONE: 'green', RUNNING: 'blue', PENDING: 'gray', FAILED: 'red' }[s] || 'gray')
const typeText = (t) => {
  const KEY = { security: '安全扫描', code: '代码扫描', component: '组件扫描' }
  const list = String(t || 'code').split(',').filter(Boolean).map(k => KEY[k] || k)
  return list.length ? list.join(' + ') : '代码扫描'
}
const typeCls = (t) => {
  const s = String(t || 'code')
  if (s.includes('code')) return 'blue'
  if (s.includes('security')) return 'red'
  if (s.includes('component')) return 'orange'
  return 'gray'
}

/** 提交展示：优先展示一次扫描选中的多个 SHA，其次单个短 SHA */
const shortShas = (csv) => {
  const list = String(csv || '').split(',').filter(Boolean)
  if (!list.length) return ''
  const short = list.slice(0, 2).map(s => s.slice(0, 7))
  return short.join('、') + (list.length > 2 ? ' 等 ' + list.length + ' 个' : '')
}
const commitText = (row) => {
  const many = shortShas(row.gitShas)
  if (many) return many
  return row.gitShortSha || ''
}
const commitTitle = (row) => [row.gitCommitAuthor, row.gitCommitDate, row.gitCommitSubject].filter(Boolean).join(' · ')

/** add by ydlixd 20261210：来源展示支持 SVN 仓库 */
const sourceText = (row) => ({ git: 'Git 仓库', svn: 'SVN 仓库' }[row && row.sourceType] || '压缩包')
/** 开始时间：优先实际开始时间（started_at），未启动显示「待启动」，历史数据回退创建时间 */
const startText = (row) => {
  if (!row) return '—'
  if (row.startedAt) return row.startedAt
  if (row.status === 'PENDING') return '待启动'
  return row.createdAt || '—'
}

const download = (row, type) => window.open('/api/report/' + row.id + '/' + type, '_blank', 'noopener')
const goAnalysis = (row) => router.push({ path: '/analysis', query: { task: row.id, from: 'tasks' } })
const compare = (row) => router.push({ path: '/compare', query: { target: row.id, project: row.projectId || '' } })

const onMore = (cmd, row) => {
  if (cmd === 'download') { download(row, 'docx'); return }
  if (cmd === 'rescan') { rescan(row); return }
  if (cmd === 'compare') { compare(row); return }
  if (cmd === 'rebuild') { rebuild(row); return }
  if (cmd === 'delete') { remove(row) }
}

/** 删除扫描任务（仅管理员）：二次确认后级联删除明细/日志/修复会话与报告文件 */
const remove = async (row) => {
  try {
    await ElMessageBox.confirm(
      `确定删除任务「${row.id}」？该任务的问题明细、扫描日志、修复会话与报告文件会一并删除，且不可恢复。`,
      '删除扫描任务', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消', confirmButtonClass: 'el-button--danger' })
  } catch (e) { return }
  try {
    await request.delete('/tasks/' + row.id)
    ElMessage.success('任务已删除')
    await load()
  } catch (e) { ElMessage.error(e.message) }
}

const rescan = async (row) => {
  try {
    const data = await request.post('/tasks/' + row.id + '/rescan')
    ElMessage.success('已发起重扫' + (data.run_no ? '（第' + data.run_no + '次）' : ''))
    await load()
  } catch (e) { ElMessage.error(e.message) }
}

/** 历史任务按当前口径刷新报告（相对路径、脱敏证据、新页脚），无需重新扫描 */
const rebuild = async (row) => {
  try {
    await request.post('/tasks/' + row.id + '/report/rebuild')
    ElMessage.success('报告已重新生成')
    await load()
  } catch (e) { ElMessage.error(e.message) }
}

onMounted(async () => {
  try { projects.value = await request.get('/projects') } catch (e) { /* ignore */ }
  await load()
})
</script>

<style scoped>
.ops-links { display: flex; align-items: center; gap: 2px; flex-wrap: wrap; }
</style>
