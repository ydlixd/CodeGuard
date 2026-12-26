<template>
  <div>
    <div class="crumb">首页 / <b>用户管理</b></div>

    <div class="card">
      <div class="card-head">
        <div>
          <h3>用户列表（{{ users.length }}）</h3>
          <div class="hint">仅管理员可访问。角色决定默认权限，也可按用户单独勾选权限点。</div>
        </div>
        <el-button type="primary" @click="openCreate">＋ 新建用户</el-button>
      </div>

      <div class="table-wrap" style="margin-top:12px">
        <el-table :data="users" size="small" v-loading="loading" row-key="id" :header-cell-style="headerCellStyle">
          <el-table-column label="用户名" width="160">
            <template #default="{ row }"><span class="code-inline">{{ row.username }}</span></template>
          </el-table-column>
          <el-table-column prop="realName" label="姓名" width="130" />
          <el-table-column label="角色" width="130">
            <template #default="{ row }">
              <span class="tag" :class="roleCls(row.role)">{{ roleName(row.role) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="权限" min-width="260" show-overflow-tooltip>
            <template #default="{ row }"><span class="hint">{{ permText(row) }}</span></template>
          </el-table-column>
          <el-table-column label="状态" width="120">
            <template #default="{ row }">
              <div class="status-cell">
                <span class="tag" :class="row.enabled ? 'green' : 'gray'">{{ row.enabled ? '启用' : '停用' }}</span>
                <el-switch v-model="row.enabled" :disabled="row.username === 'admin'" @change="toggle(row)" />
              </div>
            </template>
          </el-table-column>
          <el-table-column label="最后登录" width="160">
            <template #default="{ row }"><span class="hint">{{ row.lastLogin || '—' }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="220" fixed="right">
            <template #default="{ row }">
              <div class="ops-links">
                <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
                <el-button link type="warning" @click="resetPwd(row)">重置密码</el-button>
                <el-button link type="danger" :disabled="row.username === 'admin'" @click="remove(row)">删除</el-button>
              </div>
            </template>
          </el-table-column>
          <template #empty>
            <div class="empty">暂无用户，点右上角「新建用户」创建账号</div>
          </template>
        </el-table>
      </div>
    </div>

    <div class="banner info">
      权限拆分：<b>fix:apply</b>（发起修复）与 <b>fix:review</b>（复核 / 推送）分离，复核人不能是发起人，保证双人复核。
    </div>

    <el-dialog v-model="dialog" :title="form.id ? '编辑用户' : '新增用户'" width="620px">
      <el-form :model="form" label-width="100px">
        <el-form-item label="用户名">
          <el-input v-model="form.username" :disabled="!!form.id" placeholder="登录账号" />
        </el-form-item>
        <el-form-item :label="form.id ? '重设密码' : '初始密码'">
          <el-input v-model="form.password" type="password" show-password :placeholder="form.id ? '留空则不修改' : '必填'" />
        </el-form-item>
        <el-form-item label="姓名"><el-input v-model="form.realName" placeholder="显示名称" /></el-form-item>
        <el-form-item label="角色">
          <el-select v-model="form.role" style="width:100%" @change="onRoleChange">
            <el-option v-for="r in catalog.roles || []" :key="r.code" :label="r.name" :value="r.code" />
          </el-select>
        </el-form-item>
        <el-form-item label="权限分配">
          <el-checkbox-group v-model="form.permissions" :disabled="form.role === 'ADMIN'">
            <el-checkbox v-for="(label, key) in (catalog.permissions || {})" :key="key" :label="key" style="width:45%">
              {{ label }}
            </el-checkbox>
          </el-checkbox-group>
          <div class="hint" v-if="form.role === 'ADMIN'">管理员默认拥有全部权限，无需单独勾选。</div>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" :disabled="form.username === 'admin'" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../utils/request'

const users = ref([])
const catalog = ref({})
const loading = ref(false)
const saving = ref(false)
const dialog = ref(false)
const blank = () => ({ id: null, username: '', password: '', realName: '', role: 'VIEWER', permissions: [], enabled: true })
const form = ref(blank())
const headerCellStyle = { background: '#f7f9fc', color: '#6b7a8f', fontWeight: 600 }

const roleName = r => ({ ADMIN: '管理员', OPERATOR: '扫描操作员', VIEWER: '只读查看员' }[r] || r)
const roleCls = r => ({ ADMIN: 'red', OPERATOR: 'orange', VIEWER: 'blue' }[r] || 'gray')
const permName = p => (catalog.value.permissions || {})[p] || p
const permList = p => (p || '').split(',').filter(Boolean)
const permText = (row) => {
  if (row.role === 'ADMIN') return '全部权限'
  const list = permList(row.permissions).map(permName)
  return list.length ? list.join('、') : '无'
}

const load = async () => {
  loading.value = true
  try {
    const [us, cat] = await Promise.all([request.get('/users'), request.get('/users/catalog')])
    users.value = us
    catalog.value = cat
  } finally { loading.value = false }
}

const openCreate = () => { form.value = blank(); dialog.value = true }
const openEdit = (row) => {
  form.value = { id: row.id, username: row.username, password: '', realName: row.realName || '',
    role: row.role, permissions: permList(row.permissions), enabled: row.enabled }
  dialog.value = true
}
const onRoleChange = (role) => {
  const found = (catalog.value.roles || []).find(r => r.code === role)
  form.value.permissions = found ? [...found.permissions] : []
}
const save = async () => {
  if (!form.value.id && (!form.value.username || !form.value.password)) {
    ElMessage.error('用户名和密码不能为空'); return
  }
  if (!form.value.id && form.value.password.length < 8) {
    ElMessage.error('密码至少 8 位'); return
  }
  if (form.value.id && form.value.password && form.value.password.length < 8) {
    ElMessage.error('密码至少 8 位'); return
  }
  saving.value = true
  try {
    if (form.value.id) await request.put('/users/' + form.value.id, form.value)
    else await request.post('/users', form.value)
    ElMessage.success('已保存'); dialog.value = false; await load()
  } catch (e) { ElMessage.error(e.message) } finally { saving.value = false }
}
const toggle = async (row) => {
  try { await request.post('/users/' + row.id + '/toggle', { enabled: row.enabled }); ElMessage.success('已更新') }
  catch (e) { row.enabled = !row.enabled; ElMessage.error(e.message) }
}
const resetPwd = async (row) => {
  try {
    const { value } = await ElMessageBox.prompt('请输入 ' + row.username + ' 的新密码（至少 8 位）', '重置密码', {
      inputType: 'password', inputPattern: /^.{8,128}$/, inputErrorMessage: '密码长度需为 8~128 位'
    })
    await request.post('/users/' + row.id + '/password', { password: value })
    ElMessage.success('密码已重置')
  } catch (e) { if (e !== 'cancel' && e?.message) ElMessage.error(e.message) }
}
const remove = async (row) => {
  try {
    await ElMessageBox.confirm('确认删除用户 ' + row.username + '？', '提示', { type: 'warning' })
    await request.delete('/users/' + row.id)
    ElMessage.success('已删除'); await load()
  } catch (e) { if (e !== 'cancel' && e?.message) ElMessage.error(e.message) }
}
onMounted(load)
</script>

<style scoped>
.status-cell { display: flex; align-items: center; gap: 8px; }
.ops-links { display: flex; align-items: center; gap: 2px; flex-wrap: wrap; }
</style>
