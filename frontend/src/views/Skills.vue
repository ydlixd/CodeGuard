<template>
  <div>
    <div class="crumb">首页 / <b>技能管理</b></div>

    <!-- add by ydlixd 20261209：顶部精简——去掉三段重复说明与「已扫描目录」长文本（改为卡片悬停提示），
         查询条件与操作按钮合并为一行，避免头部占掉半个屏幕。 -->
    <div class="card" :title="dirs.length ? ('技能目录：' + dirs.join(' ｜ ')) : ''">
      <div class="card-head">
        <div>
          <h3>技能库（{{ groups.length }} 个技能 / {{ totalRules }} 条规则）</h3>
          <div class="hint">按「行业 → 类别」归类，点「明细规则」可查看并逐条启停审查规则。</div>
        </div>
      </div>

      <!-- 查询条件 + 操作按钮：一行显示 -->
      <div class="inline-form skills-toolbar">
        <div class="field">
          <label>行业</label>
          <el-select v-model="fIndustry" placeholder="全部行业" clearable style="width:150px">
            <el-option v-for="i in industries" :key="i" :label="i" :value="i" />
          </el-select>
        </div>
        <div class="field">
          <label>类别</label>
          <el-select v-model="fCategory" placeholder="全部类别" clearable style="width:150px">
            <el-option v-for="c in categories" :key="c" :label="c" :value="c" />
          </el-select>
        </div>
        <div class="field">
          <label>关键字</label>
          <el-input v-model="keyword" placeholder="技能名 / 编号 / 说明" clearable style="width:190px" />
        </div>
        <el-button @click="resetFilter">重置</el-button>
        <span class="hint nowrap">当前 {{ filtered.length }} 个技能</span>
        <span class="tb-spacer"></span>
        <!-- add by ydlixd 20261208：分类一键展开 / 一键收缩 -->
        <el-button size="small" plain @click="toggleAllCats(true)">⤢ 展开</el-button>
        <el-button size="small" plain @click="toggleAllCats(false)">⤡ 收缩</el-button>
        <template v-if="canEdit">
          <el-button size="small" :loading="loading" @click="reload">⟳ 重载</el-button>
          <el-button size="small" type="success" @click="batch(true)">批量启用</el-button>
          <el-button size="small" type="warning" plain @click="batch(false)">批量停用</el-button>
        </template>
      </div>

      <div class="banner info" style="margin:10px 0 0" v-if="!canEdit">
        技能管理仅管理员有权限操作，当前为只读浏览。
      </div>
    </div>

    <!-- 按行业 → 类别分组 -->
    <div v-loading="loading">
      <div class="card industry-card" v-for="ind in tree" :key="ind.industry">
        <div class="industry-head">
          <div class="industry-title">
            <span class="tag" :class="industryClass(ind.industry)">{{ ind.industry }}</span>
            <b>{{ ind.industry }}</b>
            <span class="hint">{{ ind.count }} 个技能 · {{ ind.ruleCount }} 条规则</span>
          </div>
          <span class="hint">{{ ind.cats.length }} 个类别</span>
        </div>

        <div class="cat-block" v-for="cat in ind.cats" :key="ind.industry + '|' + cat.name">
          <div class="cat-head" @click="toggleCat(cat.name)">
            <span class="cat-arrow">{{ isCatOpen(cat.name) ? '▾' : '▸' }}</span>
            <span class="cat-dot" :class="catClass(cat.name)"></span>
            <b>{{ cat.name }}</b>
            <span class="hint">{{ cat.rows.length }} 个技能</span>
          </div>
          <div class="table-wrap" v-show="isCatOpen(cat.name)">
            <table class="table skills-table">
              <colgroup>
                <col v-if="canEdit" style="width:38px" />
                <col style="width:32%" />
                <col style="width:90px" />
                <col style="width:78px" />
                <col style="width:86px" />
                <col />
                <col style="width:104px" />
              </colgroup>
              <thead>
                <tr>
                  <th v-if="canEdit">
                    <el-checkbox :model-value="cat.rows.every(r => selectedIds.includes(r.id))"
                                 :indeterminate="cat.rows.some(r => selectedIds.includes(r.id)) && !cat.rows.every(r => selectedIds.includes(r.id))"
                                 @change="v => toggleCatSelect(cat.rows, v)" />
                  </th>
                  <th>技能</th>
                  <th class="nowrap">适用端</th>
                  <th class="nowrap">规则数</th>
                  <th class="nowrap">启用</th>
                  <th>说明</th>
                  <th class="ops">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="g in cat.rows" :key="g.id">
                  <td v-if="canEdit">
                    <el-checkbox :model-value="selectedIds.includes(g.id)" @change="v => toggleSelect(g.id, v)" />
                  </td>
                  <td>
                    <b class="skill-name" :title="g.name">{{ g.name }}</b>
                    <div class="mini-note">
                      {{ g.id }}<span v-if="g.skillPack"> · 技能包</span>
                    </div>
                  </td>
                  <td class="hint nowrap">{{ g.side || '—' }}</td>
                  <!-- add by ydlixd 20261208：规则数按「明细规则总数」统计（规则 + 组件漏洞条目），
                       与弹窗里的明细行数保持一致，避免列表 11 / 明细 47 这种不一致 -->
                  <td class="nowrap">
                    <b :title="ruleCountTip(g)">{{ ruleTotal(g) }}</b>
                  </td>
                  <td class="nowrap">
                    <el-switch v-model="g.enabled" :disabled="!canEdit" @change="toggleSkill(g)" />
                  </td>
                  <td class="hint">
                    <div class="ell" :title="g.description">{{ g.description || '—' }}</div>
                    <!-- add by ydlixd 20261208：组件扫描技能的漏洞库信息从独立卡片迁入技能行 -->
                    <div class="mini-note" v-if="ecoOf(g)">
                      漏洞库 <b>{{ scaCount(ecoOf(g)) }}</b> 条 · 生态 {{ ecoOf(g) }}
                      <span v-if="sca.entries">（总 {{ sca.entries }} 条）</span>
                    </div>
                  </td>
                  <td class="ops">
                    <el-button link type="primary" @click="showRules(g)">明细规则</el-button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </div>
      <div class="card empty" v-if="!tree.length && !loading">没有符合条件的技能</div>
    </div>

    <!-- 明细规则：逐条启停 -->
    <el-dialog v-model="rulesDialog" :title="rulesTitle" width="1080px" top="6vh">
      <div class="hint" style="margin-bottom:10px">{{ currentSkill?.description || '' }}</div>
      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>编号</th>
              <th>审查规则</th>
              <th>类别</th>
              <th>级别</th>
              <th>规则内容 / 风险说明</th>
              <th>整改建议</th>
              <th>启用</th>
            </tr>
          </thead>
          <tbody>
            <!-- add by ydlixd 20261208：组件漏洞条目与规则同表展示（组件条目排在最上面） -->
            <tr v-for="r in combinedRules" :key="r._key || ('r' + r.id)">
              <td><span class="code-inline">{{ r.ruleId || '—' }}</span></td>
              <td>
                <b>{{ r.title }}</b>
                <div class="mini-note" v-if="r._sca">组件漏洞 · {{ r.package }}</div>
              </td>
              <td class="hint">{{ r.category || '—' }}</td>
              <td><span class="tag" :class="sevClass(r.severity)">{{ r.severity || '—' }}</span></td>
              <td class="hint ell" :title="r.description">{{ r.description || '—' }}</td>
              <td class="hint ell" :title="r.remediation">{{ r.remediation || '—' }}</td>
              <td>
                <el-switch v-if="r._sca" :model-value="!r.disabled" :disabled="!canEdit"
                           @change="v => toggleSca(r, v)" />
                <el-switch v-else v-model="r.enabled" :disabled="!canEdit" @change="toggleRule(r)" />
              </td>
            </tr>
            <tr v-if="!combinedRules.length">
              <td colspan="7" class="empty">该技能无明细规则（整技能启用/停用）</td>
            </tr>
          </tbody>
        </table>
      </div>
      <!-- add by ydlixd 20261208：取消独立「组件漏洞明细」区块，条目已合并进上方明细规则表；
           这里只保留漏洞库来源与重新加载入口 -->
      <div class="sca-bar" v-if="ecoOf(currentSkill)">
        <span class="hint">
          组件漏洞库：{{ ecoOf(currentSkill) }} · 启用
          <b>{{ scaActiveCount }}</b> / {{ scaRows.length }} 条（来源 <span class="code-inline">{{ sca.source || '—' }}</span>，
          加载于 {{ sca.loadedAt || '—' }}）
        </span>
        <el-button size="small" plain :loading="scaLoading" :disabled="!canEdit" @click="reloadSca">重新加载漏洞库</el-button>
      </div>

      <div class="hint" style="margin-top:10px">
        逐条规则可单独启停；停用后该规则不参与扫描，但技能本身仍可在扫描类型中匹配到。开关修改后立即生效。
      </div>
      <template #footer>
        <el-button @click="rulesDialog = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import request from '../utils/request'
import { useUserStore } from '../stores/user'

const store = useUserStore()
const canEdit = computed(() => store.isAdmin)
const groups = ref([])
const selectedIds = ref([])
const dirs = ref([])
const sca = ref({})
const loading = ref(false)
const scaLoading = ref(false)
const rulesDialog = ref(false)
const currentId = ref('')

const fIndustry = ref('')
const fCategory = ref('')
// add by ydlixd 20261208：类别折叠状态，key 为类别名（默认展开）
const closedCats = ref(new Set())
const keyword = ref('')

/* 行业与类别的固定展示顺序：先通用，再金融行业，最后专项审查包 */
// add by ydlixd 20261208：已删除「报表平台」分类
const INDUSTRY_ORDER = ['通用', '金融·银行', '金融·支付', '安全扫描审查']
const CATEGORY_ORDER = ['安全合规', '异常与日志', '数据库与 SQL', '并发与资源', '事务一致性',
                        '架构分层', '代码质量', '工程化', '依赖治理', '平台约定', '提交规范', '技能包']

const industries = computed(() => {
  const set = new Set(groups.value.map(g => g.industry || '通用'))
  return [...INDUSTRY_ORDER.filter(i => set.has(i)), ...[...set].filter(i => !INDUSTRY_ORDER.includes(i))]
})
const categories = computed(() => {
  const set = new Set(groups.value.map(g => g.category || '其他'))
  return [...CATEGORY_ORDER.filter(c => set.has(c)), ...[...set].filter(c => !CATEGORY_ORDER.includes(c))]
})
// 技能明细总数：普通技能=规则数；组件扫描技能=规则数+该生态漏洞条目数
const ruleTotal = (g) => (g?.rules?.length || 0) + (ecoOf(g) ? scaCount(ecoOf(g)) : 0)
const ruleCountTip = (g) => {
  const base = g?.rules?.length || 0
  const extra = ecoOf(g) ? scaCount(ecoOf(g)) : 0
  return extra > 0
    ? `明细共 ${base + extra} 条：审查规则 ${base} + 组件漏洞条目 ${extra}`
    : `明细共 ${base} 条`
}
const totalRules = computed(() => groups.value.reduce((n, g) => n + ruleTotal(g), 0))

const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return groups.value.filter(g => {
    if (fIndustry.value && (g.industry || '通用') !== fIndustry.value) return false
    if (fCategory.value && (g.category || '其他') !== fCategory.value) return false
    if (!kw) return true
    return ((g.name || '') + (g.id || '') + (g.description || '')).toLowerCase().includes(kw)
  })
})

/** 两级分组：行业 → 类别 → 技能行 */
const tree = computed(() => {
  const byInd = new Map()
  for (const g of filtered.value) {
    const ind = g.industry || '通用'
    const cat = g.category || '其他'
    if (!byInd.has(ind)) byInd.set(ind, new Map())
    const m = byInd.get(ind)
    if (!m.has(cat)) m.set(cat, [])
    m.get(cat).push(g)
  }
  const order = (arr, seq) => [...seq.filter(x => arr.includes(x)), ...arr.filter(x => !seq.includes(x))]
  return order([...byInd.keys()], INDUSTRY_ORDER).map(ind => {
    const cats = byInd.get(ind)
    const rows = [...cats.values()].flat()
    return {
      industry: ind,
      count: rows.length,
      ruleCount: rows.reduce((n, g) => n + ruleTotal(g), 0),
      cats: order([...cats.keys()], CATEGORY_ORDER).map(name => ({ name, rows: cats.get(name) }))
    }
  })
})

const currentSkill = computed(() => groups.value.find(g => g.id === currentId.value) || null)
const currentRules = computed(() => currentSkill.value?.rules || [])
/**
 * add by ydlixd 20261208：把组件漏洞条目规范成与「明细规则」一致的行结构，
 * 排在规则前面统一展示；启用开关走 SCA 条目级启停（t_setting: sca.disabled）。
 */
const combinedRules = computed(() => {
  const sca = scaRows.value.map((r, i) => ({
    _sca: true,
    _key: 'sca-' + (r.key || i),
    key: r.key,
    disabled: r.disabled,
    ruleId: r.cve || 'SCA',
    title: (r.package || '') + (r.title ? '：' + r.title : ''),
    package: r.package,
    category: '依赖治理',
    severity: r.severity,
    // add by ydlixd 20261208：该列改为引擎实际执行的匹配条件，明确「会不会触发、在哪触发」
    description: '匹配条件：' + (r.matchExpr || ('组件 ' + (r.package || '—') + ' 且版本 ∈ '
        + ((r.affected || []).join(' 或 ') || '*')))
      + '；命中来源：' + (r.manifest || '依赖清单')
      + (r.title ? '；风险：' + r.title : ''),
    // add by ydlixd 20261208：整改建议需说明「现有版本漏洞 / 建议修复版本 / 最新稳定版本」三要素
    remediation: '现有版本漏洞：命中 ' + (r.cve || '该漏洞')
      + '（受影响 ' + ((r.affected || []).join(' / ') || '—') + '）；'
      + '建议修复版本：' + (r.fix || '升级到无已知漏洞的稳定版') + '；'
      + '最新稳定版本：' + (r.latest || r.fix || '—')
      + (r.fixHint ? '（' + r.fixHint + '）' : '')
  }))
  return [...sca, ...currentRules.value.map(r => ({ ...r, _key: 'rule-' + r.id }))]
})
// add by ydlixd 20261208：弹窗标题也按「明细总数」显示（含组件漏洞条目），与表格行数一致
const rulesTitle = computed(() => currentSkill.value
  ? currentSkill.value.name + ' · 明细规则（' + combinedRules.value.length + '）'
  : '明细规则')

const load = async () => {
  loading.value = true
  try {
    const skills = (await request.get('/skills')).skills || []
    const data = await Promise.all(skills.map(async s => ({
      ...s,
      rules: (await request.get('/skills/' + encodeURIComponent(s.id) + '/rules')).rules || []
    })))
    groups.value = data
    selectedIds.value = []
    dirs.value = (await request.get('/skills/dirs').catch(() => ({ dirs: [] }))).dirs || []
    sca.value = (await request.get('/skills/sca-db').catch(() => ({}))) || {}
  } finally { loading.value = false }
}

const resetFilter = () => { fIndustry.value = ''; fCategory.value = ''; keyword.value = '' }

const isCatOpen = (name) => !closedCats.value.has(name)
const toggleCat = (name) => {
  const next = new Set(closedCats.value)
  if (next.has(name)) next.delete(name)
  else next.add(name)
  closedCats.value = next
}
/** 一键展开/收缩：作用于当前筛选结果里的所有类别 */
const toggleAllCats = (open) => {
  if (open) closedCats.value = new Set()
  else closedCats.value = new Set(categories.value)
}

const toggleSelect = (id, v) => {
  selectedIds.value = v
    ? [...new Set([...selectedIds.value, id])]
    : selectedIds.value.filter(x => x !== id)
}
const toggleCatSelect = (rows, v) => {
  const ids = rows.map(r => r.id)
  selectedIds.value = v
    ? [...new Set([...selectedIds.value, ...ids])]
    : selectedIds.value.filter(x => !ids.includes(x))
}

const showRules = row => { currentId.value = row.id; rulesDialog.value = true }

const toggleSkill = async row => {
  try {
    await request.post('/skills/' + encodeURIComponent(row.id) + '/toggle', { enabled: row.enabled })
  } catch (e) { row.enabled = !row.enabled; ElMessage.error(e.message) }
}
const toggleRule = async rule => {
  try {
    await request.post('/skills/rule/' + rule.id + '/toggle', { enabled: rule.enabled })
  } catch (e) { rule.enabled = !rule.enabled; ElMessage.error(e.message) }
}

const batch = async (enabled) => {
  const targets = selectedIds.value.length
    ? groups.value.filter(g => selectedIds.value.includes(g.id))
    : filtered.value
  if (!targets.length) return
  loading.value = true
  try {
    for (const g of targets) {
      await request.post('/skills/' + encodeURIComponent(g.id) + '/toggle', { enabled })
      g.enabled = enabled
      for (const r of g.rules) {
        if (r.enabled !== enabled) {
          await request.post('/skills/rule/' + r.id + '/toggle', { enabled })
          r.enabled = enabled
        }
      }
    }
    ElMessage.success((enabled ? '已批量启用 ' : '已批量停用 ') + targets.length + ' 个技能')
  } catch (e) { ElMessage.error(e.message) } finally { loading.value = false }
}

const reload = async () => {
  loading.value = true
  try {
    await request.post('/skills/refresh')
    await load()
    ElMessage.success('技能目录与组件漏洞库已重新加载')
  } catch (e) { ElMessage.error(e.message) } finally { loading.value = false }
}

const reloadSca = async () => {
  scaLoading.value = true
  try {
    sca.value = (await request.post('/skills/sca-db/reload')) || {}
    ElMessage.success('组件漏洞库已重新加载')
  } catch (e) { ElMessage.error(e.message) } finally { scaLoading.value = false }
}

// add by ydlixd 20261208：组件扫描技能 → 漏洞库生态映射
const ECO_BY_SKILL = { 'MVN-DEP': 'maven', 'NPM-DEP': 'npm', 'PIP-DEP': 'pypi', 'GO-DEP': 'golang' }
const ecoOf = (row) => (row && ECO_BY_SKILL[row.id]) || ''
const scaItems = computed(() => (sca.value?.items || []))
const scaRows = computed(() => {
  const eco = ecoOf(currentSkill.value)
  return eco ? scaItems.value.filter(x => x.ecosystem === eco) : []
})
const scaCount = (eco) => scaItems.value.filter(x => x.ecosystem === eco).length
const scaActiveCount = computed(() => scaRows.value.filter(x => !x.disabled).length)
/** 逐条启用/停用：写回后端 t_setting，扫描时立即生效 */
const toggleSca = async (row, enabled) => {
  const prev = row.disabled
  row.disabled = !enabled
  try {
    sca.value = (await request.post('/skills/sca-db/toggle', { key: row.key, disabled: !enabled })) || sca.value
    ElMessage.success(enabled ? '已启用该漏洞条目' : '已停用该漏洞条目')
  } catch (e) {
    row.disabled = prev
    ElMessage.error(e.message)
  }
}
const catClass = (c) => {
  const s = c || ''
  if (/依赖|组件|工程/.test(s)) return 'orange'
  if (/安全/.test(s)) return 'red'
  if (/SQL/.test(s)) return 'blue'
  return 'gray'
}
const industryClass = (i) => {
  if (!i || i === '通用') return 'gray'
  if (i.indexOf('金融') === 0) return 'red'
  if (i === '报表平台') return 'blue'
  return 'orange'
}
const sevClass = sev => ({ '高': 'red', '中': 'orange', '低': 'blue', '提示': 'gray' }[sev] || 'gray')

onMounted(load)
</script>

<style scoped>
:deep(.el-checkbox) { margin-right: 0; }

/* add by ydlixd 20261209：查询条件与操作按钮一行布局 */
.skills-toolbar { margin-top: 12px; align-items: center !important; gap: 8px; }
.skills-toolbar .field { margin-bottom: 0; }
.tb-spacer { flex: 1 1 auto; }
.nowrap { white-space: nowrap; }

/* 行业卡片 */
.industry-card { padding-top: 12px; }
.industry-head {
  display: flex; align-items: center; justify-content: space-between;
  padding-bottom: 10px; margin-bottom: 6px; border-bottom: 1px solid var(--line-2);
}
.industry-title { display: flex; align-items: center; gap: 10px; font-size: 15px; }
.industry-head .hint { font-size: 12.5px; }

/* 类别小节 */
.cat-block { margin-top: 12px; }
.cat-head { display: flex; align-items: center; gap: 8px; margin-bottom: 6px; font-size: 13.5px; cursor: pointer;
  user-select: none; padding: 4px 6px; border-radius: 6px; }
.cat-head:hover { background: #f3f7fc; }
.cat-arrow { width: 14px; color: #8492a6; font-size: 12px; }
.cat-dot { width: 8px; height: 8px; border-radius: 50%; flex: none; background: #909399; }
.cat-dot.red { background: #c0392b; }
.cat-dot.orange { background: #e6a23c; }
.cat-dot.blue { background: #2e75b6; }

/* 技能表：固定列宽，单行显示 */
.skills-table { table-layout: fixed; }
.skills-table .nowrap { white-space: nowrap; }
.skills-table th,
.skills-table td { overflow: hidden; }
.skills-table .skill-name {
  display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.skills-table .ell {
  max-width: none; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
/* add by ydlixd 20261208：组件漏洞库内嵌区块 */
.sca-bar { display: flex; align-items: center; justify-content: space-between; margin-top: 10px;
  padding: 8px 10px; border-radius: 6px; background: #f7f9fc; border: 1px solid #e8edf3; }
.sca-head { display: flex; align-items: center; justify-content: space-between; margin-top: 14px;
  padding-top: 10px; border-top: 1px solid var(--line-2); }
.sca-table { max-height: 320px; overflow: auto; }
.sca-table .table th { position: sticky; top: 0; z-index: 1; }
</style>
