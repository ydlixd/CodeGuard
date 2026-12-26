<template>
  <div>
    <div class="crumb">首页 / <b>使用说明</b></div>

    <div class="card">
      <div class="card-head">
        <div>
          <h3>系统使用流程</h3>
          <div class="hint">点击任意节点可直接进入对应功能页面；当前账号无权限的节点为灰色不可点。</div>
        </div>
        <el-tag type="info" effect="plain">共 {{ nodeCount }} 个功能节点</el-tag>
      </div>

      <div class="flow">
        <template v-for="(row, ri) in rows" :key="'r' + ri">
          <div class="flow-row">
            <template v-for="(n, ni) in row" :key="n.key">
              <div class="node" :class="{ disabled: !n.allow }" :title="n.tip || n.desc" @click="go(n)">
                <el-icon class="ic"><component :is="n.icon" /></el-icon>
                <div class="t">{{ n.title }}</div>
                <div class="d">{{ n.desc }}</div>
              </div>
              <el-icon v-if="ni < row.length - 1" class="arrow"><Right /></el-icon>
            </template>
          </div>
          <div class="flow-down" v-if="ri < rows.length - 1">
            <el-icon><Bottom /></el-icon>
          </div>
        </template>
      </div>

      <div class="banner info" style="margin-top:14px">
        推荐顺序：先在「项目管理」建项目 → 「仓库接入」绑定 Git / SVN 仓库 → 「扫描任务」选择分支或路径（及提交/版本）发起扫描 →
        完成后在「问题列表 / 图形分析」查看结果 → 「下载报告」导出 Word / Excel / PDF。
        扫描固定使用本地技能规则；联网环境下可对已完成任务点「AI 复审」，把中危及以上问题交大模型复核后再更新结果与报告。
      </div>
    </div>

    <div class="card">
      <h4>常见问题</h4>
      <div class="faq">
        <div class="qa"><b>Q：系统提示未激活？</b><div>在「激活」页复制本机机器码，联系厂商签发授权文件后激活；激活前无法登录。</div></div>
        <div class="qa"><b>Q：仓库保存时提示连通性测试未通过？</b><div>先在「仓库接入」里点「连通性测试」确认地址、账号与口令；内网环境可由管理员通过 CPCM_GIT_ALLOWED_HOSTS（Git）、CPCM_SVN_ALLOWED_HOSTS（SVN）配置允许的主机。</div></div>
        <div class="qa"><b>Q：支持 SVN 仓库吗？</b><div>支持。新增仓库时把类型选为「SVN 仓库」并填写 SVN 地址（http/https/svn），发起扫描时选择 trunk / branches / tags 路径，可按版本号筛选；SVN 无本地缓存，扫描时直接导出。服务器需已安装 svn 命令行客户端。</div></div>
        <div class="qa"><b>Q：注释掉的代码会报问题吗？</b><div>不会。扫描会自动识别注释（// 、/* */、#、--、&lt;!-- --&gt; 等），只在注释里出现的命中不产出问题；如需恢复旧口径，可由管理员设置 CPCM_SCAN_IGNORE_COMMENTS=false。</div></div>
        <div class="qa"><b>Q：扫描很慢或卡住怎么办？</b><div>扫描任务支持「暂停 / 继续 / 终止」；大工程可在「扫描配置」里按项目排除无关目录，缩小扫描范围。</div></div>
        <div class="qa"><b>Q：什么时候用联网模式？</b><div>能访问「模型配置」里的模型端点时自动联网：先跑本地规则，再把中危及以上问题交大模型复核；断网/内网自动回退离线规则扫描。</div></div>
        <div class="qa"><b>Q：报告下载有哪些格式？</b><div>分析页「下载报告」可自定义名称并选择 Word / Excel / PDF；PDF 与 Word 使用同一套报告模板。</div></div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { useUserStore } from '../stores/user'
import { Key, DataBoard, Folder, Link, Upload, Operation, Warning, DataAnalysis,
  Download, Setting, Cpu, Document, User, Right, Bottom } from '@element-plus/icons-vue'

const router = useRouter()
const store = useUserStore()

const can = (p) => !p || store.has(p)

const rows = computed(() => [
  [
    { key: 'activate', title: '系统激活', desc: '导入授权文件', icon: Key, to: '/activate', allow: true },
    { key: 'dashboard', title: '工作台', desc: '整体态势与最近任务', icon: DataBoard, to: '/dashboard', allow: can('task:view') },
    { key: 'projects', title: '项目管理', desc: '建项目 / 分配负责人', icon: Folder, to: '/projects', allow: can('task:view') },
    { key: 'repos', title: '仓库接入', desc: '绑定 Git / SVN 仓库与凭据', icon: Link, to: '/repos', allow: can('task:view') }
  ],
  [
    { key: 'scan', title: '发起扫描', desc: '选项目/仓库/分支或路径', icon: Upload, to: '/scan', allow: can('scan:create'), tip: '选择仓库分支/路径后发起扫描' },
    { key: 'control', title: '扫描控制', desc: '暂停 / 继续 / 终止', icon: Operation, to: '/scan', allow: can('scan:create') },
    { key: 'issues', title: '问题列表', desc: '按级别筛选与审计', icon: Warning, to: '/issues', allow: can('task:view') },
    { key: 'analysis', title: '图形分析', desc: '任务结果多维分析', icon: DataAnalysis, to: '/scan', allow: can('task:view'), tip: '在扫描任务上点「分析」进入' }
  ],
  [
    { key: 'download', title: '下载报告', desc: 'Word / Excel / PDF', icon: Download, to: '/scan', allow: can('report:download'), tip: '在任务分析页点「下载报告」' },
    { key: 'skills', title: '技能管理', desc: '规则库与启停', icon: Setting, to: '/skills', allow: store.isAdmin },
    { key: 'model', title: '模型配置', desc: '联网模式大模型', icon: Cpu, to: '/model-config', allow: store.isAdmin },
    { key: 'logs', title: '日志管理', desc: '系统 / 操作 / 模型日志', icon: Document, to: '/logs', allow: store.isAdmin },
    { key: 'users', title: '用户管理', desc: '账号与权限分配', icon: User, to: '/users', allow: store.isAdmin }
  ]
])

const nodeCount = computed(() => rows.value.reduce((n, r) => n + r.length, 0))

const go = (node) => {
  if (!node.allow) return
  router.push(node.to)
}
</script>

<style scoped>
.flow { margin-top: 16px; }
.flow-row { display: flex; align-items: stretch; justify-content: center; gap: 4px; flex-wrap: wrap; }
.node {
  width: 150px; min-height: 92px; padding: 12px 10px; border: 1px solid var(--line, #e8edf3);
  border-radius: 10px; background: #fff; text-align: center; cursor: pointer;
  transition: border-color .15s, box-shadow .15s, transform .15s;
}
.node:hover { border-color: var(--app-primary); box-shadow: 0 4px 14px rgba(30,58,95,.12); transform: translateY(-2px); }
.node .ic { font-size: 24px; color: var(--app-primary); }
.node .t { margin-top: 6px; font-weight: 700; font-size: 13.5px; color: var(--text); }
.node .d { margin-top: 3px; font-size: 12px; color: var(--text-3); line-height: 1.5; }
.node.disabled { opacity: .45; cursor: not-allowed; }
.node.disabled:hover { border-color: var(--line, #e8edf3); box-shadow: none; transform: none; }
.arrow { color: #b9c6d6; font-size: 18px; align-self: center; }
.flow-down { display: flex; justify-content: center; padding: 8px 0; color: #b9c6d6; font-size: 18px; }

.faq { display: grid; gap: 10px; }
.qa { border-left: 3px solid var(--app-primary); background: #f7f9fc; padding: 8px 12px; border-radius: 6px; font-size: 13px; }
.qa b { display: block; margin-bottom: 3px; }
.qa div { color: var(--text-2, #6b7a8f); line-height: 1.7; }
</style>
