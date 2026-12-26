<template>
  <div>
    <div class="crumb">首页 / <b>系统设置</b></div>

    <div class="grid2">
      <div class="card">
        <h4>授权信息</h4>

        <!-- 未激活：不展示任何激活详情，只提示未激活并引导前往激活页 -->
        <div class="empty" v-if="!licenseLoaded">正在读取授权状态…</div>
        <template v-else-if="!license.activated">
          <div class="banner warn">
            系统尚未激活，未激活前无法登录和使用业务功能。请在激活页复制本机机器码，联系厂商签发授权文件后完成激活。
          </div>
          <div class="row">
            <el-button type="primary" @click="$router.push('/activate')">前往激活</el-button>
            <el-button :loading="refreshing" @click="load">刷新状态</el-button>
          </div>
        </template>

        <!-- 已激活：展示完整授权信息 -->
        <template v-else>
          <div class="kv">
            <div class="k">授权状态</div>
            <div><span class="tag green">已激活</span></div>
            <div class="k">授权客户</div>
            <div>{{ license.customer || license.licenseCustomer || '—' }}</div>
            <div class="k">机器码</div>
            <div><span class="code-inline">{{ machineCode || '—' }}</span></div>
            <div class="k">有效期</div>
            <div>{{ expireText }}</div>
            <div class="k">签发日期</div>
            <div class="hint">{{ license.issued || '—' }}</div>
            <div class="k">激活时间</div>
            <div class="hint">{{ license.activatedAt || '—' }}</div>
          </div>
          <div class="row" style="margin-top:14px">
            <el-button type="primary" plain @click="$router.push('/activate')">重新激活</el-button>
            <el-button :loading="refreshing" @click="load">刷新状态</el-button>
          </div>
        </template>
      </div>

      <div class="card">
        <h4>修改登录密码</h4>
        <el-form :model="pwd" label-position="top" @submit.prevent>
          <el-form-item label="原密码">
            <el-input v-model="pwd.oldPassword" type="password" show-password placeholder="请输入当前密码" />
          </el-form-item>
          <el-form-item label="新密码">
            <el-input v-model="pwd.newPassword" type="password" show-password placeholder="至少 8 位" />
          </el-form-item>
          <el-form-item label="确认新密码">
            <el-input v-model="pwd.confirm" type="password" show-password placeholder="再次输入新密码" @keyup.enter="save" />
          </el-form-item>
          <el-button type="primary" :loading="saving" @click="save">修改登录密码</el-button>
        </el-form>
        <div class="divider"></div>
        <div class="hint">
          仅管理员可进入本页。密码至少 8 位，且不能与用户名相同；修改成功后需重新登录。用户与权限请在「用户管理」中配置。
        </div>
      </div>
    </div>

    <div class="card">
      <h4>扫描与修复策略</h4>
      <div class="kv">
        <div class="k">修复通过口径</div>
        <div>中危及以上必须修复；复扫要求「自动修复项消失 + 无新增 + 高危/中危 = 0」</div>
        <div class="k">自动推送</div>
        <div>
          Git 来源任务在复扫通过后自动提交并推送（可通过环境变量
          <span class="code-inline">CPCM_FIX_AUTO_PUSH</span> 关闭）；推送失败可在修复复核页手动重试。
        </div>
        <div class="k">Git 缓存</div>
        <div class="hint">本地裸库缓存（TTL 可配置）；进入仓库列表后台预热。</div>
        <div class="k">排除目录</div>
        <div class="hint">node_modules、target、dist、.git、build、vendor 等。</div>
      </div>
    </div>

    <div class="card">
      <h4>关于</h4>
      <div class="kv">
        <div class="k">系统名称</div>
        <div>{{ appInfo.name }}</div>
        <div class="k">版本</div>
        <div>{{ appInfo.version }}</div>
        <div class="k">版权</div>
        <div class="hint">{{ appInfo.copyright }}</div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted, computed } from 'vue'
import { ElMessage } from 'element-plus'
import request from '../utils/request'
import { appInfo, loadAppInfo } from '../config/app'

const pwd = ref({ oldPassword: '', newPassword: '', confirm: '' })
const saving = ref(false)
const refreshing = ref(false)
const licenseLoaded = ref(false)
const license = ref({})
const machineCode = ref('')
const expireText = computed(() => {
  const e = license.value.expire
  if (!e) return '—'
  return e.toUpperCase() === 'NEVER' ? '永久' : e
})

const load = async () => {
  refreshing.value = true
  try {
    license.value = await request.get('/license/status')
    machineCode.value = license.value.machineCode || (await request.get('/license/machine-code')).code
  } catch (e) { /* 请求层已提示 */ } finally {
    refreshing.value = false
    licenseLoaded.value = true
  }
}

const save = async () => {
  if (!pwd.value.oldPassword) { ElMessage.error('请输入原密码'); return }
  if (!pwd.value.newPassword || pwd.value.newPassword.length < 8) {
    ElMessage.error('新密码至少 8 位'); return
  }
  if (pwd.value.newPassword !== pwd.value.confirm) {
    ElMessage.error('两次输入的新密码不一致'); return
  }
  saving.value = true
  try {
    await request.post('/auth/password', { oldPassword: pwd.value.oldPassword, newPassword: pwd.value.newPassword })
    ElMessage.success('密码修改成功，请重新登录')
    pwd.value = { oldPassword: '', newPassword: '', confirm: '' }
    await request.post('/auth/logout').catch(() => {})
    setTimeout(() => { location.href = '/login' }, 600)
  } catch (e) { ElMessage.error(e.message) } finally { saving.value = false }
}

onMounted(() => { loadAppInfo(); load() })
</script>

<style scoped>
/* 表单标签与原型 .field > label 的层级一致：13px 灰字、紧凑间距 */
:deep(.el-form-item) { margin-bottom: 14px; }
:deep(.el-form-item__label) { color: var(--text-2); font-size: 13px; padding-bottom: 4px; }
</style>
