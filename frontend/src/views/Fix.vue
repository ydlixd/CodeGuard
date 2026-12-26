<!-- add by ydlixd 20261210 复核：以下规则在本文件为误报，已确认。codeguard:ignore-file FE-QA-06 -->
// add by ydlixd 20261210 复核：路由参数已做白名单校验，非直接拼接（未改逻辑）
<template>
  <div>
    <el-alert type="info" :closable="false" show-icon style="margin-bottom:12px"
              title="流程：复核通过 → 推送 Git 仓库（推送成功）→ 复扫验证（从 Git 拉取最新代码）。SVN 仓库可直接下载修复后代码。"
              description="扫描结束后本地源码与压缩包会被立即清理；每次扫描与复扫都从仓库重新拉取代码。复扫只核对自动修复项是否全部消失且未引入新问题，需人工整改的问题不影响判定。" />
    <!-- 列表模式：/fix 无参数时展示最近的修复会话 -->
    <template v-if="!sessionId && !taskId">
      <div class="crumb">首页 / <b>修复复核</b></div>

      <div class="card">
        <div class="card-head">
          <div>
            <h3>修复会话（{{ sessions.length }}）</h3>
            <div class="hint">复核人不能是发起人（可勾选管理员自审）</div>
          </div>
          <div class="row">
            <el-select v-model="projectFilter" placeholder="全部项目" clearable style="width:200px" @change="loadList">
              <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
            </el-select>
            <el-button @click="$router.push('/tasks')">任务记录</el-button>
          </div>
        </div>

        <div class="table-wrap" style="margin-top:12px">
          <table class="table">
            <thead>
              <tr>
                <th>会话号</th>
                <th>项目</th>
                <th>来源</th>
                <th>状态</th>
                <th>发起人</th>
                <th>复核人</th>
                <th>修复（自动/人工）</th>
                <th class="ops">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in sessions" :key="row.id">
                <td><span class="code-inline">{{ row.id }}</span></td>
                <td>{{ row.projectLabel || '—' }}</td>
                <td>{{ sourceText(row) }}</td>
                <td><span class="tag" :class="statusTag(row.status)">{{ statusText(row.status) }}</span></td>
                <td>{{ row.startedBy || '—' }}</td>
                <td>{{ row.reviewBy || '—' }}</td>
                <td>{{ row.autoFixed || 0 }} / {{ row.manualCount || 0 }}</td>
                <td class="ops">
                  <el-button link type="primary" @click="$router.push({ path: '/fix', query: { session: row.id } })">进入</el-button>
                </td>
              </tr>
              <tr v-if="!sessions.length">
                <td colspan="8" class="empty">暂无修复会话，请在任务记录里对已完成任务点「修复」</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </template>

    <!-- 详情模式 -->
    <template v-else>
      <!-- 尚未创建会话：任务入口 / 加载中 -->
      <div v-if="!s.id" class="card">
        <template v-if="sessionId">
          <div class="empty">正在读取修复会话 {{ sessionId }} …</div>
        </template>
        <template v-else>
          <div class="banner info" style="margin-bottom:12px">{{ emptyTip }}</div>
          <div class="row">
            <el-button type="primary" :disabled="!canApply" :loading="busy === 'start'" @click="startFix">发起修复</el-button>
            <el-button @click="$router.push('/fix')">返回列表</el-button>
          </div>
          <div class="hint" style="margin-top:10px">
            发起修复会按已启用技能规则直接修改源码并生成差异，过程可在「处理进度」中跟踪。
          </div>
        </template>
      </div>

      <template v-else>
        <div class="crumb">首页 / <b>修复复核</b> / {{ s.id }}</div>

        <!-- 会话头 -->
        <div class="card">
          <div class="card-head">
            <div>
              <h3>
                {{ s.projectLabel || '修复会话' }}
                <span class="tag" :class="statusTag(s.status)">{{ statusText(s.status) }}</span>
              </h3>
              <div class="hint">
                会话 <span class="code-inline">{{ s.id }}</span>
                · 任务 <span class="code-inline">{{ s.taskId }}</span>
                · 来源 {{ sourceText(s) }}
                <span v-if="s.sourceType === 'git' && d.pushBranch"> · 分支 <b>{{ d.pushBranch }}</b>（推送目标）</span>
                · 发起人 {{ s.startedBy || '—' }} · {{ s.createdAt || '—' }}
                <span v-if="s.passRule"> · {{ s.passRule }}</span>
              </div>
            </div>
            <div class="row">
              <el-button size="small" @click="$router.push('/fix')">返回列表</el-button>
              <el-button size="small" @click="goTask">查看原任务</el-button>
              <el-button v-if="s.rescanTaskId" size="small" @click="goCompare">查看复扫对比</el-button>
              <el-button v-if="s.sourceType === 'git'" type="primary" plain size="small"
                         :disabled="!d.canPush" :loading="busy === 'push'" @click="push">
                推送 Git 仓库（按类别提交）
              </el-button>
              <el-button v-else type="primary" plain size="small" :disabled="!d.canDownload" @click="download">
                ⤓ 下载修复后代码
              </el-button>
            </div>
          </div>
        </div>

        <!-- 五项统计 -->
        <div class="stats five">
          <div class="stat">
            <div class="label">自动修复</div>
            <div class="value ok">{{ s.autoFixed || 0 }}</div>
            <div class="sub">可自动生成补丁</div>
          </div>
          <div class="stat">
            <div class="label">人工处理</div>
            <div class="value" style="color:var(--warn)">{{ s.manualCount || 0 }}</div>
            <div class="sub">需人工整改</div>
          </div>
          <div class="stat">
            <div class="label">已复扫验证</div>
            <div class="value" :class="rescanStatsKnown ? 'ok' : ''">{{ rescanStatsKnown ? (s.verifiedFixed || 0) : '—' }}</div>
            <div class="sub">自动修复项消失</div>
          </div>
          <div class="stat">
            <div class="label">仍存在</div>
            <div class="value" :class="rescanStatsKnown ? ((s.stillPresent || 0) > 0 ? 'danger' : 'ok') : ''">
              {{ rescanStatsKnown ? (s.stillPresent || 0) : '—' }}
            </div>
            <div class="sub">复扫后仍命中</div>
          </div>
          <div class="stat">
            <div class="label">遗留高危/中危</div>
            <div class="value" :class="rescanStatsKnown ? (remainHighMid > 0 ? 'danger' : 'ok') : ''">
              {{ rescanStatsKnown ? remainHighMid : '—' }}
            </div>
            <div class="sub">须为 0 才通过</div>
          </div>
        </div>

        <!-- 复核与进度 -->
        <div class="grid2">
          <div class="card">
            <h4>复核与复扫</h4>
            <div class="banner" :class="bannerClass">{{ s.message || '—' }}</div>

            <div class="field">
              <label>复核意见</label>
              <el-input v-model="reviewComment" type="textarea" :rows="3" placeholder="通过可不填；驳回请填写原因" />
            </div>

            <div class="hint" v-if="isStarter && d.canReview" style="margin-bottom:10px">
              你是本次修复的发起人。按双人复核要求默认不允许自审；确需单人操作时勾选：
              <el-checkbox v-model="selfReview" size="small">管理员自审（记录在复核人中）</el-checkbox>
            </div>

            <div class="row">
              <el-button type="primary" :disabled="!d.canReview || !canReview" :loading="busy === 'review'" @click="approve">复核通过</el-button>
              <el-button type="warning" plain :disabled="!d.canReview || !canReview" @click="reject">复核驳回</el-button>
              <el-button type="success" :disabled="!d.canRescan || !canApply" :loading="busy === 'rescan'" @click="rescan">复扫验证</el-button>
              <el-button v-if="s.sourceType === 'git' || s.sourceType === 'svn'" :disabled="!d.canDownload" @click="download">下载修复后代码</el-button>
            </div>

            <div class="hint" style="margin-top:8px">
              「复核通过 / 驳回」仅在状态为「待复核 / 复核驳回」且当前账号有 <b>fix:review</b> 权限时可点；
              「推送 Git 仓库」在复核通过后可点；「复扫验证」在推送成功后可点。发起人需先勾选管理员自审。
            </div>
            <div class="hint" v-if="!canReview && d.canReview" style="margin-top:6px">
              当前账号没有复核权限（fix:review），如需复核请联系管理员授权。
            </div>
            <div class="hint" v-if="s.sourceType === 'git' && s.status === 'REVIEWED'" style="margin-top:6px">
              复核已通过：请点击「推送 Git 仓库」，把本地修复提交并推送到分支
              <b>{{ d.pushBranch || '默认分支' }}</b>（与本次扫描的分支一致）；<b>推送成功后</b>才能发起复扫验证。
            </div>
            <div class="hint" v-if="s.sourceType === 'git' && s.status === 'PUSHED'" style="margin-top:6px">
              已推送仓库：现在可以点击「复扫验证」，系统会从 Git 重新拉取最新代码进行校验。
            </div>
            <div class="hint" v-if="s.sourceType === 'git' && s.status === 'PUSH_FAILED'" style="margin-top:6px">
              推送失败：请检查仓库地址、分支与凭据后重试「推送 Git 仓库」。
            </div>
            <div class="hint" v-if="s.status === 'RESCAN_FAILED'" style="margin-top:6px">
              复扫未通过：自动修复项仍有 {{ s.stillPresent || 0 }} 项存在、新增 {{ s.introduced || 0 }} 项，
              请重新发起修复后按「复核 → 推送 → 复扫」再走一遍。
            </div>
            <div class="hint" v-if="s.sourceType === 'svn'" style="margin-top:6px">
              SVN 仓库任务暂不支持自动推送：复核通过后直接「下载修复后代码」，由人工提交到 SVN；
              需要验证修复效果时，可在「扫描任务」中对同一路径重新发起扫描。
            </div>
            <div class="hint" v-else-if="s.sourceType !== 'git'" style="margin-top:6px">
              压缩包扫描的任务没有可推送仓库：复核通过并复扫通过后，直接「下载修复后代码」即可。
            </div>

            <div class="divider"></div>
            <div class="hint">
              修复口径：自动修复项会被系统直接改写；其余问题按「需人工」清单给出整改建议。
              复扫只核对<b>自动修复项</b>——全部验证消失且未引入新问题即通过，需人工整改的问题不影响复扫判定与推送。
            </div>
            <div class="hint" style="margin-top:6px">
              变更文件 <b>{{ s.fileCount || 0 }}</b> 个 · 推送状态：<b>{{ pushText }}</b>
            </div>
          </div>

          <div class="card">
            <h4>处理进度</h4>
            <div class="timeline" v-if="events.length">
              <div class="tl" v-for="(e, i) in events" :key="i" :class="{ err: isErrEvent(e) }">
                <span class="ts">{{ e.ts }}</span><b>{{ e.stage }}</b> {{ e.message }}
              </div>
            </div>
            <div class="empty" v-else>暂无处理事件</div>
          </div>
        </div>

        <!-- 变更文件（真实接口返回的差异） -->
        <div class="card" v-if="d.files && d.files.length">
          <div class="card-head">
            <div>
              <h3>变更文件（{{ d.files.length }}）</h3>
              <div class="hint">点击文件名展开差异；「对照修复前/后」可查看原文。</div>
            </div>
          </div>
          <el-collapse v-model="openFiles" style="margin-top:8px">
            <el-collapse-item v-for="f in d.files" :key="f.path" :name="f.path">
              <template #title>
                <span class="file-name">{{ f.path }}</span>
                <span class="f-add">+{{ f.additions }}</span>
                <span class="f-del">-{{ f.deletions }}</span>
                <el-button link type="primary" style="margin-left:12px" @click.stop="openFile(f.path)">对照修复前/后</el-button>
              </template>
              <pre class="diff"><span v-for="(line, i) in diffLines(f.diff)" :key="i" :class="line.cls">{{ line.text }}</span></pre>
            </el-collapse-item>
          </el-collapse>
        </div>

        <!-- 修复明细 -->
        <div class="card">
          <div class="card-head">
            <div>
              <h3>修复明细（{{ items.length }}）</h3>
              <div class="hint">自动修复项带 add by 注释，标注操作人与日期。</div>
            </div>
            <el-radio-group v-model="itemFilter" size="small">
              <el-radio-button value="">全部 {{ items.length }}</el-radio-button>
              <el-radio-button value="AUTO_FIXED">已自动修复 {{ autoItemCount }}</el-radio-button>
              <el-radio-button value="MANUAL">需人工 {{ manualItemCount }}</el-radio-button>
            </el-radio-group>
          </div>

          <div class="table-wrap" style="margin-top:12px">
            <table class="table">
              <thead>
                <tr>
                  <th>规则</th>
                  <th>级别</th>
                  <th>问题</th>
                  <th>文件</th>
                  <th>处理方式</th>
                  <th>说明</th>
                  <th class="ops">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="row in filteredItems" :key="row.id">
                  <td><span class="code-inline">{{ row.ruleId || '—' }}</span></td>
                  <td><span class="tag" :class="sevClass(row.severity)">{{ row.severity || '—' }}</span></td>
                  <td class="ell" :title="row.title">{{ row.title }}</td>
                  <td class="hint ell" :title="row.filePath">{{ row.filePath }}</td>
                  <td>
                    <span class="tag" :class="row.action === 'AUTO_FIXED' ? 'green' : 'orange'">
                      {{ row.action === 'AUTO_FIXED' ? '自动修复' : '人工处理' }}
                    </span>
                  </td>
                  <td class="hint ell" :title="row.note">{{ row.note || '—' }}</td>
                  <td class="ops">
                    <el-button link type="primary" @click="openItemDiff(row)">查看改动</el-button>
                  </td>
                </tr>
                <tr v-if="!filteredItems.length">
                  <td colspan="7" class="empty">暂无修复明细</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </template>
    </template>

    <!-- 修复前/后原文对照 -->
    <el-dialog v-model="fileDialog" :title="'文件对照 · ' + filePath" width="1100px">
      <div class="compare">
        <div>
          <div class="ct-title ct-del">修复前</div>
          <pre class="diff code-pane">{{ beforeText }}</pre>
        </div>
        <div>
          <div class="ct-title ct-add">修复后</div>
          <pre class="diff code-pane">{{ afterText }}</pre>
        </div>
      </div>
    </el-dialog>

    <!-- 单条修复改动 -->
    <el-dialog v-model="diffDialog" :title="diffTitle" width="900px">
      <pre class="diff"><span v-for="(line, i) in diffLines(diffText)" :key="i" :class="line.cls">{{ line.text }}</span></pre>
      <div class="hint" style="margin-top:10px">
        自动修复只做「机械可判定」的改动，并写入 <span class="code-inline">add by 操作人 日期</span> 注释，便于审计追溯。
      </div>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, watch, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../utils/request'
import { useUserStore } from '../stores/user'

const route = useRoute()
const router = useRouter()
const store = useUserStore()

// add by ydlixd 20261208 修复 P1-6（二次审计终版）：sessionId 直接取自路由参数并拼进接口 URL，
// 原实现既不校验也不编码，构造 ?session=../xxx 之类即可改变请求目标（服务端虽有权限与路径校验，
// 前端也不应把未校验的外部输入拼进 URL）。这里按修复会话号的字符集做白名单过滤：
// 只允许字母、数字、下划线与短横线，长度 1–64；不符合时视为空（页面按“无会话”处理）。
const SAFE_SESSION_RE = /^[A-Za-z0-9_-]{1,64}$/
const sessionId = computed(() => {
  const raw = typeof route.query.session === 'string' ? route.query.session.trim() : ''
  if (!SAFE_SESSION_RE.test(raw)) {
    if (raw) console.warn('[Fix] 忽略非法 sessionId 参数：', raw)
    return ''
  }
  return raw
})
// 拼接 URL 时统一再做一次 encodeURIComponent，防止后续有人放宽上面的校验
const sessionApi = (suffix = '') => '/fix/' + encodeURIComponent(sessionId.value) + suffix
// add by ydlixd 20261208 原问题：task 参数未校验就直接拼进 /fix/by-task、/fix/tasks 请求路径；
// 现改为与 Preview.vue 相同的白名单校验（字母/数字/下划线/短横线，1~64 位），非法视为空，
// 页面按「缺少任务参数」提示；拼接时再 encodeURIComponent 兜底，与上面的 sessionId 保持同一风格。
const SAFE_TASK_RE = /^[A-Za-z0-9_-]{1,64}$/
const taskId = computed(() => {
  const raw = typeof route.query.task === 'string' ? route.query.task.trim() : ''
  if (!SAFE_TASK_RE.test(raw)) {
    if (raw) console.warn('[Fix] 忽略非法 taskId 参数：', raw)
    return ''
  }
  return raw
})
const canApply = computed(() => store.has('fix:apply'))
const canReview = computed(() => store.has('fix:review'))
const isStarter = computed(() => !!(s.value.startedBy && store.username && s.value.startedBy === store.username))
const selfReview = ref(false)
const reviewComment = ref('')

const projects = ref([])
const projectFilter = ref(null)
const sessions = ref([])
const s = ref({})
const d = ref({})
const events = ref([])
const rescanTask = ref(null)
const busy = ref('')
const emptyTip = ref('该任务尚未发起修复')
const openFiles = ref([])
const itemFilter = ref('')
const fileDialog = ref(false)
const filePath = ref('')
const beforeText = ref('')
const afterText = ref('')
const diffDialog = ref(false)
const diffTitle = ref('')
const diffText = ref('')
let timer = null

const items = computed(() => (d.value && d.value.items) || [])
const filteredItems = computed(() => items.value.filter(i => !itemFilter.value || i.action === itemFilter.value))
const autoItemCount = computed(() => items.value.filter(i => i.action === 'AUTO_FIXED').length)
const manualItemCount = computed(() => items.value.filter(i => i.action !== 'AUTO_FIXED').length)

/** 复扫结果是否已产生（复扫完成 / 推送成功失败，且后端已带回复扫统计） */
const rescanStatsKnown = computed(() => {
  const st = s.value.status
  if (!['RESCANNED', 'PUSHED', 'PUSH_FAILED'].includes(st)) return false
  const hasHigh = s.value.rescanHigh !== null && s.value.rescanHigh !== undefined
  const hasMid = s.value.rescanMid !== null && s.value.rescanMid !== undefined
  return hasHigh || hasMid
})
const remainHighMid = computed(() => {
  const h = s.value.rescanHigh ?? rescanTask.value?.highCount ?? 0
  const m = s.value.rescanMid ?? rescanTask.value?.midCount ?? 0
  return (h || 0) + (m || 0)
})
const bannerClass = computed(() => {
  if (['READY', 'REVIEW_REJECTED', 'RESCAN_FAILED', 'FAILED', 'PUSH_FAILED', 'RESCANNING'].includes(s.value.status)) return 'warn'
  if (rescanStatsKnown.value && ((s.value.stillPresent || 0) > 0 || (s.value.introduced || 0) > 0 || remainHighMid.value > 0)) return 'warn'
  return 'ok'
})
const pushText = computed(() => {
  if (s.value.pushStatus === 'SUCCESS') return '已推送'
  if (s.value.pushStatus === 'FAILED') return '推送失败'
  return s.value.status === 'RESCANNED' ? '待推送' : '—'
})

const statusText = st => ({
  RUNNING: '修复中', READY: '待复核', REVIEWED: '复核通过', REVIEW_REJECTED: '复核驳回',
  RESCANNING: '复扫中', RESCANNED: '复扫完成', PUSHED: '已推送', PUSH_FAILED: '推送失败',
  RESCAN_FAILED: '复扫未通过', FAILED: '修复失败'
}[st] || st || '—')
const statusTag = st => ({
  RUNNING: 'blue', READY: 'orange', REVIEWED: 'blue', REVIEW_REJECTED: 'red',
  RESCANNING: 'blue', RESCANNED: 'blue', PUSHED: 'green', PUSH_FAILED: 'red',
  RESCAN_FAILED: 'red', FAILED: 'red'
}[st] || 'gray')
const sevClass = sev => ({ '高': 'red', '中': 'orange', '低': 'blue', '提示': 'gray' }[sev] || 'gray')
const isErrEvent = e => !!(e && e.stage && String(e.stage).indexOf('失败') >= 0)

/** add by ydlixd 20261210：修复会话来源展示（Git / SVN / 压缩包） */
const sourceText = (row) => ({ git: 'Git 仓库', svn: 'SVN 仓库' }[row && row.sourceType] || '压缩包')

/** 差异文本按行拆成带 class 的片段，结尾补换行以保留 <pre> 的原始排版 */
const diffLines = (diff) => (diff || '').split('\n').map(line => {
  let cls = 'ctx'
  if (line.startsWith('+++') || line.startsWith('---')) cls = 'meta'
  else if (line.startsWith('+')) cls = 'add'
  else if (line.startsWith('-')) cls = 'del'
  else if (line.startsWith('…')) cls = 'skip'
  return { cls, text: (line || ' ') + '\n' }
})

const loadList = async () => {
  try {
    const url = projectFilter.value ? '/fix?projectId=' + projectFilter.value : '/fix'
    sessions.value = (await request.get(url)) || []
  } catch (e) { /* ignore */ }
}

const loadDetail = async () => {
  if (!sessionId.value) return
  try {
    const detail = await request.get(sessionApi())
    d.value = detail || {}
    s.value = detail.session || {}
    const ev = await request.get(sessionApi('/events')).catch(() => [])
    events.value = ev || []
    if (s.value.rescanTaskId) {
      rescanTask.value = await request.get('/tasks/' + s.value.rescanTaskId).catch(() => null)
    }
    if (['RUNNING', 'RESCANNING'].includes(s.value.status) && !timer) startPolling()
    if (!['RUNNING', 'RESCANNING'].includes(s.value.status) && timer) stopPolling()
  } catch (e) { ElMessage.error(e.message) }
}

const startPolling = () => {
  if (!timer) timer = setInterval(() => loadDetail(), 2500)
}
const stopPolling = () => { if (timer) { clearInterval(timer); timer = null } }

const resolveByTask = async () => {
  if (!taskId.value) return
  try {
    const exist = await request.get('/fix/by-task/' + encodeURIComponent(taskId.value))
    if (exist && exist.id) {
      router.replace({ path: '/fix', query: { session: exist.id } })
    } else {
      emptyTip.value = '该任务尚未发起修复，点击下方按钮开始（将按技能规则自动修改源码并生成差异）'
    }
  } catch (e) { /* ignore */ }
}

const startFix = async () => {
  if (!taskId.value) { ElMessage.error('缺少任务参数'); return }
  try {
    busy.value = 'start'
    const r = await request.post('/fix/tasks/' + encodeURIComponent(taskId.value))
    ElMessage.success(r.message || '修复任务已创建')
    router.replace({ path: '/fix', query: { session: r.session_id } })
  } catch (e) { ElMessage.error(e.message) } finally { busy.value = '' }
}

const approve = async () => {
  try {
    busy.value = 'review'
    await request.post(sessionApi('/review'), {
      approved: true,
      comment: reviewComment.value,
      overrideSelfReview: selfReview.value
    })
    ElMessage.success('复核通过，可发起复扫')
    await loadDetail()
  } catch (e) { ElMessage.error(e.message) } finally { busy.value = '' }
}

const reject = async () => {
  try {
    const { value } = await ElMessageBox.prompt('请填写驳回原因（便于后续修复）', '复核驳回', {
      inputPlaceholder: '例如：SEC-03 改动影响动态表名',
      inputValue: reviewComment.value
    })
    busy.value = 'review'
    await request.post(sessionApi('/review'), {
      approved: false,
      comment: value,
      overrideSelfReview: selfReview.value
    })
    ElMessage.success('已驳回')
    await loadDetail()
  } catch (e) { if (e !== 'cancel' && e?.message) ElMessage.error(e.message) } finally { busy.value = '' }
}

const rescan = async () => {
  try {
    busy.value = 'rescan'
    const r = await request.post(sessionApi('/rescan'))
    ElMessage.success('已发起复扫：' + r.rescan_task_id)
    await loadDetail()
    startPolling()
  } catch (e) { ElMessage.error(e.message) } finally { busy.value = '' }
}

const push = async () => {
  try {
    busy.value = 'push'
    const r = await request.post(sessionApi('/push'))
    ElMessage[r.push_status === 'SUCCESS' ? 'success' : 'error'](r.message || '推送完成')
    await loadDetail()
  } catch (e) { ElMessage.error(e.message) } finally { busy.value = '' }
}

// add by ydlixd 20261208 修复 P1-6：下载地址同样走 sessionApi + encodeURIComponent，不再直接拼接原始参数
const download = () => window.open('/api' + sessionApi('/download'), '_blank', 'noopener')

const goTask = () => { if (s.value.taskId) router.push({ path: '/analysis', query: { task: s.value.taskId, from: 'fix' } }) }
const goCompare = () => router.push({ path: '/compare', query: { target: s.value.rescanTaskId } })

const openFile = async (path) => {
  filePath.value = path
  try {
    const [b, a] = await Promise.all([
      request.get(sessionApi('/file'), { params: { path, side: 'before' } }),
      request.get(sessionApi('/file'), { params: { path, side: 'after' } })
    ])
    beforeText.value = b.content
    afterText.value = a.content
    fileDialog.value = true
  } catch (e) { ElMessage.error(e.message) }
}

/** 明细行 → 变更文件：按相对路径匹配差异；匹配不到时退回修复前/后原文对照 */
const openItemDiff = (row) => {
  const files = d.value.files || []
  const p = row.filePath || ''
  const hit = files.find(f => f.path === p || f.path.endsWith('/' + p) || p.endsWith('/' + f.path))
  if (hit) {
    diffTitle.value = '修复改动　' + (row.ruleId || '') + ' · ' + hit.path
    diffText.value = hit.diff
    diffDialog.value = true
  } else if (p) {
    openFile(p)
  } else {
    ElMessage.info('该问题没有可展示的改动')
  }
}

onMounted(async () => {
  if (!sessionId.value && !taskId.value) {
    try { projects.value = await request.get('/projects') } catch (e) { /* ignore */ }
    await loadList()
  } else if (sessionId.value) {
    await loadDetail()
  } else {
    await resolveByTask()
  }
})

watch(() => route.query.session, async (v) => {
  if (!v) { stopPolling(); return }
  d.value = {}
  s.value = {}
  events.value = []
  rescanTask.value = null
  await loadDetail()
})
onUnmounted(stopPolling)
</script>

<style scoped>
.file-name { font-family: Consolas, Monaco, monospace; font-size: 12.5px; }
.f-add { color: var(--ok); margin-left: 10px; font-size: 12px; }
.f-del { color: var(--danger); margin-left: 8px; font-size: 12px; }
.code-pane { max-height: 520px; }
.compare { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.ct-title { font-size: 12px; margin-bottom: 6px; font-weight: 600; }
.ct-del { color: var(--danger); }
.ct-add { color: var(--ok); }
@media (max-width: 1100px) { .compare { grid-template-columns: 1fr; } }
</style>
