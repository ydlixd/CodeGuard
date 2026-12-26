<template>
  <div class="login-page">
    <div class="login-card" style="width:560px">
      <div class="login-brand">
        <div class="brand-badge"><ShieldLogo :size="52" /></div>
        <div>
          <h1 style="font-size:26px">激活 {{ appInfo.shortName }}</h1>
          <div class="sub">上传厂商签发的授权文件（.lic / license.txt）</div>
        </div>
      </div>

      <div class="kv" style="margin-bottom:16px">
        <div class="k">机器码</div>
        <div>
          <span class="code-inline mc">{{ machineCode || '正在读取…' }}</span>
          <el-button link type="primary" size="small" style="margin-left:6px" @click="copyMachineCode">复制</el-button>
          <div class="hint" style="margin-top:4px">
            由系统根据本机网卡 MAC 与主机名自动生成，<b>不可编辑</b>；请将此码完整提供给厂商。
          </div>
        </div>
        <div class="k">当前状态</div>
        <div>
          <span class="tag" :class="activated ? 'green' : 'orange'">{{ activated ? '已激活' : '未激活' }}</span>
          <span class="hint" style="margin-left:8px">{{ activated ? '系统可正常登录使用' : '未激活前无法登录系统' }}</span>
        </div>
      </div>

      <div class="field">
        <label>授权文件</label>
        <el-upload :auto-upload="false" :limit="1" accept=".txt,.lic,.key" @change="onFile">
          <el-button size="small">选择授权文件</el-button>
        </el-upload>
      </div>

      <div class="field">
        <label>授权文件内容（或直接粘贴）</label>
        <el-input v-model="licenseText" type="textarea" :rows="3" placeholder="也可直接粘贴授权文件内容（CPCM-LIC-V3|...）" />
      </div>

      <div class="field">
        <label>客户名称（可留空）</label>
        <el-input v-model="customer" placeholder="留空时以授权文件内名称为准" />
      </div>

      <div class="row">
        <el-button type="primary" :loading="loading" @click="activate">提交激活</el-button>
        <el-button @click="$router.push('/login')">返回登录</el-button>
      </div>

      <div class="subpanel" v-if="macs.length">
        <div class="row" style="justify-content:space-between">
          <span class="hint">网卡 MAC（辅助核对，不作为授权依据）</span>
          <el-button link type="primary" size="small" @click="copyMacs">复制</el-button>
        </div>
        <div class="hint" style="margin-top:6px;font-family:Consolas,Monaco,monospace">
          {{ macs.join(' , ') }}
        </div>
      </div>
    </div>

    <div class="login-foot">
      <div>{{ appInfo.copyright }}</div>
      <div class="v">版本 {{ appInfo.version }}</div>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted, computed } from 'vue'
import { ElMessage } from 'element-plus'
import request from '../utils/request'
import ShieldLogo from '../components/ShieldLogo.vue'
import { appInfo, loadAppInfo } from '../config/app'

const machineCode = ref('')
const macs = ref([])
const licenseText = ref('')
const customer = ref('')
const status = ref('INACTIVE')
const loading = ref(false)
const activated = computed(() => status.value === 'ACTIVE')

const load = async () => {
  try {
    const s = await request.get('/license/status')
    machineCode.value = s.machineCode || ''
    // 网卡 MAC 只对已登录会话下发（后端已按会话裁剪），未登录时为 undefined
    macs.value = s.macs || []
    status.value = s.status || 'INACTIVE'
  } catch (e) { /* 请求层已提示 */ }
}

onMounted(() => { loadAppInfo(); load() })

const copyMachineCode = async () => {
  if (!machineCode.value) return
  await navigator.clipboard.writeText(machineCode.value)
  ElMessage.success('已复制本机机器码，请提供给厂商')
}
const copyMacs = async () => {
  await navigator.clipboard.writeText(macs.value.join(', '))
  ElMessage.success('已复制网卡 MAC')
}
const onFile = async (file) => {
  if (file && file.raw) licenseText.value = await file.raw.text()
}
const activate = async () => {
  loading.value = true
  try {
    await request.post('/license/activate', { licenseKey: licenseText.value, customer: customer.value })
    ElMessage.success('系统激活成功，请返回登录')
    await load()
  } catch (e) { ElMessage.error(e.message) } finally { loading.value = false }
}
</script>

<style scoped>
.mc { font-size: 13.5px; letter-spacing: .6px; }
/* 品牌图标：深色盾牌底座，不使用白色底 */
.brand-badge {
  flex: none; width: 72px; height: 72px; border-radius: 18px;
  display: flex; align-items: center; justify-content: center;
  background: radial-gradient(120% 120% at 30% 20%, #14304f 0%, #0a1a2e 60%, #06101d 100%);
  box-shadow: 0 10px 24px rgba(8, 24, 45, .35), inset 0 0 0 1px rgba(120, 180, 255, .18);
}
</style>
