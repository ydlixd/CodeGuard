<!-- add by ydlixd 20261210 复核：以下规则在本文件为误报，已确认。codeguard:ignore-file FE-QA-06 -->
// add by ydlixd 20261210 复核：路由参数已做白名单校验，非直接拼接（未改逻辑）
<template>
  <div class="pv">
    <div class="toolbar">
      <div><b>报告在线预览</b> <span class="hint">· {{ project || taskId || '—' }}</span></div>
      <div style="display:flex;gap:8px">
        <el-button size="small" @click="back">返回分析</el-button>
        <el-button size="small" @click="switchType">{{ type === 'xlsx' ? '查看 Word' : '查看 Excel' }}</el-button>
        <el-button size="small" @click="openNew">新窗口打开</el-button>
        <el-button size="small" type="primary" :disabled="!store.has('report:download')" @click="download">下载到本地</el-button>
      </div>
    </div>
    <iframe v-if="taskId" ref="frame" :src="src" class="frame" frameborder="0"
            sandbox="allow-scripts allow-modals allow-popups"></iframe>
    <el-empty v-else description="缺少任务参数，请从「任务记录」进入" />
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

/** 任务号与类型都做白名单校验，杜绝把 URL 参数原样拼进请求路径。 */
const taskId = computed(() => {
  const v = route.query.task
  return typeof v === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(v) ? v : ''
})
const type = computed(() => route.query.type === 'xlsx' ? 'xlsx' : 'docx')
const project = ref('')
// add by ydlixd 20261208 原问题：taskId 虽已白名单校验，但拼接前无编码兜底；
// 现统一 encodeURIComponent，防止后续有人放宽正则时把特殊字符带进请求路径（与 Fix.vue 同一风格）。
const encTask = () => encodeURIComponent(taskId.value)
const src = computed(() => '/api/report/' + encTask() + '/' + type.value + '/preview?_=' + Date.now())
const download = () => window.open('/api/report/' + encTask() + '/' + type.value, '_blank', 'noopener')
const openNew = () => window.open('/api/report/' + encTask() + '/' + type.value + '/preview', '_blank', 'noopener')
const back = () => router.push({ path: '/analysis', query: { task: taskId.value, from: 'preview' } })
const switchType = () => router.replace({ path: '/preview', query: { task: taskId.value, type: type.value === 'docx' ? 'xlsx' : 'docx' } })

const load = async () => {
  const id = taskId.value
  project.value = ''
  if (!id) return
  try {
    const t = await request.get('/tasks/' + id)
    if (taskId.value === id) project.value = (t && t.projectName) || ''
  } catch (e) { /* 标题缺失不影响预览 */ }
}
watch(() => route.query.task, load, { immediate: true })
</script>

<style scoped>
.pv { display:flex; flex-direction:column; height:calc(100vh - 110px); }
.toolbar { display:flex; align-items:center; justify-content:space-between; background:#fff; padding:10px 14px; border-radius:8px; margin-bottom:10px; box-shadow:0 2px 8px rgba(30,58,95,.06); }
.frame { flex:1; width:100%; border:0; border-radius:8px; background:#fff; }
.hint { color:#8492a6; font-size:12px; }
</style>
