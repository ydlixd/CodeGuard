<template>
  <div>
    <div class="crumb">首页 / <b>仓库接入</b></div>

    <div class="card">
      <div class="card-head">
        <div class="inline-form">
          <div>
            <label>项目</label>
            <el-select v-model="projectFilter" placeholder="全部项目" clearable style="width:220px" @change="onProjectChange">
              <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
            </el-select>
          </div>
        </div>
        <div class="head-actions">
          <el-button :loading="preheating" @click="preheat(false)">⟳ 预热缓存</el-button>
          <el-button type="primary" @click="openCreate">＋ 接入仓库</el-button>
        </div>
      </div>

      <div class="table-wrap" style="margin-top:12px">
        <!-- add by ydlixd 20261209：支持列表分页。原实现一次性渲染全部仓库，仓库较多时列表很长；现按项目筛选结果分页展示。 -->
        <el-table :data="pagedRepos" size="small" row-key="id" :header-cell-style="headerCellStyle">
          <el-table-column label="仓库名称" min-width="160">
            <template #default="{ row }">
              <b>{{ row.name }}</b>
              <div class="mini-note">
                {{ row.hasCredential ? '凭据已配置' : '无凭据' }}<template v-if="row.username"> · {{ row.username }}</template>
              </div>
            </template>
          </el-table-column>
          <el-table-column prop="projectName" label="所属项目" width="150" show-overflow-tooltip />
          <!-- add by ydlixd 20261210：列名由「Git 地址」改为「地址」，同时展示仓库类型（Git / SVN） -->
          <el-table-column label="地址" min-width="260" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="tag" :class="row.repoType === 'SVN' ? 'orange' : 'blue'">{{ row.repoType === 'SVN' ? 'SVN' : 'Git' }}</span>
              <span class="code-inline">{{ row.gitUrl }}</span>
            </template>
          </el-table-column>
          <el-table-column label="缓存" width="130">
            <template #default="{ row }">
              <!-- add by ydlixd 20261210：SVN 直接导出，没有本地裸库缓存 -->
              <template v-if="row.repoType === 'SVN' || row.cacheState === 'NA'">
                <span class="tag gray">无需缓存</span>
                <div class="mini-note">扫描时直接导出</div>
              </template>
              <template v-else-if="row.cacheState === 'READY'">
                <span class="tag green">已就绪</span>
                <div class="mini-note">本地缓存可用</div>
              </template>
              <template v-else-if="row.cacheState === 'RUNNING'">
                <span class="tag blue">预热中</span>
                <div class="mini-note">后台克隆中</div>
              </template>
              <template v-else-if="row.cacheState === 'FAILED'">
                <span class="tag red">预热失败</span>
                <div class="mini-note">请检查地址与凭据</div>
              </template>
              <template v-else>
                <span class="tag gray">未缓存</span>
                <div class="mini-note">首次扫描时自动拉取</div>
              </template>
            </template>
          </el-table-column>
          <el-table-column label="最近扫描" width="160">
            <template #default="{ row }">
              <template v-if="row.lastScanAt">
                <div>{{ row.lastScanAt }}</div>
                <div class="mini-note">第 {{ row.lastRunNo || 1 }} 次</div>
              </template>
              <span v-else class="hint">未扫描</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="85">
            <template #default="{ row }">
              <span class="tag" :class="row.enabled ? 'green' : 'gray'">{{ row.enabled ? '启用' : '停用' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="230" fixed="right">
            <template #default="{ row }">
              <div class="ops-links">
                <el-button link type="primary" :disabled="!row.enabled" @click="goScan(row)">发起扫描</el-button>
                <el-button link type="info" @click="openEdit(row)">编辑</el-button>
                <el-button link type="danger" @click="remove(row)">删除</el-button>
              </div>
            </template>
          </el-table-column>
          <template #empty>
            <div class="empty">该项目下暂无仓库，点右上角「接入仓库」绑定 Git / SVN 地址</div>
          </template>
        </el-table>
      </div>

      <!-- add by ydlixd 20261209：分页器。total 取当前项目筛选后的条数。 -->
      <div class="pager">
        <el-pagination background layout="total, sizes, prev, pager, next, jumper"
                       :total="repos.length" v-model:current-page="page" v-model:page-size="pageSize"
                       :page-sizes="[10, 20, 50, 100]" />
      </div>
    </div>

    <div class="banner info">
      仓库接入不再维护分支信息：<b>分支（Git）/ 路径（SVN）在发起扫描时必选</b>。Git 仓库进入本页会在后台预热本地裸库缓存，
      扫描时直接从本地缓存克隆；SVN 仓库无需缓存，扫描时按所选路径与版本直接导出。
    </div>

    <el-dialog v-model="dialog" :title="form.id ? '编辑仓库' : '新增仓库'" width="600px">
      <el-form :model="form" label-width="96px">
        <el-form-item label="所属项目" required>
          <el-select v-model="form.projectId" placeholder="请选择项目" style="width:100%">
            <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="仓库类型" required>
          <!-- add by ydlixd 20261210：仓库接入支持 SVN，按类型校验地址与连通性 -->
          <el-radio-group v-model="form.repoType" @change="onTypeChange">
            <el-radio-button value="GIT">Git 仓库</el-radio-button>
            <el-radio-button value="SVN">SVN 仓库</el-radio-button>
          </el-radio-group>
          <div class="hint">Git 用分支 + 提交筛选；SVN 用路径（trunk/branches/tags）+ 版本号筛选。</div>
        </el-form-item>
        <el-form-item label="仓库名称" required>
          <el-input v-model="form.name" maxlength="200" placeholder="例如：后端主库" />
        </el-form-item>
        <el-form-item :label="urlLabel" required>
          <el-input v-model="form.gitUrl" maxlength="1000" :placeholder="urlPlaceholder"
                    @input="onConnInput" />
          <div class="hint">{{ urlHint }}</div>
        </el-form-item>

        <!-- add by ydlixd 20261208：保存前必须先做连通性测试，测不通不允许保存 -->
        <el-form-item label="连通性">
          <div class="conn-box">
            <div class="conn-row">
              <el-button :loading="testing" @click="testConn">⇄ 连通性测试</el-button>
              <span v-if="conn.ok === true" class="conn-ok">✔ 通过 · {{ conn.branchCount }} 个{{ form.repoType === 'SVN' ? '路径' : '分支' }} · {{ conn.elapsedMs }} ms</span>
              <span v-else-if="conn.ok === false" class="conn-fail">✘ 未通过</span>
              <span v-else class="hint">尚未测试（填写地址与凭据后点左侧按钮）</span>
            </div>
            <div v-if="conn.ok === true" class="conn-msg ok">
              {{ conn.message }}<template v-if="conn.defaultBranch">；默认{{ form.repoType === 'SVN' ? '路径' : '分支' }} <b>{{ conn.defaultBranch }}</b></template>
              <template v-if="conn.revision">；当前版本 <b>r{{ conn.revision }}</b></template>
            </div>
            <div v-else-if="conn.ok === false" class="conn-msg fail">{{ conn.message }}</div>
            <div v-if="conn.ok === true && conn.branches && conn.branches.length" class="conn-branches">
              {{ form.repoType === 'SVN' ? '路径' : '分支' }}：{{ conn.branches.join('、') }}<template v-if="conn.branchCount > conn.branches.length"> 等</template>
            </div>
          </div>
        </el-form-item>

        <el-form-item label="用户名">
          <el-input v-model="form.username" maxlength="200" placeholder="可选" @input="onConnInput" />
        </el-form-item>
        <el-form-item label="密码/令牌">
          <el-input v-model="form.password" type="password" show-password
                    :placeholder="form.id ? '留空表示不修改已保存的口令' : '可选，将加密保存'"
                    @input="onConnInput" />
          <div class="hint" v-if="form.id && form.hasCredential">当前已保存口令；填写新值即覆盖。</div>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" maxlength="1000" />
        </el-form-item>
        <el-form-item label="启用"><el-switch v-model="form.enabled" /></el-form-item>
      </el-form>
      <template #footer>
        <span class="save-tip" v-if="!canSave">保存前需先通过「连通性测试」</span>
        <el-button @click="dialog = false">取消</el-button>
        <!-- 未测试或测试未通过时禁用保存按钮（add by ydlixd 20261208） -->
        <el-button type="primary" :loading="saving" :disabled="!canSave" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, watch, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'
import request from '../utils/request'

const route = useRoute()
const router = useRouter()
const projects = ref([])
const repos = ref([])
const projectFilter = ref(null)
const dialog = ref(false)
const saving = ref(false)
// 连通性测试状态：ok=null 未测 / true 通过 / false 未通过
const testing = ref(false)
// add by ydlixd 20261210：SVN 连通性测试额外返回 revision（当前版本号）
const emptyConn = () => ({ ok: null, message: '', branchCount: 0, elapsedMs: 0, branches: [], defaultBranch: '', revision: '' })
const conn = ref(emptyConn())
/** 允许保存：新增或「地址/凭据变更」时必须测通；仅改名称、备注、启用状态可直接保存 */
const canSave = computed(() => {
  if (!requireTest.value) return true
  return conn.value.ok === true
})
const requireTest = ref(true)
const preheating = ref(false)
const form = ref(blank())
const headerCellStyle = { background: '#f7f9fc', color: '#6b7a8f', fontWeight: 600 }

function blank () {
  return { id: null, projectId: null, name: '', repoType: 'GIT', gitUrl: '', username: '',
    password: '', remark: '', enabled: true, hasCredential: false }
}

/** add by ydlixd 20261210：地址字段的标签/占位/说明随仓库类型切换 */
const urlLabel = computed(() => form.value.repoType === 'SVN' ? 'SVN 地址' : 'Git 地址')
const urlPlaceholder = computed(() => form.value.repoType === 'SVN'
  ? 'http://svn.example.com/repos/demo 或 svn://192.168.1.10/demo'
  : 'http://git.example.com/group/repo.git')
const urlHint = computed(() => form.value.repoType === 'SVN'
  ? '支持 http/https/svn 协议（不支持 svn+ssh）；账号口令填在下方输入框，不要写进地址。'
  : '仅支持 http/https；请把账号口令填在下方输入框，不要写进地址。')

/** 切换仓库类型：地址语义变化，之前的连通性结论作废 */
const onTypeChange = () => { onConnInput() }

const loadProjects = async () => {
  try { projects.value = await request.get('/projects') } catch (e) { /* ignore */ }
  if (route.query.project) {
    const id = Number(route.query.project)
    if (!Number.isNaN(id) && projects.value.some(p => p.id === id)) projectFilter.value = id
  }
}

const load = async () => {
  try {
    const url = projectFilter.value ? '/repos?projectId=' + projectFilter.value : '/repos'
    repos.value = await request.get(url)
  } catch (e) { /* ignore */ }
}

// add by ydlixd 20261209：前端分页（仓库量级在百级以内，一次性取回后本地切片）。
// 切换项目筛选回到第一页；新增/删除后若当前页超出范围自动收敛到最后一页。
const page = ref(1)
const pageSize = ref(10)
const pagedRepos = computed(() => repos.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
const onProjectChange = () => { page.value = 1; load() }
watch([repos, pageSize], () => {
  const max = Math.max(1, Math.ceil(repos.value.length / pageSize.value))
  if (page.value > max) page.value = max
})

/** 地址/用户名/口令一改，之前的测试结论作废 */
const onConnInput = () => { conn.value = emptyConn() }

const openCreate = () => {
  conn.value = emptyConn()
  requireTest.value = true
  form.value = blank()
  form.value.projectId = projectFilter.value || (projects.value[0] ? projects.value[0].id : null)
  dialog.value = true
}

const openEdit = (row) => {
  conn.value = emptyConn()
  // 编辑时：只要用户不改地址与凭据，就可沿用「已保存配置」直接保存；
  // 一旦改动地址/用户名/口令，则必须重新测试（onConnInput 会把 ok 置空）。
  form.value = { id: row.id, projectId: row.projectId, name: row.name,
    repoType: row.repoType === 'SVN' ? 'SVN' : 'GIT', gitUrl: row.gitUrl,
    username: row.username || '', password: '', remark: row.remark || '',
    enabled: row.enabled !== false, hasCredential: !!row.hasCredential }
  dialog.value = true
}

/** 连通性测试：编辑时口令留空则带 id，由后端复用已存凭据 */
const testConn = async () => {
  if (!form.value.gitUrl || !form.value.gitUrl.trim()) { ElMessage.error('请先填写 ' + urlLabel.value); return }
  testing.value = true
  conn.value = emptyConn()
  try {
    const body = {
      repoType: form.value.repoType,
      gitUrl: form.value.gitUrl.trim(),
      username: form.value.username || '',
      password: form.value.password || ''
    }
    if (form.value.id) body.id = form.value.id
    const r = await request.post('/repos/test', body)
    conn.value = { ok: r.ok === true, message: r.message || '', branchCount: r.branchCount || 0,
      elapsedMs: r.elapsedMs || 0, branches: r.branches || [], defaultBranch: r.defaultBranch || '',
      revision: r.revision || '' }
    if (r.ok === true) ElMessage.success('连通性测试通过')
    else ElMessage.error('连通性测试未通过，无法保存')
  } catch (e) {
    conn.value = { ...emptyConn(), ok: false, message: e.message || '连通性测试失败' }
  } finally { testing.value = false }
}

const save = async () => {
  if (!form.value.projectId) { ElMessage.error('请选择所属项目'); return }
  if (!form.value.name || !form.value.name.trim()) { ElMessage.error('请填写仓库名称'); return }
  if (!form.value.gitUrl || !form.value.gitUrl.trim()) { ElMessage.error('请填写 ' + urlLabel.value); return }
  // 未测通不允许保存（后端同样会拦截，双保险）
  if (requireTest.value && conn.value.ok !== true) {
    ElMessage.error('请先通过连通性测试再保存')
    return
  }
  saving.value = true
  try {
    const body = { projectId: form.value.projectId, name: form.value.name,
      repoType: form.value.repoType, gitUrl: form.value.gitUrl,
      username: form.value.username, remark: form.value.remark,
      enabled: form.value.enabled }
    // 空口令不提交，避免把已保存的口令覆盖成空
    if (form.value.password) body.password = form.value.password
    if (form.value.id) await request.put('/repos/' + form.value.id, body)
    else await request.post('/repos', body)
    ElMessage.success('已保存')
    dialog.value = false
    await load()
  } catch (e) { ElMessage.error(e.message) } finally { saving.value = false }
}

const remove = async (row) => {
  try {
    await ElMessageBox.confirm('确认删除仓库「' + row.name + '」？已有扫描记录的仓库不能删除，可改为停用。', '删除仓库', { type: 'warning' })
  } catch (e) { return }
  try {
    await request.delete('/repos/' + row.id)
    ElMessage.success('已删除')
    await load()
  } catch (e) { ElMessage.error(e.message) }
}

const goScan = (row) => router.push({ path: '/scan', query: { project: row.projectId, repo: row.id } })

/**
 * 预热缓存：silent=true 用于进入页面时静默触发；手动点击时提示结果。
 * 带 projectId 时只预热当前筛选项目下的仓库。
 */
const preheat = async (silent = false) => {
  preheating.value = true
  try {
    const params = projectFilter.value ? { projectId: projectFilter.value } : {}
    const r = await request.post('/repos/preheat', null, { params })
    if (r && r.queued > 0) {
      if (!silent) ElMessage.info(r.message)
      setTimeout(load, 4000)
    } else if (!silent) {
      ElMessage.success((r && r.message) || '缓存已就绪，无需预热')
    }
  } catch (e) { /* 预热失败不影响使用 */ } finally { preheating.value = false }
}

onMounted(async () => { await loadProjects(); await load(); preheat(true) })
</script>

<style scoped>
/* add by ydlixd 20261208：连通性测试区 */
.conn-box { width: 100%; }
.conn-row { display: flex; align-items: center; gap: 12px; }
.conn-ok { color: #2e9e5b; font-size: 12.5px; font-weight: 600; }
.conn-fail { color: #c0392b; font-size: 12.5px; font-weight: 600; }
.conn-msg { margin-top: 6px; font-size: 12.5px; line-height: 1.7; word-break: break-all; }
.conn-msg.ok { color: #2e9e5b; }
.conn-msg.fail { color: #c0392b; }
.conn-branches { margin-top: 4px; font-size: 12px; color: #6b7a8f; word-break: break-all; }
.save-tip { margin-right: 10px; font-size: 12px; color: #c0392b; }
.head-actions { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
.ops-links { display: flex; align-items: center; gap: 2px; flex-wrap: wrap; }
/* add by ydlixd 20261209：分页器右对齐 */
.pager { display: flex; justify-content: flex-end; margin-top: 14px; }
</style>
