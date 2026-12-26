<template>
  <div>
    <div class="crumb">首页 / <b>扫描配置</b></div>

    <div class="card">
      <div class="card-head">
        <div>
          <h3 style="margin:0 0 6px">扫描配置</h3>
          <div class="hint">
            按项目配置扫描范围：可只扫描指定目录/文件（包含规则），或排除测试、生成代码、第三方库等（排除规则）。
            规则在扫描的文件枚举阶段生效，命中排除的文件不会读取内容，也不参与任何技能匹配。
            选择「全部项目（全局配置）」时，该规则对所有项目生效，并与各项目自身规则合并：包含规则取并集，排除规则叠加。
          </div>
        </div>
        <div class="row">
          <el-select v-model="projectId" placeholder="选择项目" style="width:250px" :disabled="!canEdit" @change="loadOne">
            <el-option label="全部项目（全局配置）" :value="0" />
            <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
          </el-select>
          <el-button type="primary" :disabled="!canEdit || !projectId" :loading="saving" @click="save">保存配置</el-button>
        </div>
      </div>

      <div class="banner info" style="margin-top:12px" v-if="!canEdit">
        当前账号无「项目管理」权限，仅可查看配置。
      </div>

      <div class="banner info" style="margin-top:12px" v-if="projectId === 0">
        当前编辑的是<b>全局配置</b>：对所有项目生效；项目自身也配置了规则时两者合并（排除叠加）。
      </div>

      <template v-if="projectId !== null">
        <div class="cfg-grid">
          <div class="field">
            <label>包含规则（每行一个，留空表示不限制）</label>
            <el-input v-model="form.includePatterns" type="textarea" :rows="7" :disabled="!canEdit"
                      placeholder="src/main/**&#10;**/*.java&#10;service/**" />
            <div class="hint">只扫描命中这些路径的文件；为空时扫描全部受支持的源码文件。</div>
          </div>
          <div class="field">
            <label>排除规则（每行一个）</label>
            <el-input v-model="form.excludePatterns" type="textarea" :rows="7" :disabled="!canEdit"
                      placeholder="**/test/**&#10;**/generated/**&#10;src/main/resources/static/**" />
            <div class="hint">优先级高于包含规则；命中即跳过。</div>
          </div>
        </div>

        <div class="cfg-grid" style="margin-top:6px">
          <div class="field">
            <label>排除扩展名（逗号分隔）</label>
            <el-input v-model="form.excludeExts" :disabled="!canEdit" placeholder=".min.js,.map,.d.ts" />
          </div>
          <div class="field">
            <label>启用</label>
            <div class="row" style="align-items:center;gap:10px">
              <el-switch v-model="form.enabled" :disabled="!canEdit" />
              <span class="hint">{{ form.enabled ? '已启用：下次扫描按此规则过滤' : '已停用：扫描时忽略本配置' }}</span>
            </div>
          </div>
        </div>

        <div class="syntax">
          <b>语法说明</b>：<code>**</code> 匹配任意层级目录，<code>*</code> 匹配文件名内的任意字符，<code>?</code> 匹配单个字符；
          以 <code>/</code> 结尾表示整个目录；以 <code>.</code> 开头视为扩展名（如 <code>.min.js</code>）；
          <code>node_modules</code>、<code>target</code>、<code>dist</code> 等构建目录系统始终排除，无需重复配置。
        </div>
      </template>
      <div class="empty" v-else>请选择一个项目后配置扫描范围</div>
    </div>

    <div class="card">
      <div class="card-head">
        <h3 style="margin:0">已配置项目（{{ list.length }}）</h3>
        <el-button size="small" @click="loadAll">刷新</el-button>
      </div>
      <div class="table-wrap" style="margin-top:12px">
        <table class="table">
          <thead>
            <tr>
              <th style="width:180px">项目</th>
              <th>包含规则</th>
              <th>排除规则</th>
              <th style="width:150px">排除扩展名</th>
              <th style="width:90px">状态</th>
              <th style="width:160px">更新时间</th>
              <th class="ops" style="width:120px">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="c in list" :key="c.projectId">
              <td>
                <b>{{ c.projectId === 0 ? '全部项目（全局配置）' : (c.projectName || ('项目 #' + c.projectId)) }}</b>
                <div class="mini-note" v-if="c.projectId === 0">对所有项目生效</div>
              </td>
              <td class="ell hint" :title="c.includePatterns">{{ oneLine(c.includePatterns) || '（不限制）' }}</td>
              <td class="ell hint" :title="c.excludePatterns">{{ oneLine(c.excludePatterns) || '—' }}</td>
              <td class="hint">{{ c.excludeExts || '—' }}</td>
              <td><span class="tag" :class="c.enabled ? 'green' : 'gray'">{{ c.enabled ? '已启用' : '已停用' }}</span></td>
              <td class="hint">{{ c.updatedAt || '—' }}</td>
              <td class="ops">
                <el-button link type="primary" size="small" @click="edit(c.projectId)">编辑</el-button>
                <el-button link type="danger" size="small" :disabled="!canEdit" @click="remove(c)">删除</el-button>
              </td>
            </tr>
            <tr v-if="!list.length">
              <td colspan="7" class="empty">暂无扫描配置，选择项目后保存即可</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../utils/request'
import { useUserStore } from '../stores/user'

const store = useUserStore()
const canEdit = computed(() => store.has('project:manage'))
const projects = ref([])
const list = ref([])
const projectId = ref(null)
const saving = ref(false)
const form = ref({ includePatterns: '', excludePatterns: '', excludeExts: '', enabled: true })

const oneLine = (v) => (v || '').split(/\r?\n/).filter(Boolean).join(' ｜ ')

const loadAll = async () => {
  try { list.value = (await request.get('/scan-config')) || [] } catch (e) { /* ignore */ }
}
const loadOne = async () => {
  if (projectId.value === null || projectId.value === undefined) return
  try {
    const c = (await request.get('/scan-config/' + projectId.value)) || {}
    form.value = {
      includePatterns: c.includePatterns || '',
      excludePatterns: c.excludePatterns || '',
      excludeExts: c.excludeExts || '',
      enabled: c.enabled !== false
    }
  } catch (e) { ElMessage.error(e.message) }
}
const edit = async (id) => { projectId.value = id; await loadOne() }

const save = async () => {
  saving.value = true
  try {
    await request.put('/scan-config/' + projectId.value, form.value)
    ElMessage.success('扫描配置已保存，下次扫描生效')
    await loadAll()
  } catch (e) { ElMessage.error(e.message) } finally { saving.value = false }
}

const remove = async (row) => {
  try {
    await ElMessageBox.confirm(`确定删除「${row.projectName || row.projectId}」的扫描配置？删除后该项目扫描不再做包含/排除过滤。`,
      '删除扫描配置', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' })
  } catch (e) { return }
  try {
    await request.delete('/scan-config/' + row.projectId)
    ElMessage.success('已删除')
    await loadAll()
    if (projectId.value === row.projectId) {
      form.value = { includePatterns: '', excludePatterns: '', excludeExts: '', enabled: true }
    }
  } catch (e) { ElMessage.error(e.message) }
}

onMounted(async () => {
  try { projects.value = (await request.get('/projects')) || [] } catch (e) { /* ignore */ }
  projectId.value = 0
  await loadAll()
  await loadOne()
})
</script>

<style scoped>
.cfg-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; }
@media (max-width: 1100px) { .cfg-grid { grid-template-columns: 1fr; } }
.syntax {
  margin-top: 6px; padding: 10px 14px; border-radius: 8px; font-size: 12.5px; line-height: 1.9;
  background: #f7f9fc; border: 1px solid #e8edf3; color: #6b7a8f;
}
.syntax code {
  background: #eaeef4; padding: 1px 5px; border-radius: 4px;
  font-family: Consolas, monospace; color: #2c5282;
}
</style>
