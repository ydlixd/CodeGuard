<template>
  <div>
    <div class="crumb">首页 / <b>报告审计</b></div>

    <div class="banner info">
      <b>报告审计（联网）</b>：大模型解析扫描报告并出具可落地的修复方案 → 按方案生成「暂存态」源码修改
      → 人工逐项/批量审计（通过 / 驳回 / 撤回）→ 合并到源码工程（Git 仓库可一键推送）。
      每一步大模型的执行过程都在下方时间线中实时展示。
    </div>
    <div class="banner warn" v-if="!store.isOnline">
      当前为离线模式（{{ store.netModeReason || '模型端点不可达' }}）：报告审计仅联网可用，请先在「模型配置」中完成配置。
    </div>

    <!-- 发起审计 -->
    <div class="card">
      <div class="card-head">
        <div class="inline-form">
          <div class="field">
            <label>扫描任务</label>
            <el-select v-model="taskId" filterable clearable placeholder="选择已完成的扫描任务" style="width:430px">
              <el-option v-for="t in doneTasks" :key="t.id" :label="taskLabel(t)" :value="t.id" />
            </el-select>
          </div>
          <el-button type="primary" :disabled="!canStart" :loading="starting" @click="startAudit">
            开始报告审计
          </el-button>
          <el-button :loading="loading" @click="loadSessions">刷新会话</el-button>
        </div>
        <span class="hint">仅「已完成」任务可审计；只分析报告与问题清单，不改动扫描数据</span>
      </div>
      <div class="hint" v-if="!canApply" style="margin-top:8px;color:#c0392b">
        当前账号无「发起修复」权限（fix:apply），请联系管理员分配。
      </div>
    </div>

    <!-- 会话列表 -->
    <div class="card">
      <div class="card-head">
        <h3 style="margin:0">审计会话（{{ sessions.length }}）</h3>
        <span class="hint">点击行打开会话，查看步骤、方案与暂存修改</span>
      </div>
      <el-table :data="sessions" size="small" row-key="id" style="margin-top:10px" empty-text="暂无审计会话"
                :header-cell-style="{ background: '#f7f9fc', color: '#6b7a8f', fontWeight: 600 }"
                @row-click="openSession">
        <el-table-column label="任务" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="code-inline">{{ row.taskId }}</span>
            <div class="mini-note">{{ row.projectName || row.taskLabel || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="120">
          <template #default="{ row }"><span class="tag" :class="statusCls(row.status)">{{ statusText(row.status) }}</span></template>
        </el-table-column>
        <el-table-column label="模型" width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ row.model || '—' }}</template>
        </el-table-column>
        <el-table-column label="修改（通过/总数）" width="150">
          <template #default="{ row }">{{ row.approvedCount || 0 }} / {{ row.changeCount || 0 }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="160">
          <template #default="{ row }"><span class="hint">{{ row.createdAt || '—' }}</span></template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }"><el-button link type="primary" @click.stop="openSession(row)">打开</el-button></template>
        </el-table-column>
      </el-table>
    </div>

    <!-- 会话详情 -->
    <div class="card" v-if="detail">
      <div class="card-head">
        <div>
          <h3 style="margin:0 0 6px">
            审计会话 <span class="code-inline">{{ detail.session.id }}</span>
            <span class="tag" :class="statusCls(detail.session.status)" style="margin-left:8px">{{ statusText(detail.session.status) }}</span>
          </h3>
          <div class="hint">
            任务 {{ detail.session.taskId }} · {{ detail.task.projectName || '—' }} ·
            来源 {{ sourceText(detail.session.sourceType) }}
            <template v-if="detail.task.branch"> · {{ detail.session.sourceType === 'svn' ? '路径' : '分支' }} <b>{{ detail.task.branch }}</b></template>
            <template v-if="detail.repo"> · 仓库 <b>{{ detail.repo.name }}</b>（{{ detail.repo.repoType }}）</template>
            · 模型 {{ detail.session.model || '—' }}
          </div>
        </div>
        <div class="row">
          <el-button size="small" @click="refreshDetail">刷新</el-button>
          <!-- add by ydlixd 20261210：最终修复报告（审计完成后可下载 Word / PDF，可重新生成） -->
          <el-button size="small" type="primary" plain v-if="detail.canReport && detail.hasReport"
                     :loading="reportBusy" @click="downloadReport('docx')">⤓ 下载修复报告（Word）</el-button>
          <el-button size="small" plain v-if="detail.canReport && detail.report && detail.report.pdf"
                     :loading="reportBusy" @click="downloadReport('pdf')">⤓ PDF</el-button>
          <el-button size="small" v-if="detail.canReport" :loading="reportBusy" @click="rebuildReport">生成/刷新报告</el-button>
          <el-button size="small" v-if="canDownload" @click="download">⤓ 下载合并后源码</el-button>
        </div>
      </div>

      <div class="banner info" style="margin-top:10px" v-if="detail.session.message">{{ detail.session.message }}</div>
      <!-- add by ydlixd 20261210：最终修复报告状态 -->
      <div class="banner info" style="margin-top:10px" v-if="detail.canReport">
        <b>最终修复报告</b>
        <template v-if="detail.hasReport">
          ：已生成（{{ detail.report.at || '—' }}）
          <span v-if="detail.report.pdf">，含 Word 与 PDF</span>
          <span v-else>，PDF 未生成（未安装 LibreOffice 时仅提供 Word）</span>。
          报告包含修复方案、逐项修改前后代码与差异、审计结论与审计人、合并/推送结果及验证建议。
        </template>
        <template v-else>：审计完成后自动生成，也可点右上角「生成/刷新报告」立即生成。</template>
      </div>

      <div class="audit-grid">
        <!-- 执行步骤 -->
        <div class="pane">
          <h4>大模型执行步骤（{{ steps.length }}）</h4>
          <div class="steps-box">
            <el-timeline v-if="steps.length">
              <el-timeline-item v-for="(st, i) in steps" :key="'s' + i" :timestamp="st.ts" placement="top"
                                :color="stepColor(st.level)">
                <div class="step-t">
                  <span class="tag" :class="levelCls(st.level)">{{ st.phase || '步骤' }}</span>
                  <span class="step-m">{{ st.message }}</span>
                </div>
                <div v-if="st.detail" class="step-d">
                  <el-button link type="primary" size="small" @click="toggleStep(i)">
                    {{ opened[i] ? '收起细节' : '查看细节' }}
                  </el-button>
                  <pre v-if="opened[i]" class="code-block small">{{ st.detail }}</pre>
                </div>
              </el-timeline-item>
            </el-timeline>
            <div v-else class="empty">暂无执行步骤</div>
          </div>
        </div>

        <!-- 修复方案 -->
        <div class="pane">
          <h4>修复方案（大模型出具）</h4>
          <pre class="code-block plan">{{ detail.session.plan || '尚未生成方案：请点击下方「生成修复方案」' }}</pre>
          <div class="hint" v-if="detail.session.plan">方案为 Markdown 文本，可按文件路径与验证方法逐条落地。</div>
        </div>
      </div>

      <!-- 生成修复 -->
      <div class="fix-bar" v-if="detail.canFix && detail.session.plan">
        <div>
          <b>第 2 步：按方案生成暂存修复</b>
          <div class="hint">
            <template v-if="detail.session.sourceType === 'zip'">
              该任务来自上传压缩包，源码已在扫描后清理，请重新上传对应源码 .zip（仅 .zip）。
            </template>
            <template v-else>
              将按仓库当前地址与分支重新拉取源码，生成的新文件只写入会话暂存区，不会改动源码工程；
              <span v-if="detail.task.modifiedAfterScan" style="color:#c0392b">扫描时为指定提交，修复基于分支最新代码。</span>
            </template>
          </div>
        </div>
        <div class="row" v-if="detail.session.sourceType === 'zip'">
          <el-upload :auto-upload="false" :limit="1" accept=".zip" :show-file-list="true"
                     :on-change="f => fixFile = f.raw" :on-remove="() => fixFile = null">
            <el-button size="small">选择源码 .zip</el-button>
          </el-upload>
          <el-button type="primary" :disabled="!fixFile || !canApply" :loading="fixing" @click="applyFixUpload">
            上传并生成修复
          </el-button>
        </div>
        <div class="row" v-else>
          <el-button type="primary" :disabled="!canApply" :loading="fixing" @click="applyFix">
            生成修复（暂存态）
          </el-button>
        </div>
      </div>

      <!-- 暂存修改 -->
      <div v-if="changes.length" style="margin-top:16px">
        <div class="card-head">
          <h4 style="margin:0">暂存修改（{{ changes.length }}）</h4>
          <div class="row" v-if="canReview">
            <span class="hint">已选 {{ selected.length }} 项</span>
            <el-button size="small" type="success" :disabled="!selected.length" :loading="busy" @click="batchReview(true)">批量通过</el-button>
            <el-button size="small" type="warning" plain :disabled="!selected.length" :loading="busy" @click="batchReview(false)">批量驳回</el-button>
            <el-button size="small" type="primary" plain :disabled="!approvedCount || busy" :loading="busy" @click="merge">合并到源码工程</el-button>
            <el-button size="small" type="primary" :disabled="!detail.canPush || busy" :loading="busy" @click="push"
                       title="按问题类别分别提交，最后统一推送">一键推送仓库（按类别提交）</el-button>
          </div>
        </div>
        <el-table :data="changes" size="small" row-key="id" style="margin-top:10px"
                  :header-cell-style="{ background: '#f7f9fc', color: '#6b7a8f', fontWeight: 600 }"
                  @selection-change="rows => selected = rows">
          <el-table-column type="selection" width="46" reserve-selection />
          <el-table-column label="文件" min-width="260" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="code-inline">{{ row.filePath }}</span>
              <div class="mini-note">{{ row.title }}</div>
            </template>
          </el-table-column>
          <!-- add by ydlixd 20261210：显示问题类别（推送仓库时按类别分别提交） -->
          <el-table-column label="类别" width="140" show-overflow-tooltip>
            <template #default="{ row }"><span class="tag blue">{{ row.category || '其他' }}</span></template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }"><span class="tag" :class="changeCls(row.status)">{{ changeText(row.status) }}</span></template>
          </el-table-column>
          <el-table-column label="审计人" width="120">
            <template #default="{ row }"><span class="hint">{{ row.reviewedBy || '—' }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="260" fixed="right">
            <template #default="{ row }">
              <div class="ops-links">
                <el-button link type="primary" size="small" @click="showDiff(row)">差异</el-button>
                <el-button link type="success" size="small" v-if="canReview && row.status !== 'MERGED'" @click="reviewOne(row, true)">通过</el-button>
                <el-button link type="warning" size="small" v-if="canReview && row.status !== 'MERGED'" @click="reviewOne(row, false)">驳回</el-button>
                <el-button link type="danger" size="small" v-if="canReview && row.status !== 'MERGED'" @click="revertOne(row)">撤回</el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </div>

    <!-- 差异弹框 -->
    <el-dialog v-model="diffVisible" :title="'修改差异 - ' + (diffRow ? diffRow.filePath : '')" width="980px" append-to-body>
      <pre class="code-block diff"><span v-for="(l, i) in diffLines" :key="i" :class="'dl ' + l.cls">{{ l.text }}</span></pre>
      <template #footer><el-button @click="diffVisible = false">关闭</el-button></template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../utils/request'
import { useUserStore } from '../stores/user'

const store = useUserStore()
const canApply = computed(() => store.has('fix:apply'))
const canReview = computed(() => store.has('fix:review'))

const tasks = ref([])
const taskId = ref('')
const sessions = ref([])
const loading = ref(false)
const starting = ref(false)
const detail = ref(null)
const steps = ref([])
const changes = ref([])
const selected = ref([])
const fixing = ref(false)
const busy = ref(false)
const fixFile = ref(null)
const opened = ref({})

const diffVisible = ref(false)
const diffRow = ref(null)

const doneTasks = computed(() => tasks.value.filter(t => t.status === 'DONE'))
const canStart = computed(() => !!taskId.value && store.isOnline && canApply.value && !starting.value)
const approvedCount = computed(() => changes.value.filter(c => ['APPROVED', 'MERGED'].includes(c.status)).length)
const canDownload = computed(() => detail.value && ['MERGED', 'PUSHED', 'PUSH_FAILED'].includes(detail.value.session.status))
const diffLines = computed(() => (diffRow.value && diffRow.value.diff ? diffRow.value.diff : '')
  .split('\n').map(line => ({
    cls: line.startsWith('+++') || line.startsWith('---') || line.startsWith('@@') ? 'meta'
      : (line.startsWith('+') ? 'add' : (line.startsWith('-') ? 'del' : 'ctx')),
    text: line
  })))

const taskLabel = (t) => `${t.id}（${t.projectLabel || t.projectName || '—'}，${t.findingCount || 0} 条）`
const sourceText = (s) => ({ git: 'Git 仓库', svn: 'SVN 仓库' }[s] || '压缩包')
const statusText = (s) => ({
  PLANNING: '方案生成中', PLAN_READY: '方案已生成', FIXING: '修复生成中', STAGED: '待人工审计',
  REVIEWED: '审计完成', MERGED: '已合并', PUSHED: '已推送', PUSH_FAILED: '推送失败', FAILED: '失败'
}[s] || s || '—')
const statusCls = (s) => ({
  PLANNING: 'blue', FIXING: 'blue', PLAN_READY: 'orange', STAGED: 'orange', REVIEWED: 'green',
  MERGED: 'green', PUSHED: 'green', PUSH_FAILED: 'red', FAILED: 'red'
}[s] || 'gray')
const changeText = (s) => ({
  PENDING: '待审计', APPROVED: '已通过', REJECTED: '已驳回', REVERTED: '已撤回', MERGED: '已合并'
}[s] || s || '—')
const changeCls = (s) => ({
  PENDING: 'orange', APPROVED: 'green', REJECTED: 'red', REVERTED: 'gray', MERGED: 'blue'
}[s] || 'gray')
const levelCls = (l) => ({ SUCCESS: 'green', WARN: 'orange', ERROR: 'red' }[l] || 'blue')
const stepColor = (l) => ({ SUCCESS: '#2e9e5b', WARN: '#e6a23c', ERROR: '#c0392b' }[l] || '#2e75b6')
const toggleStep = (i) => { opened.value = { ...opened.value, [i]: !opened.value[i] } }

const loadTasks = async () => {
  try { tasks.value = (await request.get('/tasks')) || [] } catch (e) { tasks.value = [] }
}
const loadSessions = async () => {
  loading.value = true
  try { sessions.value = (await request.get('/audit/sessions')) || [] } catch (e) { ElMessage.error(e.message) } finally { loading.value = false }
}
const openSession = async (row) => {
  taskId.value = row.taskId
  await refreshDetail(row.id)
}
const refreshDetail = async (id) => {
  const sid = id || (detail.value && detail.value.session.id)
  if (!sid) return
  try {
    const d = await request.get('/audit/' + sid)
    detail.value = d
    steps.value = d.steps || []
    changes.value = d.changes || []
    selected.value = []
    await loadSessions()
    syncPolling()
  } catch (e) { ElMessage.error(e.message) }
}

const startAudit = async () => {
  if (!canStart.value) return
  starting.value = true
  try {
    const s = await request.post('/audit/start', { task_id: taskId.value })
    ElMessage.success('已开始报告审计，正在调用大模型生成修复方案')
    await loadSessions()
    await refreshDetail(s.id)
  } catch (e) { ElMessage.error(e.message) } finally { starting.value = false }
}

const applyFix = async () => {
  if (!detail.value) return
  fixing.value = true
  try {
    await request.post('/audit/' + detail.value.session.id + '/fix')
    ElMessage.success('已开始生成暂存修复，进度见执行步骤')
    await refreshDetail()
  } catch (e) { ElMessage.error(e.message) } finally { fixing.value = false }
}
const applyFixUpload = async () => {
  if (!fixFile.value) { ElMessage.error('请选择源码 .zip'); return }
  fixing.value = true
  try {
    const fd = new FormData()
    fd.append('file', fixFile.value)
    await request.post('/audit/' + detail.value.session.id + '/fix/upload', fd,
      { headers: { 'Content-Type': 'multipart/form-data' }, timeout: 0 })
    ElMessage.success('已上传源码并开始生成暂存修复')
    fixFile.value = null
    await refreshDetail()
  } catch (e) { ElMessage.error(e.message) } finally { fixing.value = false }
}

const reviewOne = async (row, approved) => {
  await review([row.id], approved)
}
const batchReview = async (approved) => {
  if (!selected.value.length) return
  await review(selected.value.map(r => r.id), approved)
}
const review = async (ids, approved) => {
  busy.value = true
  try {
    const r = await request.post('/audit/' + detail.value.session.id + '/review', { changeIds: ids, approved })
    ElMessage.success((approved ? '已通过 ' : '已驳回 ') + (r.updated || 0) + ' 项')
    await refreshDetail()
  } catch (e) { ElMessage.error(e.message) } finally { busy.value = false }
}
const revertOne = async (row) => {
  try {
    await ElMessageBox.confirm('撤回后该文件的暂存修改会恢复为原始内容，确认撤回？', '撤回修改', { type: 'warning' })
  } catch (e) { return }
  busy.value = true
  try {
    await request.post('/audit/' + detail.value.session.id + '/revert', { changeId: row.id })
    ElMessage.success('已撤回并恢复原文件')
    await refreshDetail()
  } catch (e) { ElMessage.error(e.message) } finally { busy.value = false }
}
const merge = async () => {
  try {
    await ElMessageBox.confirm('把「已通过」的修改合并到源码工程工作区？合并后仍可下载源码包，Git 仓库任务可继续一键推送。',
      '合并到源码工程', { type: 'info' })
  } catch (e) { return }
  busy.value = true
  try {
    await request.post('/audit/' + detail.value.session.id + '/merge')
    ElMessage.success('已合并到源码工程工作区')
    await refreshDetail()
  } catch (e) { ElMessage.error(e.message) } finally { busy.value = false }
}
const push = async () => {
  try {
    await ElMessageBox.confirm('把已合并的修复按「问题类别」分别提交后推送到仓库分支？' +
      '每个类别生成一次提交，最后统一推送；推送前请确认审计已全部完成。', '一键推送仓库（按类别提交）', { type: 'warning' })
  } catch (e) { return }
  busy.value = true
  try {
    await request.post('/audit/' + detail.value.session.id + '/push')
    ElMessage.success('已推送仓库')
    await refreshDetail()
  } catch (e) { ElMessage.error(e.message) } finally { busy.value = false }
}
const download = () => {
  if (!detail.value) return
  window.open('/api/audit/' + detail.value.session.id + '/download', '_blank', 'noopener')
}

/* add by ydlixd 20261210：最终修复报告 —— 下载（Word / PDF）与重新生成 */
const reportBusy = ref(false)
const downloadReport = (type) => {
  if (!detail.value) return
  window.open('/api/audit/' + detail.value.session.id + '/report?type=' + (type === 'pdf' ? 'pdf' : 'docx'),
    '_blank', 'noopener')
}
const rebuildReport = async () => {
  if (!detail.value) return
  reportBusy.value = true
  try {
    const r = await request.post('/audit/' + detail.value.session.id + '/report/rebuild')
    ElMessage.success('修复报告已生成' + (r.hasPdf ? '（Word + PDF）' : '（Word）'))
    await refreshDetail()
  } catch (e) { ElMessage.error(e.message) } finally { reportBusy.value = false }
}
const showDiff = (row) => { diffRow.value = row; diffVisible.value = true }

/* 轮询：方案/修复生成期间实时刷新步骤 */
let timer = null
const syncPolling = () => {
  const st = detail.value && detail.value.session.status
  const running = st === 'PLANNING' || st === 'FIXING'
  if (running && !timer) {
    timer = setInterval(async () => {
      try {
        const d = await request.get('/audit/' + detail.value.session.id)
        detail.value = d
        steps.value = d.steps || []
        changes.value = d.changes || []
        if (!['PLANNING', 'FIXING'].includes(d.session.status)) { clearInterval(timer); timer = null }
      } catch (e) { /* 轮询静默 */ }
    }, 2000)
  }
  if (!running && timer) { clearInterval(timer); timer = null }
}

onMounted(async () => {
  await loadTasks()
  await loadSessions()
})
onUnmounted(() => { if (timer) { clearInterval(timer); timer = null } })
</script>

<style scoped>
.audit-grid { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1.1fr); gap: 16px; margin-top: 14px; }
@media (max-width: 1180px) { .audit-grid { grid-template-columns: 1fr; } }
.pane h4 { margin: 0 0 10px; }
.steps-box { max-height: 420px; overflow: auto; padding-right: 6px; }
.step-t { display: flex; align-items: flex-start; gap: 8px; }
.step-m { font-size: 13px; line-height: 1.6; word-break: break-word; }
.step-d { margin-top: 4px; }
.code-block.small { max-height: 220px; overflow: auto; white-space: pre-wrap; }
.code-block.plan { max-height: 420px; overflow: auto; white-space: pre-wrap; }
.fix-bar { margin-top: 16px; padding: 14px 16px; border: 1px dashed #c6d2e1; border-radius: 8px;
  display: flex; align-items: center; justify-content: space-between; gap: 14px; flex-wrap: wrap; background: #fbfdff; }
.code-block.diff { max-height: 520px; overflow: auto; font-family: Consolas, Monaco, monospace; font-size: 12.5px; line-height: 1.55; }
.code-block.diff .dl { display: block; white-space: pre-wrap; word-break: break-all; }
.code-block.diff .dl.add { background: #eaf7ee; color: #1f6b3a; }
.code-block.diff .dl.del { background: #fdeceb; color: #a12a20; }
.code-block.diff .dl.meta { color: #6b7a8f; }
.ops-links { display: flex; align-items: center; gap: 2px; flex-wrap: wrap; }
</style>
