<template>
  <div>
    <div class="crumb">首页 / <b>消息中心</b></div>

    <div class="card">
      <div class="card-head">
        <div>
          <h3>消息中心（{{ total }} 条，未读 {{ unread }} 条）</h3>
          <div class="hint">AI 复审等后台任务完成后会在这里收到通知；未读消息在右上角铃铛高亮显示。</div>
        </div>
        <div class="row">
          <el-button size="small" :loading="loading" @click="load">⟳ 刷新</el-button>
          <el-button size="small" type="primary" plain :disabled="!unread" @click="readAll">全部标为已读</el-button>
        </div>
      </div>

      <el-table :data="rows" size="small" v-loading="loading" row-key="id"
                :header-cell-style="headerCellStyle" style="margin-top:12px"
                :row-class-name="({ row }) => (row.readFlag ? '' : 'unread-row')">
        <el-table-column label="时间" width="165">
          <template #default="{ row }"><span class="code-inline">{{ row.ts }}</span></template>
        </el-table-column>
        <el-table-column label="类型" width="110">
          <template #default="{ row }">
            <span class="tag" :class="typeCls(row.type)">{{ typeText(row.type) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="标题" width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <b v-if="!row.readFlag" class="dot-unread"></b>
            {{ row.title || '—' }}
          </template>
        </el-table-column>
        <el-table-column label="内容" min-width="320" show-overflow-tooltip>
          <template #default="{ row }"><span class="hint">{{ row.content || '—' }}</span></template>
        </el-table-column>
        <el-table-column label="任务号" width="190">
          <template #default="{ row }">
            <el-link v-if="row.taskId" type="primary" @click="openTask(row)">{{ row.taskId }}</el-link>
            <span v-else class="hint">—</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button v-if="!row.readFlag" link type="primary" size="small" @click="markRead(row)">标为已读</el-button>
            <span v-else class="hint">已读</span>
          </template>
        </el-table-column>
        <template #empty><div class="empty">暂无消息</div></template>
      </el-table>

      <div class="pager">
        <el-pagination background layout="total, sizes, prev, pager, next, jumper"
                       :total="total" v-model:current-page="page" v-model:page-size="size"
                       :page-sizes="[20, 50, 100]" @change="load" />
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import request from '../utils/request'

const router = useRouter()
const rows = ref([])
const total = ref(0)
const unread = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const headerCellStyle = { background: '#f7f9fc', color: '#6b7a8f', fontWeight: 600 }

const typeText = (t) => ({ AI_REVIEW: 'AI 复审', REPORT: '报告', SYSTEM: '系统' }[t] || t || '—')
const typeCls = (t) => ({ AI_REVIEW: 'orange', REPORT: 'blue', SYSTEM: 'gray' }[t] || 'gray')

const load = async () => {
  loading.value = true
  try {
    const r = await request.get('/notices', { params: { page: page.value, size: size.value } })
    rows.value = r.list || []
    total.value = r.total || 0
    unread.value = r.unread || 0
  } catch (e) { /* 拦截器已提示 */ } finally { loading.value = false }
}

const markRead = async (row) => {
  try {
    const r = await request.post('/notices/' + row.id + '/read')
    row.readFlag = true
    unread.value = r.unread || 0
  } catch (e) { ElMessage.error(e.message) }
}

const readAll = async () => {
  try {
    const r = await request.post('/notices/read-all')
    rows.value.forEach(x => { x.readFlag = true })
    unread.value = r.unread || 0
    ElMessage.success('已全部标为已读')
  } catch (e) { ElMessage.error(e.message) }
}

const openTask = (row) => {
  if (!row.taskId) return
  if (!row.readFlag) markRead(row)
  router.push({ path: '/analysis', query: { task: row.taskId, from: 'notices' } })
}

onMounted(load)
</script>

<style scoped>
.pager { display: flex; justify-content: flex-end; margin-top: 14px; }
:deep(.unread-row) { background: #f6faff; }
.dot-unread { display: inline-block; width: 7px; height: 7px; border-radius: 50%; background: #e6a23c; margin-right: 6px; }
</style>
