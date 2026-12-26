<!-- add by ydlixd 20261210 复核：以下规则在本文件为误报，已确认。codeguard:ignore-file PAY-008 -->
<template>
  <div>
    <div class="crumb">首页 / <b>模型配置</b></div>

    <div class="card">
      <div class="card-head">
        <div>
          <h3>模型配置（联网模式审计）</h3>
          <div class="hint">登录时自动检测请求地址是否可达；可达即联网模式，「AI 复审」按钮可用——扫描完成后可手动对中危及以上问题做一次大模型复核。</div>
        </div>
        <el-button size="small" :loading="modelTesting" @click="recheck">⟳ 重新检测</el-button>
      </div>

      <div class="banner" :class="model.online ? 'info' : 'warn'" style="margin-top:10px">
        当前：<b>{{ model.online ? '联网模式' : '离线模式' }}</b>　·　{{ model.reason }}
        <template v-if="model.online && model.model">　·　模型 <span class="code-inline">{{ model.model }}</span></template>
      </div>

      <el-form :model="model" label-width="100px" style="max-width:720px;margin-top:10px">
        <el-form-item label="请求地址">
          <el-input v-model="model.baseUrl" placeholder="例如：https://ark.cn-beijing.volces.com/api/compatible" />
          <div class="hint">可填基地址（自动补 /v1/messages 或 /v1/chat/completions），也可填完整接口地址。</div>
        </el-form-item>
        <el-form-item label="接口协议">
          <el-select v-model="model.protocol" style="width:280px">
            <el-option label="Anthropic（/v1/messages）" value="anthropic" />
            <el-option label="OpenAI（/v1/chat/completions）" value="openai" />
          </el-select>
        </el-form-item>
        <el-form-item label="模型名称">
          <el-input v-model="model.model" placeholder="例如：deepseek-v4-1-flash-261017" />
        </el-form-item>
        <el-form-item label="密钥">
          <el-input v-model="model.apiKey" type="password" show-password
                    :placeholder="model.hasKey ? ('已保存 ' + model.keyMasked + '，留空表示不修改') : '请输入 API Key'" />
          <div class="hint" v-if="model.hasKey">密钥以 AES-GCM 密文保存，界面与接口都不回显明文。</div>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="model.enabled" />
          <span class="hint" style="margin-left:10px">关闭后强制按离线模式扫描</span>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="modelSaving" @click="saveModel">保存配置</el-button>
          <el-button :loading="modelTesting" @click="testModel">测试连接</el-button>
          <el-button type="danger" plain @click="clearModel">清除配置</el-button>
        </el-form-item>
      </el-form>

      <div v-if="lastTest" class="hint" :style="{ color: lastTest.ok ? '#2e9e5b' : '#c0392b' }">
        测试结果：{{ lastTest.message }}<template v-if="lastTest.ok">（{{ lastTest.elapsedMs }} ms）</template>
      </div>
    </div>

    <div class="banner info">
      <b>联网模式</b>：先执行「技能管理」中的本地规则扫描，再把命中的中危及以上问题连同代码上下文交大模型逐条复核，
      复核结论与修复建议写回原问题；模型调用失败会自动降级为离线扫描。<br />
      <b>离线模式</b>：全部规则在本机执行，被审代码不出内网；适用于内网 / 断网环境。
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import request from '../utils/request'

const model = ref({
  baseUrl: '', model: '', protocol: 'anthropic', enabled: true,
  hasKey: false, keyMasked: '', online: false, reason: '尚未检测', apiKey: ''
})
const modelSaving = ref(false)
const modelTesting = ref(false)
const lastTest = ref(null)

const loadModel = async () => {
  try {
    const m = await request.get('/model/config')
    model.value = { ...m, apiKey: '' }
  } catch (e) { /* 请求层已提示 */ }
}

const saveModel = async () => {
  if (!model.value.baseUrl || !model.value.baseUrl.trim()) { ElMessage.error('请填写请求地址'); return }
  if (!model.value.model || !model.value.model.trim()) { ElMessage.error('请填写模型名称'); return }
  modelSaving.value = true
  try {
    const body = {
      baseUrl: model.value.baseUrl.trim(),
      model: model.value.model.trim(),
      protocol: model.value.protocol,
      enabled: model.value.enabled
    }
    // add by ydlixd 20261208 原问题：INDUSTRY-PAYMENT-SEC 把本行当作「渠道密钥硬编码」；
    // 说明：这是表单字段处理——密钥由用户在页面输入、仅保存时透传给后端（后端 AES-GCM 加密落库），
    // 源码里没有任何硬编码密钥，属扫描误报，逻辑保持不变。
    if (model.value.apiKey && model.value.apiKey.trim()) body.apiKey = model.value.apiKey.trim()
    const m = await request.post('/model/config', body)
    model.value = { ...m, apiKey: '' }
    lastTest.value = null
    ElMessage.success(m.online ? '配置已保存，当前为联网模式' : '配置已保存，当前为离线模式')
  } catch (e) { ElMessage.error(e.message) } finally { modelSaving.value = false }
}

const testModel = async () => {
  modelTesting.value = true
  try {
    // add by ydlixd 20261209：直接测试表单当前值（含尚未保存的地址/模型/密钥），且不再刷新表单，
    // 避免「填完点测试连接，输入被清空」。
    const r = await request.post('/model/test', {
      baseUrl: (model.value.baseUrl || '').trim(),
      model: (model.value.model || '').trim(),
      protocol: model.value.protocol,
      apiKey: (model.value.apiKey || '').trim()
    })
    lastTest.value = r
    if (r.ok) ElMessage.success('连接成功（' + r.elapsedMs + 'ms）')
    else ElMessage.error(r.message)
  } catch (e) { ElMessage.error(e.message) } finally { modelTesting.value = false }
}

const recheck = async () => {
  modelTesting.value = true
  try {
    await loadModel()
    ElMessage.success(model.value.online ? '当前为联网模式' : '当前为离线模式')
  } catch (e) { ElMessage.error(e.message) } finally { modelTesting.value = false }
}

/** 清空模型配置：恢复纯离线运行。 */
const clearModel = async () => {
  try {
    await ElMessageBox.confirm('清空后系统按离线模式运行（只用本地技能规则），确认清空模型配置？', '清空模型配置', { type: 'warning' })
  } catch (e) { return }
  try {
    const m = await request.delete('/model/config')
    model.value = { ...m, apiKey: '' }
    lastTest.value = null
    ElMessage.success('模型配置已清空，当前为离线模式')
  } catch (e) { ElMessage.error(e.message) }
}

onMounted(loadModel)
</script>
