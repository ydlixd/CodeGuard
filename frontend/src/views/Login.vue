<template>
  <div class="login-page">
    <div class="login-card">
      <div class="login-brand">
        <div class="brand-badge">
          <ShieldLogo :size="60" />
        </div>
        <div>
          <h1>{{ appInfo.shortName }}<span class="en">{{ appInfo.nameEn }}</span></h1>
          <div class="sub">代码与安全审计平台</div>
        </div>
      </div>

      <div class="banner warn" style="margin-bottom:12px" v-if="licenseLoaded && !activated">
        系统尚未激活，未激活前无法登录。请先上传厂商签发的授权文件。
      </div>

      <div class="field">
        <label>用户名</label>
        <el-input v-model="form.username" placeholder="请输入用户名" @keyup.enter="login" />
      </div>
      <div class="field">
        <label>密码</label>
        <el-input v-model="form.password" type="password" show-password placeholder="请输入密码" @keyup.enter="login" />
      </div>

      <el-alert v-if="err" :title="err" type="error" show-icon :closable="false" style="margin-bottom:12px" />

      <el-button class="login-submit" type="primary" size="large" :loading="loading" :disabled="!activated" @click="login">
        登 录
      </el-button>

      <!-- 仅在未激活时提示；已激活后不再显示「前往激活」入口 -->
      <div v-if="licenseLoaded && !activated" class="hint" style="text-align:center;margin-top:16px">
        首次使用需联系厂商获取授权文件激活系统
        <el-link type="primary" @click="$router.push('/activate')">前往激活</el-link>
      </div>
    </div>

    <div class="login-foot">
      <div>{{ appInfo.copyright }}</div>
      <div class="v">版本 {{ appInfo.version }}　|　许可状态：{{ licenseLoaded ? (licenseMode === 'community' ? '社区模式' : (activated ? '已激活' : '未激活')) : '读取中…' }}</div>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import request from '../utils/request'
import { useUserStore } from '../stores/user'
import ShieldLogo from '../components/ShieldLogo.vue'
import { appInfo, loadAppInfo } from '../config/app'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()
const form = ref({ username: 'admin', password: '' })
const err = ref('')
const loading = ref(false)
const activated = ref(false)
const licenseLoaded = ref(false)
const licenseMode = ref('')

onMounted(async () => {
  loadAppInfo()
  try {
    const s = await request.get('/license/status')
    activated.value = !!s.activated
    licenseMode.value = s.mode || ''
  }
  catch (e) { activated.value = false }
  finally { licenseLoaded.value = true }
})

/** 只接受站内相对路径，避免 redirect 参数被用作开放重定向。 */
const safeRedirect = () => {
  const r = route.query.redirect
  return typeof r === 'string' && r.startsWith('/') && !r.startsWith('//') ? r : '/dashboard'
}

const login = async () => {
  err.value = ''
  if (!activated.value) {
    err.value = licenseLoaded.value ? '系统尚未激活，未激活前无法登录' : '正在读取授权状态，请稍候'
    return
  }
  loading.value = true
  try {
    const data = await request.post('/auth/login', form.value)
    userStore.set(data)
    if (!data.activated) { router.push('/activate'); return }
    router.push(safeRedirect())
  } catch (e) { err.value = e.message } finally { loading.value = false }
}
</script>

<style scoped>
/* 登录页版式复用 proto.css 的 .login-page / .login-card / .login-foot，仅补按钮整行宽 */
.login-submit { width: 100%; }

/* 品牌图标：深色盾牌 + 深色磨砂底座，不用白色底 */
.brand-badge {
  flex: none;
  width: 84px; height: 84px; border-radius: 20px;
  display: flex; align-items: center; justify-content: center;
  background: radial-gradient(120% 120% at 30% 20%, #14304f 0%, #0a1a2e 60%, #06101d 100%);
  box-shadow: 0 10px 24px rgba(8, 24, 45, .35), inset 0 0 0 1px rgba(120, 180, 255, .18);
}
</style>
