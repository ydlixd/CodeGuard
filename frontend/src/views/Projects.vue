<template>
  <div>
    <div class="crumb">首页 / <b>项目管理</b></div>

    <div class="card">
      <div class="card-head">
        <div>
          <h3>项目列表（{{ filtered.length }}）</h3>
          <div class="hint">一个项目下可挂多个代码仓库；扫描任务与多次扫描结果都归属到项目。</div>
        </div>
        <div class="head-actions">
          <el-input v-model="keyword" placeholder="搜索项目名称 / 编号" clearable style="width:240px" />
          <el-button type="primary" @click="openCreate">＋ 新建项目</el-button>
        </div>
      </div>

      <div class="table-wrap" style="margin-top:12px">
        <!-- add by ydlixd 20261209：支持列表分页。原实现一次性渲染全部项目，数据量增长后页面过长且首屏变慢；现按当前筛选结果分页展示。 -->
        <el-table :data="paged" size="small" row-key="id" :header-cell-style="headerCellStyle">
          <el-table-column label="项目名称" min-width="180">
            <template #default="{ row }"><b>{{ row.name }}</b></template>
          </el-table-column>
          <el-table-column label="编码" width="120">
            <template #default="{ row }"><span class="code-inline">{{ row.code || '—' }}</span></template>
          </el-table-column>
          <el-table-column label="负责人" width="110">
            <template #default="{ row }">{{ row.owner || '—' }}</template>
          </el-table-column>
          <el-table-column label="说明" min-width="200" show-overflow-tooltip>
            <template #default="{ row }"><span class="hint">{{ row.description || '—' }}</span></template>
          </el-table-column>
          <el-table-column label="仓库" width="80">
            <template #default="{ row }">
              <el-link type="primary" @click="goRepos(row)">{{ row.repoCount || 0 }}</el-link>
            </template>
          </el-table-column>
          <el-table-column label="任务" width="80">
            <template #default="{ row }">{{ row.taskCount || 0 }}</template>
          </el-table-column>
          <el-table-column label="最近扫描 / 创建" width="175">
            <template #default="{ row }">
              <div>{{ row.lastScanAt || '未扫描' }}</div>
              <div class="mini-note">创建 {{ dateOnly(row.createdAt) }}</div>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="85">
            <template #default="{ row }">
              <span class="tag" :class="row.enabled ? 'green' : 'gray'">{{ row.enabled ? '启用' : '停用' }}</span>
            </template>
          </el-table-column>
          <!-- add by ydlixd 20261209：操作列最多展示 3 个按钮，其余收进「更多」下拉；
               原实现一行平铺 5 个按钮，列宽 300 且窄屏下换行、信息密度低。 -->
          <el-table-column label="操作" width="230" fixed="right">
            <template #default="{ row }">
              <div class="ops-links">
                <el-button link type="primary" @click="goScan(row)">发起扫描</el-button>
                <el-button link type="info" @click="openEdit(row)">编辑</el-button>
                <el-button link type="primary" @click="goRepos(row)">仓库</el-button>
                <el-dropdown trigger="click" @command="c => onMore(c, row)">
                  <el-button link type="info">更多</el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item command="toggle">{{ row.enabled ? '停用项目' : '启用项目' }}</el-dropdown-item>
                      <el-dropdown-item command="delete" divided>删除项目</el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </div>
            </template>
          </el-table-column>
          <template #empty>
            <div class="empty">暂无项目，请先新增项目</div>
          </template>
        </el-table>
      </div>

      <!-- add by ydlixd 20261209：分页器。total 取筛选后的条数，切换每页条数时自动回到合法页。 -->
      <div class="pager">
        <el-pagination background layout="total, sizes, prev, pager, next, jumper"
                       :total="filtered.length" v-model:current-page="page" v-model:page-size="pageSize"
                       :page-sizes="[10, 20, 50, 100]" />
      </div>
    </div>

    <el-dialog v-model="dialog" :title="form.id ? '编辑项目' : '新增项目'" width="560px">
      <el-form :model="form" label-width="90px">
        <el-form-item label="项目名称" required>
          <el-input v-model="form.name" maxlength="200" placeholder="例如：订单服务" />
        </el-form-item>
        <el-form-item label="项目编号">
          <el-input v-model="form.code" maxlength="64" placeholder="留空自动生成（如 PRJ3F2A）" />
        </el-form-item>
        <el-form-item label="负责人"><el-input v-model="form.owner" maxlength="100" placeholder="项目对接人" /></el-form-item>
        <el-form-item label="描述">
          <el-input v-model="form.description" type="textarea" :rows="3" maxlength="1000" show-word-limit />
        </el-form-item>
        <el-form-item label="启用"><el-switch v-model="form.enabled" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, watch, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRouter } from 'vue-router'
import request from '../utils/request'

const router = useRouter()
const projects = ref([])
const keyword = ref('')
const dialog = ref(false)
const saving = ref(false)
const form = ref(blank())
const headerCellStyle = { background: '#f7f9fc', color: '#6b7a8f', fontWeight: 600 }

function blank () {
  return { id: null, name: '', code: '', owner: '', description: '', enabled: true }
}

const filtered = computed(() => {
  const k = keyword.value.trim().toLowerCase()
  if (!k) return projects.value
  return projects.value.filter(p =>
    (p.name || '').toLowerCase().includes(k) || (p.code || '').toLowerCase().includes(k))
})

// add by ydlixd 20261209：前端分页（项目量级在百级以内，一次性取回后本地切片，
// 不新增后端接口、不改变既有排序与统计口径；搜索词变化时回到第一页）。
const page = ref(1)
const pageSize = ref(10)
const paged = computed(() => filtered.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
watch(keyword, () => { page.value = 1 })
watch([filtered, pageSize], () => {
  const max = Math.max(1, Math.ceil(filtered.value.length / pageSize.value))
  if (page.value > max) page.value = max
})

const load = async () => {
  try { projects.value = await request.get('/projects') } catch (e) { /* 消息已由拦截器提示 */ }
}

const openCreate = () => { form.value = blank(); dialog.value = true }
const openEdit = (row) => {
  form.value = { id: row.id, name: row.name, code: row.code, owner: row.owner || '',
    description: row.description || '', enabled: row.enabled !== false }
  dialog.value = true
}

const save = async () => {
  if (!form.value.name || !form.value.name.trim()) { ElMessage.error('请填写项目名称'); return }
  saving.value = true
  try {
    const body = { name: form.value.name, code: form.value.code, owner: form.value.owner,
      description: form.value.description, enabled: form.value.enabled }
    if (form.value.id) await request.put('/projects/' + form.value.id, body)
    else await request.post('/projects', body)
    ElMessage.success('已保存')
    dialog.value = false
    await load()
  } catch (e) { ElMessage.error(e.message) } finally { saving.value = false }
}

const toggle = async (row) => {
  try {
    await request.put('/projects/' + row.id, { enabled: !row.enabled })
    ElMessage.success(row.enabled ? '已停用' : '已启用')
    await load()
  } catch (e) { ElMessage.error(e.message) }
}

const remove = async (row) => {
  try {
    await ElMessageBox.confirm('确认删除项目「' + row.name + '」？有仓库或扫描记录的项目不能删除。', '删除项目', { type: 'warning' })
  } catch (e) { return }
  try {
    await request.delete('/projects/' + row.id)
    ElMessage.success('已删除')
    await load()
  } catch (e) { ElMessage.error(e.message) }
}

const goScan = (row) => router.push({ path: '/scan', query: { project: row.id } })
const goRepos = (row) => router.push({ path: '/repos', query: { project: row.id } })
// add by ydlixd 20261209：「更多」下拉里的低频操作
const onMore = (cmd, row) => {
  if (cmd === 'toggle') toggle(row)
  else if (cmd === 'delete') remove(row)
}
const dateOnly = (v) => (v ? String(v).slice(0, 10) : '—')

onMounted(load)
</script>

<style scoped>
.head-actions { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
.ops-links { display: flex; align-items: center; gap: 2px; flex-wrap: wrap; }
/* add by ydlixd 20261209：分页器右对齐 */
.pager { display: flex; justify-content: flex-end; margin-top: 14px; }
</style>
