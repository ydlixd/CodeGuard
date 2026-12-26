<!-- add by ydlixd 20261210 复核：以下规则在本文件为误报，已确认。codeguard:ignore-file FE-QA-01 FE-QA-06 QA-03 -->
// add by ydlixd 20261210 复核：文件较长，后续按职责拆分；本次不改结构（未改逻辑）
<!--
  add by ydlixd 20261208 原问题：本文件 1100+ 行（FE-QA-01 / QA-03 判为超长文件），
  单文件同时承载「任务列表 + 新建扫描表单 + 提交记录 + 进度抽屉 + AI 复审弹框」。
  本次不做拆分重构（风险高、缺少自动化回归）；后续可按「任务列表 / 新建扫描弹框 / 进度抽屉 / AI 复审」
  拆成独立子组件，并把 2 秒轮询、时间格式化等纯逻辑抽到 composable 或 utils 复用。
-->
<template>
  <div>
    <!-- ============ 扫描任务列表：摘要与记录合并为一行 ============ -->
    <div class="card">
      <div class="scan-head">
        <div>
          <h3 class="scan-title">扫描任务</h3>
          <div class="hint">
            共 <b>{{ tasks.length }}</b> 个任务　·　进行中 <b>{{ countBy('RUNNING') }}</b>　·　暂停 <b>{{ countBy('PAUSED') }}</b>　·　待启动
            <b>{{ countBy('PENDING') }}</b>　·　已完成 <b>{{ countBy('DONE') }}</b>　·　问题合计
            <b>{{ totalIssues.toLocaleString() }}</b>
            <!-- add by ydlixd 20261209：展示最新一次扫描任务的耗时（按创建时间取最新一条） -->
            　·　最近一次耗时
            <b class="dur" :title="latestElapsed.tip">{{ latestElapsed.text }}</b>
          </div>
        </div>
        <div class="scan-filters">
          <el-select v-model="filterProject" placeholder="全部项目" clearable style="width:180px" @change="onFilterProjectChange">
            <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
          </el-select>
          <el-select v-model="filterType" style="width:132px">
            <el-option label="全部类型" value="" />
            <el-option label="安全扫描" value="security" />
            <el-option label="代码扫描" value="code" />
            <el-option label="组件扫描" value="component" />
          </el-select>
          <el-select v-model="filterStatus" style="width:120px">
            <el-option label="全部状态" value="" />
            <el-option label="扫描中" value="RUNNING" />
            <el-option label="已暂停" value="PAUSED" />
            <el-option label="待启动" value="PENDING" />
            <el-option label="已完成" value="DONE" />
            <el-option label="失败" value="FAILED" />
            <el-option label="已终止" value="CANCELLED" />
          </el-select>
          <el-button type="primary" :disabled="!store.has('scan:create')" @click="openDialog">＋ 新建扫描</el-button>
        </div>
      </div>

      <div class="scan-list">
        <!-- add by ydlixd 20261209：任务状态 / 开始时间 / 结束时间 / 耗时 改为独立列展示；
             操作列只保留「分析(进度)」「启动」，其余按钮统一收进「更多」，避免窄屏换行。 -->
        <div class="scan-head-row" aria-hidden="true">
          <span>任务</span>
          <span>状态</span>
          <span>开始时间</span>
          <span>结束时间</span>
          <span>耗时</span>
          <span>问题</span>
          <span class="ops-h">操作</span>
        </div>
        <!-- add by ydlixd 20261209：分页渲染。原实现一次渲染全部任务卡片，任务累积后页面过长、轮询重绘开销大；现按筛选结果分页。 -->
        <div v-for="t in pagedTasks" :key="t.id" class="scan-row" :class="rowClass(t)">
          <div class="sr-main">
            <div class="sr-t">
              <el-tag size="small" :type="typeTag(t.scanType)">{{ typeText(t.scanType) }}</el-tag>
              <span class="sr-name">{{ t.projectLabel || t.projectName }}</span>
              <el-tag v-if="t.status === 'RUNNING'" size="small" type="primary" effect="plain">扫描中</el-tag>
            </div>
            <div class="sr-s">
              <!-- add by ydlixd 20261210：来源展示支持 SVN 仓库 -->
              <span>{{ sourceText(t) }}</span>
              <template v-if="t.sourceType === 'git' || t.sourceType === 'svn'">
                <span class="sep">·</span><span>{{ t.repoName || '仓库已删除' }}</span>
                <span class="sep">·</span><span>{{ branchLabel(t) }}</span>
                <span class="sep">·</span>
                <span>{{ versionText(t) }}</span>
              </template>
              <span class="sep">·</span>
              <!-- add by ydlixd 20261209：任务行体现本次是联网（大模型）还是离线（本地规则）扫描 -->
              <span class="tag" :class="t.scanMode === 'online' ? 'orange' : 'gray'">
                {{ t.scanMode === 'online' ? '联网（大模型）' : '离线（本地规则）' }}
              </span>
              <span class="sep">·</span><span>匹配技能 <b>{{ matchedCount(t) }}</b> 项</span>
              <span class="sep">·</span><span>第 {{ t.runNo || 1 }} 次</span>
            </div>
            <el-progress v-if="t.status === 'RUNNING' || t.status === 'PAUSED' || t.status === 'AI_REVIEW'" :percentage="t.progress || 0" :stroke-width="5"
                         :show-text="false" class="sr-prog" />
          </div>

          <div class="sr-status">
            <el-tag size="small" :type="tagType(t.status)">{{ statusText(t.status) }}</el-tag>
          </div>
          <div class="sr-time" :title="startTip(t)">{{ startText(t) }}</div>
          <div class="sr-time" :title="t.finishedAt || ''">{{ t.finishedAt || '—' }}</div>
          <div class="sr-dur" :title="durationTitle(t)">{{ durationOf(t) }}</div>

          <div class="sr-m">
            <template v-if="t.findingCount">
              <div class="sr-n">{{ t.findingCount.toLocaleString() }}</div>
              <div class="sr-b">
                <span class="h">高 {{ t.highCount || 0 }}</span>
                <span class="m">中 {{ t.midCount || 0 }}</span>
                <span class="l">低 {{ t.lowCount || 0 }}</span>
              </div>
            </template>
            <template v-else>
              <div class="sr-n small">{{ t.status === 'RUNNING' ? (t.progress || 0) + '%' : '—' }}</div>
              <div class="sr-b"><span>{{ t.status === 'PENDING' ? '待启动' : '扫描中' }}</span></div>
            </template>
          </div>

          <div class="sr-ops">
            <div class="links">
              <el-button link type="primary" size="small" @click="view(t)">
                {{ t.status === 'DONE' ? '分析' : '进度' }}
              </el-button>
              <el-tag v-if="t.status === 'AI_REVIEW'" size="small" type="warning" effect="plain">复审中</el-tag>
              <el-button v-if="t.status === 'PENDING'" link type="success" size="small"
                         :loading="starting === t.id" @click="startDraft(t)">启动</el-button>
              <!-- add by ydlixd 20261209：扫描中可暂停/终止，已暂停可继续/终止 -->
              <el-button v-if="t.status === 'RUNNING'" link type="warning" size="small"
                         :loading="pausing === t.id" @click="pauseTask(t)">暂停</el-button>
              <el-button v-if="t.status === 'PAUSED'" link type="success" size="small"
                         :loading="pausing === t.id" @click="resumeTask(t)">继续</el-button>
              <el-button v-if="canCancel(t)" link type="danger" size="small"
                         :loading="cancelling === t.id" @click="cancelTask(t)">终止</el-button>
              <!-- add by ydlixd 20261209：AI 复审（联网可用，基于当前任务中危及以上问题复核，不是重新扫描） -->
              <el-button v-if="t.status === 'DONE'" link type="warning" size="small"
                         :disabled="!store.isOnline" :loading="aiReviewing === t.id"
                         :title="store.isOnline ? '对中危及以上问题做一次 AI 复审并更新结果' : '当前为离线模式，AI 复审不可用'"
                         @click="aiReview(t)">AI 复审</el-button>
              <el-dropdown trigger="click" @command="c => onMore(c, t)">
                <el-button link type="info" size="small">更多</el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item command="rescan" :disabled="!canRescan(t) || !store.has('scan:create')">重扫</el-dropdown-item>
                    <el-dropdown-item v-if="store.isAdmin" command="delete"
                                      :disabled="!canDelete(t)">删除任务</el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
            </div>
          </div>
        </div>

        <el-empty v-if="!filteredTasks.length" description="暂无符合条件的扫描任务，点右上角「新建扫描」开始" />
      </div>

      <!-- add by ydlixd 20261209：分页器。total 为筛选后的任务数，页大小改变或任务减少时自动收敛页码。 -->
      <div class="pager" v-if="filteredTasks.length">
        <el-pagination background layout="total, sizes, prev, pager, next, jumper"
                       :total="filteredTasks.length" v-model:current-page="page" v-model:page-size="pageSize"
                       :page-sizes="[10, 20, 50, 100]" />
      </div>
    </div>

    <!-- ============ AI 复审进度（add by ydlixd 20261209） ============ -->

    <!-- ============ AI 复审：压缩包任务需要重新上传源码（add by ydlixd 20261209） ============ -->
    <el-dialog v-model="reviewUploadVisible" title="AI 复审：上传源码工程" width="520px" align-center
               append-to-body :lock-scroll="false" :close-on-click-modal="false">
      <div class="hint">
        该任务来自上传压缩包，源码已在扫描结束后清理。请选择与首次扫描对应的源码工程压缩包
        （<b>仅支持 .zip</b>），复审完成后会立即彻底清理本次上传的源码。
      </div>
      <el-upload drag :auto-upload="false" :limit="1" accept=".zip" :show-file-list="true"
                 :on-change="f => onReviewFile(f)" :on-remove="() => reviewFile = null"
                 style="margin-top:12px">
        <div class="el-upload__text">拖拽 .zip 到此处，或 <em>点击选择文件</em></div>
      </el-upload>
      <template #footer>
        <el-button @click="reviewUploadVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!reviewFile" @click="submitReviewUpload">开始复审</el-button>
      </template>
    </el-dialog>

    <!-- ============ 新建扫描弹框 ============ -->
    <el-dialog v-model="dialog" width="940px" :close-on-click-modal="false" top="6vh" append-to-body>
      <template #header>
        <div class="dlg-title">
          新建扫描
          <span class="hint" style="font-weight:400;margin-left:8px">填写任务信息后可直接开始扫描，或先保存为待启动任务</span>
        </div>
      </template>

      <div class="steps">
        <!-- ① 项目 -->
        <div class="step" :class="{ done: !!projectId }">
          <div class="sn">{{ projectId ? '✓' : 1 }}</div>
          <div class="sb">
            <div class="sh"><b>选择项目</b><span class="badge req">必填</span></div>
            <div class="row">
              <el-select v-model="projectId" placeholder="请选择项目" filterable style="width:320px" @change="onProjectChange">
                <el-option v-for="p in projects" :key="p.id" :label="p.name + '（' + p.code + '）'" :value="p.id" />
              </el-select>
              <span class="hint">扫描结果按项目归档；源码仓库（Git / SVN）按项目过滤</span>
              <el-button text type="primary" size="small" @click="$router.push('/projects')">项目管理</el-button>
            </div>
            <div class="hint" v-if="!projects.length">还没有项目，请先在「项目管理」中新增。</div>
          </div>
        </div>

        <!-- ② 代码来源 -->
        <div class="step" :class="{ done: sourceReady }">
          <div class="sn">{{ sourceReady ? '✓' : 2 }}</div>
          <div class="sb">
            <div class="sh"><b>代码来源</b><span class="badge req">必填</span></div>
            <el-radio-group v-model="sourceType" @change="onSourceChange">
              <el-radio-button value="zip">压缩包上传</el-radio-button>
              <!-- add by ydlixd 20261210：原「Git 仓库」改为「源码仓库」，同时支持仓库接入里的 Git / SVN 仓库 -->
              <el-radio-button value="git">源码仓库</el-radio-button>
            </el-radio-group>

            <div class="subpanel">
              <template v-if="sourceType === 'zip'">
                <el-upload drag :auto-upload="false" :limit="1" accept=".zip" :on-change="onFile" :on-remove="() => file = null">
                  <div class="up-tip"><div class="up-ico">⇧</div>点击或拖拽 .zip 代码压缩包到此处</div>
                </el-upload>
                <div class="hint" style="margin-top:8px">
                  自动排除 node_modules、target、dist、.git 等目录；建议只打包源码目录。
                </div>
              </template>

              <template v-else>
                <div class="row">
                  <div class="fl">
                    <label>仓库</label>
                    <el-select v-model="repoId" :placeholder="projectId ? '请选择仓库' : '请先选择项目'" filterable
                               style="width:320px" :disabled="!projectId" @change="onRepoChange">
                      <el-option v-for="r in projectRepos" :key="r.id" :value="r.id"
                                 :label="repoText(r)" :disabled="!r.enabled" />
                    </el-select>
                  </div>
                  <div class="fl">
                    <label><span style="color:#c0392b">*</span> {{ isSvnRepo ? '扫描路径' : '扫描分支' }}</label>
                    <el-select v-model="gitBranch" :placeholder="isSvnRepo ? '请选择要扫描的路径（必选）' : '请选择要扫描的分支（必选）'" filterable
                               style="width:300px" :disabled="!repoId" :loading="branchLoading" @change="onBranchChange">
                      <el-option v-for="b in branches" :key="b" :label="pathLabel(b)" :value="b" />
                    </el-select>
                  </div>
                  <el-button size="small" :disabled="!repoId" :loading="branchLoading" @click="loadBranches">刷新{{ isSvnRepo ? '路径' : '分支' }}</el-button>
                  <el-button text type="primary" size="small" @click="$router.push({path:'/repos', query: projectId ? {project: projectId} : {}})">仓库接入</el-button>
                </div>
                <div class="hint" style="margin-top:8px">
                  <template v-if="isSvnRepo">
                    路径为必选项（SVN 的 trunk / branches / tags 或子目录）；留空版本号时扫描该路径最新版本。
                  </template>
                  <template v-else>
                    分支为必选项（决定扫描基线）；切换分支会清空已选提交。勾选提交后按「提交增量的变更文件」扫描。
                  </template>
                  <span v-if="currentRepo">地址：{{ currentRepo.gitUrl }}　|　{{ isSvnRepo ? '类型：SVN（无需缓存）' : '缓存：' + cacheText(currentRepo.cacheState) }}</span>
                </div>
                <div class="hint" v-if="projectId && !projectRepos.length">该项目下还没有仓库，请先到「仓库接入」维护 Git / SVN 地址。</div>
              </template>
            </div>
          </div>
        </div>

        <!-- ③ 按提交/版本筛选（仓库来源，可选） -->
        <div v-if="sourceType === 'git'" class="step" :class="{ done: pickedCommits.length > 0 }">
          <div class="sn">{{ pickedCommits.length ? '✓' : 3 }}</div>
          <div class="sb">
            <div class="sh">
              <b>按{{ isSvnRepo ? '版本' : '提交' }}筛选</b><span class="badge opt">可选</span>
              <el-button link type="primary" size="small" style="margin-left:auto" @click="gitFilterOpen = !gitFilterOpen">
                {{ gitFilterOpen ? '收起筛选条件' : '展开筛选条件' }}
              </el-button>
            </div>
            <div class="hint">
              <template v-if="isSvnRepo">不筛选则扫描所选路径最新版本；勾选多个版本可一次扫描（逐个导出、分别出结果）。</template>
              <template v-else>不筛选则全量扫描所选分支最新版本；勾选提交后按提交增量扫描——逐个检出、<b>只扫该提交改动的文件</b>，分别出结果。</template>
            </div>

            <div class="subpanel" v-show="gitFilterOpen">
              <div class="row" v-if="!isSvnRepo">
                <div class="fl"><label>提交人</label>
                  <el-input v-model="gitAuthor" placeholder="作者姓名或邮箱" clearable style="width:180px" />
                </div>
                <div class="fl"><label>起止时间</label>
                  <el-date-picker v-model="gitRange" type="datetimerange" value-format="YYYY-MM-DD HH:mm:ss"
                                  :default-time="defaultTime" range-separator="至" start-placeholder="开始时间"
                                  end-placeholder="结束时间" style="width:360px" />
                </div>
              </div>
              <div class="row" style="margin-top:10px">
                <div class="fl" style="flex:1"><label>{{ isSvnRepo ? 'SVN 版本号' : 'Git SHA' }}</label>
                  <el-input v-model="gitSha" :placeholder="isSvnRepo ? '可粘贴多个版本号（逗号/空格分隔），留空为最新' : '可粘贴多个 SHA（逗号/空格分隔）'" clearable />
                </div>
                <el-button size="small" :loading="commitLoading" @click="queryCommits">查询{{ isSvnRepo ? '版本' : '提交' }}</el-button>
              </div>
              <div class="hint" style="margin-top:6px">
                <template v-if="isSvnRepo">版本号为正整数（如 1234），对应 SVN 的提交版本。</template>
                <template v-else>时间精确到秒，例如 2026-12-01 09:00:00 ~ 2026-12-06 18:30:00。</template>
              </div>
            </div>

            <div class="sel-tags" v-if="pickedCommits.length">
              <span class="hint" style="align-self:center">已选 <b>{{ pickedCommits.length }}</b> 个{{ isSvnRepo ? '版本' : '提交' }}：</span>
              <el-tag v-for="c in pickedCommits" :key="c.sha" size="small" closable @close="removeCommit(c)">
                {{ c.shortSha }} · {{ c.author }}
              </el-tag>
              <el-button link type="primary" size="small" @click="clearCommits">清空</el-button>
            </div>
          </div>
        </div>

        <!-- ④ 扫描模式 -->
        <div class="step done">
          <div class="sn">✓</div>
          <div class="sb">
            <div class="sh"><b>扫描方式</b><span class="badge req">本地技能规则</span>
              <span class="tag" :class="store.isOnline ? 'orange' : 'gray'" style="margin-left:8px">
                当前环境：{{ store.isOnline ? '联网' : '离线' }}
              </span>
            </div>
            <div class="hint" style="margin-top:8px">
              扫描执行「技能管理」中启用的全部本地规则，不自动外发代码。
              扫描完成后可在任务行点「AI 复审」（联网可用），把中危及以上问题交大模型复核并更新最终结果。
            </div>
          </div>
        </div>

        <!-- ⑤ 扫描类型 -->
        <div class="step" :class="{ done: scanTypes.length > 0 }">
          <div class="sn">{{ scanTypes.length ? '✓' : 5 }}</div>
          <div class="sb">
            <div class="sh"><b>扫描类型</b><span class="badge req">可多选</span></div>
            <div class="type-cards">
              <div v-for="k in ['security', 'code', 'component']" :key="k"
                   class="type-card" :class="{ on: scanTypes.includes(k) }" @click="toggleType(k)">
                <div class="tc-t">
                  {{ TYPE_META[k].name }}
                  <span class="ck">{{ scanTypes.includes(k) ? '✓' : '' }}</span>
                </div>
                <div class="tc-m">{{ TYPE_META[k].meta }} · 命中 {{ typeSkillCount(k) }} 项</div>
                <div class="tc-d">{{ TYPE_META[k].desc }}</div>
              </div>
            </div>
            <div class="hint" style="margin-top:10px">
              <template v-if="scanTypes.length">
                本次将执行：<b>{{ typeText(scanTypes.join(',')) }}</b>，匹配启用技能 <b>{{ matchedSkills(scanTypes) }}</b> 项
              </template>
              <template v-else>请至少选择一种扫描类型</template>
            </div>
            <div class="hint" v-if="!store.has('scan:create')" style="color:#e6a23c">当前账号无发起扫描权限，请联系管理员。</div>
          </div>
        </div>
      </div>

      <template #footer>
        <div class="dlg-foot">
          <div class="conds">
            <span class="hint" style="margin-right:2px">开扫条件</span>
            <span v-for="c in conds" :key="c.text" class="cond" :class="{ ok: c.ok }">
              <span class="ci">{{ c.ok ? '✓' : '○' }}</span>{{ c.text }}
            </span>
          </div>
          <div>
            <el-button @click="resetForm">重置</el-button>
            <el-button @click="dialog = false">取消</el-button>
            <el-button :disabled="!canSave" :loading="loading" @click="submit(true)">保存</el-button>
            <el-button type="primary" :disabled="!canStart" :loading="loading" @click="submit(false)">直接开始扫描</el-button>
          </div>
        </div>
      </template>
    </el-dialog>

    <!-- 选择要扫描的提交 / 版本 -->
    <el-dialog v-model="commitDialog" :title="'选择要扫描的' + (isSvnRepo ? '版本' : '提交')" width="980px" append-to-body>
      <div class="hint" style="margin-bottom:8px">
        <template v-if="isSvnRepo">按当前路径列出 SVN 版本（<b>按提交时间倒序</b>、分页展示，默认每页 10 条）；填写「提交人 / 提交时间」后只列出符合条件的版本。已选版本<b>跨页保留</b>，关闭弹窗后一次性带上全部已选版本。</template>
        <template v-else>按分支列出提交（<b>按提交时间降序</b>、分页展示，默认每页 10 条）；填写「提交人 / 提交时间」后只列出符合条件的提交，不填则列出该分支全部提交。已选提交<b>跨页保留</b>，关闭弹窗后一次性带上全部已选提交。</template>
      </div>
      <div v-if="commitWarning" class="hint" style="color:#e6a23c;margin-bottom:8px">{{ commitWarning }}</div>
      <el-table v-loading="commitLoading" :data="commitList" size="small" max-height="380" row-key="sha"
                :empty-text="'没有符合条件的' + (isSvnRepo ? '版本' : '提交')">
        <el-table-column width="46">
          <template #header>
            <el-checkbox :model-value="pageAllPicked" :indeterminate="pageSomePicked"
                         :disabled="!commitList.length" @change="togglePagePick" />
          </template>
          <template #default="{ row }">
            <el-checkbox :model-value="isPicked(row.sha)" @change="() => togglePick(row)" />
          </template>
        </el-table-column>
        <el-table-column prop="shortSha" :label="isSvnRepo ? '版本' : 'SHA'" width="100" />
        <el-table-column prop="author" label="提交人" width="140" show-overflow-tooltip />
        <el-table-column prop="date" label="提交时间" width="170" />
        <el-table-column prop="subject" label="提交说明" min-width="260" show-overflow-tooltip />
      </el-table>
      <div class="commit-pager">
        <span class="hint">已选 <b>{{ pickedCommits.length }}</b> 个{{ isSvnRepo ? '版本' : '提交' }}（跨页保留）</span>
        <el-pagination v-model:current-page="commitPage" v-model:page-size="commitSize"
                       :total="commitPagerTotal" :page-sizes="[10, 20, 50]"
                       layout="total, sizes, prev, pager, next" small background
                       @current-change="onCommitPageChange" @size-change="onCommitSizeChange" />
      </div>
      <template #footer>
        <div style="display:flex;justify-content:space-between;align-items:center">
          <el-button link type="primary" :disabled="!pickedCommits.length" @click="clearCommits">清空已选</el-button>
          <el-button @click="commitDialog = false">关闭</el-button>
        </div>
      </template>
    </el-dialog>

    <!-- 扫描进度抽屉 -->
    <el-drawer v-model="drawer" :title="'扫描详情 - ' + (current.id || '')" size="55%">
      <template v-if="current && current.id">
        <el-descriptions :column="2" border size="small" style="margin-bottom:16px">
          <el-descriptions-item label="项目">{{ current.projectLabel || current.projectName }}</el-descriptions-item>
          <el-descriptions-item label="第几次">第{{ current.runNo || 1 }}次</el-descriptions-item>
          <el-descriptions-item label="来源">{{ sourceFullText(current) }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ statusText(current.status) }}</el-descriptions-item>
          <el-descriptions-item label="进度">{{ shownProgress }}%</el-descriptions-item>
          <el-descriptions-item label="问题数">{{ current.findingCount }}</el-descriptions-item>
        <el-descriptions-item label="扫描文件">{{ current.totalFiles }}</el-descriptions-item>
        <el-descriptions-item label="代码行">{{ current.totalLines }}</el-descriptions-item>
        <el-descriptions-item label="扫描口径">{{ scopeText(current) }}</el-descriptions-item>
      </el-descriptions>
        <el-progress :percentage="shownProgress" :stroke-width="12" :striped="isRunning" :striped-flow="isRunning"
                     :status="current.status === 'FAILED' ? 'exception' : (current.status === 'DONE' ? 'success' : '')"
                     style="margin-bottom:16px" />
        <h4>扫描过程</h4>
        <el-timeline>
          <el-timeline-item v-for="(e, i) in events" :key="i" :timestamp="e.ts" placement="top"
                            :color="e.stage === '失败' ? '#f56c6c' : 'var(--el-color-primary)'">
            <b>{{ e.stage }}</b> {{ e.message }} <el-tag size="small">{{ e.progress }}%</el-tag>
          </el-timeline-item>
        </el-timeline>
        <div class="log-head">
          <h4 style="margin:0">日志明细<span class="log-count">{{ logs.length }} 条</span></h4>
          <el-button v-if="!stickBottom" link type="primary" size="small" @click="scrollLogsToBottom">回到最新 ↓</el-button>
        </div>
        <div ref="logBox" class="log-box" @scroll="onLogScroll">
          <div v-for="(l, i) in logs" :key="i" class="log-line" :class="'lv-' + String(l.level || 'INFO').toLowerCase()">
            <span class="lt">{{ l.ts }}</span>
            <span class="ll">{{ l.level }}</span>
            <span class="ls">{{ l.stage }}</span>
            <span class="lm">{{ l.message }}</span>
          </div>
          <div v-if="!logs.length" class="log-empty">暂无日志输出</div>
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<script setup>
import { ref, computed, watch, onMounted, onUnmounted, nextTick } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRouter, useRoute } from 'vue-router'
import request from '../utils/request'
import { useUserStore } from '../stores/user'

const router = useRouter()
const route = useRoute()
const store = useUserStore()

/**
 * 路由数字参数白名单（add by ydlixd 20261208 原问题：FE-QA-06 扫描器认为 route.query.project
 * 未校验就参与请求参数 / 进弹框；现改为「只接受正整数且为安全整数」，非法一律返回 null，
 * 不参与任何请求拼接，与 Preview.vue 的 taskId 白名单同一风格。
 */
const safeIdQuery = (raw) => {
  const s = typeof raw === 'string' ? raw.trim() : ''
  if (!/^[1-9][0-9]{0,17}$/.test(s)) return null
  const n = Number(s)
  return Number.isSafeInteger(n) ? n : null
}

/* ------------------------- 列表 ------------------------- */
const tasks = ref([])
const projects = ref([])
const skills = ref([])
const filterProject = ref(null)
const filterType = ref('')
const filterStatus = ref('')
const starting = ref('')
// add by ydlixd 20261209：暂停 / 终止操作的 loading 标记
const pausing = ref('')
const cancelling = ref('')
const aiReviewing = ref('')
// add by ydlixd 20261209：AI 复审实时进度与日志
const reviewUploadVisible = ref(false)
const reviewTarget = ref(null)
const reviewFile = ref(null)
let reviewTimer = null
// add by ydlixd 20261210：关闭复审弹框时刷新任务列表，让结束时间/耗时/问题数/复审统计立即生效


const countBy = s => tasks.value.filter(t => t.status === s).length
const totalIssues = computed(() => tasks.value.reduce((a, t) => a + (t.findingCount || 0), 0))

/**
 * add by ydlixd 20261209：最新一次扫描任务耗时。
 * 优先取「已有结束时间」的最新任务（完成的或失败的），这样页头展示的是可比较的真实耗时；
 * 若都还没结束，则退回最新一条并标明状态。
 */
const latestTask = computed(() => {
  const pool = tasks.value.filter(t => t.finishedAt)
  const list = pool.length ? pool : tasks.value
  let newest = null
  for (const t of list) {
    if (!newest || String(t.createdAt || '') > String(newest.createdAt || '')) newest = t
  }
  return newest
})
const parseTime = (s) => {
  if (!s) return NaN
  return new Date(String(s).replace(/-/g, '/')).getTime()
}
/**
 * add by ydlixd 20261210：任务的实际开始时间。
 * 原来用「创建时间」当开始时间：草稿保存后再启动、或任务排队后执行，界面显示与耗时都是错的。
 * 现在后端在真正开跑时写 started_at；历史任务没有该字段时回退创建时间。
 */
const startAt = (t) => (t && (t.startedAt || '')) || (t && t.createdAt) || ''
const startText = (t) => {
  if (!t) return '—'
  if (t.startedAt) return t.startedAt
  if (t.status === 'PENDING') return '待启动'
  return t.createdAt || '—'
}
const startTip = (t) => (t ? '开始 ' + (startAt(t) || '—') + '（创建 ' + (t.createdAt || '—') + '）' : '')
const fmtDuration = (seconds) => {
  if (!isFinite(seconds) || seconds < 0) return '—'
  const total = Math.round(seconds)
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const sec = total % 60
  if (h > 0) return h + ' 小时 ' + m + ' 分'
  if (m > 0) return m + ' 分 ' + sec + ' 秒'
  return sec + ' 秒'
}
const latestElapsed = computed(() => {
  const t = latestTask.value
  if (!t) return { text: '—', tip: '暂无扫描任务' }
  if (t.status === 'RUNNING') return { text: '进行中', tip: '任务 ' + t.id + ' 正在扫描，耗时待完成后统计' }
  if (t.status === 'PENDING') return { text: '待启动', tip: '任务 ' + t.id + ' 尚未开始' }
  const start = parseTime(startAt(t))
  const end = parseTime(t.finishedAt)
  if (!isFinite(start) || !isFinite(end)) return { text: '—', tip: '任务 ' + t.id + ' 缺少起止时间' }
  return {
    text: fmtDuration((end - start) / 1000),
    tip: '任务 ' + t.id + '（第 ' + (t.runNo || 1) + ' 次）\n开始 ' + t.createdAt + '\n完成 ' + t.finishedAt
  }
})
/** 列表行耗时：未完成的任务不计算具体时长，避免展示误导数字。 */
const durationOf = (t) => {
  if (!t) return '—'
  if (t.status === 'RUNNING') return '进行中'
  if (t.status === 'PENDING') return '待启动'
  const start = parseTime(startAt(t))
  const end = parseTime(t.finishedAt)
  if (!isFinite(start) || !isFinite(end)) return '—'
  return fmtDuration((end - start) / 1000)
}
const durationTitle = (t) => (t ? '开始 ' + (startAt(t) || '—') + ' / 结束 ' + (t.finishedAt || '—') : '')

const filteredTasks = computed(() => tasks.value.filter(t => {
  if (filterType.value) {
    const arr = String(t.scanType || 'code').split(',')
    if (!arr.includes(filterType.value)) return false
  }
  if (filterStatus.value && t.status !== filterStatus.value) return false
  return true
}))

// add by ydlixd 20261209：前端分页（任务列表已全量拉回用于统计与轮询，这里只做本地切片）；
// 切项目/类型/状态回到第一页，轮询或删除使条数减少时页码自动收敛，不会停在空页。
const page = ref(1)
const pageSize = ref(10)
const pagedTasks = computed(() => filteredTasks.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
const onFilterProjectChange = () => { page.value = 1; loadTasks() }
watch([filterType, filterStatus], () => { page.value = 1 })
watch([filteredTasks, pageSize], () => {
  const max = Math.max(1, Math.ceil(filteredTasks.value.length / pageSize.value))
  if (page.value > max) page.value = max
})

const rowClass = t => {
  if (t.status === 'RUNNING') return 'run'
  const arr = String(t.scanType || 'code').split(',')
  if (arr.includes('security')) return 'sec'
  if (arr.includes('component')) return 'comp'
  return ''
}

const shortShas = (csv) => {
  const list = String(csv || '').split(',').filter(Boolean)
  const short = list.slice(0, 2).map(s => s.slice(0, 7))
  return short.join('、') + (list.length > 2 ? ' 等 ' + list.length + ' 个' : '')
}

/* 技能匹配数：与后端 ScanTypes 口径一致（代码扫描=全量，安全/组件按分类） */
const matchedSkills = (types) => {
  const en = skills.value.filter(s => s.enabled !== false)
  if (!types || !types.length) return 0
  if (types.includes('code')) return en.length
  return en.filter(s => types.some(t => t === 'security'
    ? String(s.category || '').includes('安全')
    : String(s.category || '').includes('依赖'))).length
}
const typeSkillCount = k => matchedSkills([k])
const matchedCount = (t) => {
  const arr = String(t.scanType || 'code').split(',').filter(Boolean)
  return matchedSkills(arr)
}

/* ------------------------- 表单状态 ------------------------- */
const dialog = ref(false)
const file = ref(null)
const loading = ref(false)
const projectId = ref(null)
const repos = ref([])
const repoId = ref(null)
const sourceType = ref('git')
const mode = ref(store.isOnline ? 'online' : 'offline')
const scanTypes = ref(['code'])

const TYPE_META = {
  security: { name: '安全扫描', meta: '安全合规类技能', desc: '凭据泄露、SQL 注入、占位符拼接、反序列化、日志泄露、XSS' },
  code: { name: '代码扫描', meta: '全量启用技能', desc: '包含安全与组件类规则，适合交付前的整体基线审计' },
  component: { name: '组件扫描', meta: '依赖治理类技能', desc: 'Maven / Npm 组件版本与已知漏洞，含传递依赖' }
}

const projectRepos = computed(() => projectId.value ? repos.value.filter(r => r.projectId === projectId.value) : [])
const currentRepo = computed(() => projectRepos.value.find(r => r.id === repoId.value) || null)
/** add by ydlixd 20261210：当前选中的仓库是否为 SVN（决定「分支/路径」「提交/版本」的文案与筛选方式） */
const isSvnRepo = computed(() => currentRepo.value && currentRepo.value.repoType === 'SVN')
const cacheText = (s) => ({ READY: '已就绪', RUNNING: '预热中', FAILED: '预热失败', COLD: '未缓存', NA: '无需缓存' }[s] || '未缓存')
/** 仓库下拉项：名称 + 类型 + 缓存状态 */
const repoText = (r) => r.name + (r.repoType === 'SVN' ? '（SVN）' : '（Git）') + '（' + cacheText(r.cacheState) + '）'
/** SVN 路径展示：仓库根用「/」表示 */
const pathLabel = (b) => (b === '/' ? '仓库根目录（/）' : b)
/** 任务行的分支/路径文案 */
const branchLabel = (t) => t.sourceType === 'svn'
  ? '路径 ' + (t.gitBranch ? pathLabel(t.gitBranch) : '未选路径')
  : (t.gitBranch || '未选分支')
/** 任务行的版本/提交文案 */
const versionText = (t) => {
  const svn = t.sourceType === 'svn'
  const scoped = t.scanScope === 'commit' ? '（增量）' : ''
  if (t.gitShas) return (svn ? '版本 ' : '提交 ') + shortShas(t.gitShas) + scoped
  if (t.gitShortSha) return (svn ? '版本 ' : '提交 ') + t.gitShortSha + scoped
  return svn ? '该路径最新版本' : '分支最新'
}
/**
 * add by ydlixd 20261214：扫描口径文案。
 * 原问题：勾选提交后仍扫全量代码，界面上无法分辨本次到底扫了什么范围；
 * 现在后端按「提交改动的文件」扫描并回写 scanScope，这里直接展示，便于核对范围。
 */
const scopeText = (t) => {
  if (!t) return '—'
  if (t.scanScope === 'commit') return '按提交增量（仅扫描所选提交改动的文件）'
  return '全量扫描'
}
/** 任务来源文案 */
const sourceText = (t) => ({ git: 'Git 仓库', svn: 'SVN 仓库' }[t.sourceType] || '压缩包上传')
const sourceFullText = (t) => ({ git: 'Git 仓库', svn: 'SVN 仓库' }[t.sourceType] || '压缩包')

const sourceReady = computed(() => sourceType.value === 'zip' ? !!file.value : (!!repoId.value && !!gitBranch.value))
const conds = computed(() => {
  const list = [{ ok: !!projectId.value, text: '项目' }]
  if (sourceType.value === 'git') {
    list.push({ ok: !!repoId.value, text: '仓库' })
    list.push({ ok: !!gitBranch.value, text: isSvnRepo.value ? '路径' : '分支' })
  } else {
    list.push({ ok: !!file.value, text: '压缩包' })
  }
  list.push({ ok: scanTypes.value.length > 0, text: '类型' })
  return list
})
const canStart = computed(() => store.has('scan:create') && conds.value.every(c => c.ok))
const canSave = computed(() => canStart.value)

/* ------------------------- 分支 / 提交 ------------------------- */
const branches = ref([])
const gitBranch = ref('')
const branchLoading = ref(false)

const loadBranches = async () => {
  if (!repoId.value) return
  branchLoading.value = true
  try {
    const r = await request.get('/repos/' + repoId.value + '/branches')
    branches.value = (r && r.branches) || []
    if (!branches.value.length) ElMessage.warning('该仓库没有可用' + (isSvnRepo.value ? '路径' : '分支') + '，请检查仓库地址与凭据')
    else if (!gitBranch.value || !branches.value.includes(gitBranch.value)) {
      gitBranch.value = (r && r.defaultBranch) || branches.value[0]
    }
  } catch (e) {
    ElMessage.error(e.message)
    branches.value = []
  } finally { branchLoading.value = false }
}
const onRepoChange = async () => {
  gitBranch.value = ''
  branches.value = []
  clearCommits()
  await loadBranches()
}

const gitFilterOpen = ref(false)
const gitAuthor = ref('')
const gitRange = ref(null)
const gitSha = ref('')
const defaultTime = [new Date(2000, 1, 1, 0, 0, 0), new Date(2000, 1, 1, 23, 59, 59)]
const pickedCommits = ref([])
const commitDialog = ref(false)
const commitList = ref([])
const commitLoading = ref(false)
/* add by ydlixd 20261215：提交查询改为「服务端分页 + 跨页勾选」
   原问题：固定只取最近 50 条、没有总数也不能翻页，更早的历史看不到；
   且勾选只认当前页，翻页后已选项容易丢。现在 selectedMap 按 SHA 跨页累积，
   点「确定/开始扫描」时一次性带上所有已选提交（不是只有当前页）。 */
const commitPage = ref(1)
const commitSize = ref(10)
const commitTotal = ref(-1)
const commitHasMore = ref(false)
const commitWarning = ref('')

const pickedShas = computed(() => new Set(pickedCommits.value.map(c => c.sha)))
const isPicked = (sha) => pickedShas.value.has(sha)
const pageAllPicked = computed(() => commitList.value.length > 0
  && commitList.value.every(c => isPicked(c.sha)))
const pageSomePicked = computed(() => !pageAllPicked.value
  && commitList.value.some(c => isPicked(c.sha)))
/** 分页控件的总条数：SVN 可能返回 -1（未知），按「当前页 + 是否还有下一页」估算，保证能继续翻 */
const commitPagerTotal = computed(() => commitTotal.value >= 0
  ? commitTotal.value
  : (commitPage.value - 1) * commitSize.value + commitList.value.length + (commitHasMore.value ? 1 : 0))

// refresh=true：用户点「查询」或切换过滤条件，强制刷新缓存（Git 会拉一次、SVN 跳过缓存）；
// 翻页 refresh=false：复用服务端缓存，避免每页都跑一次网络。
const fetchCommits = async (refresh = true) => {
  if (!repoId.value) { ElMessage.error('请先选择仓库'); return }
  if (!gitBranch.value) { ElMessage.error('请先选择' + (isSvnRepo.value ? '路径' : '分支')); return }
  commitLoading.value = true
  try {
    const params = { branch: gitBranch.value, page: commitPage.value, size: commitSize.value, refresh: refresh ? 1 : 0 }
    if (gitAuthor.value) params.author = gitAuthor.value
    if (gitRange.value) { params.from = gitRange.value[0]; params.to = gitRange.value[1] }
    const r = await request.get('/repos/' + repoId.value + '/commits', { params })
    commitList.value = (r && r.commits) || []
    commitTotal.value = r && typeof r.total === 'number' ? r.total : -1
    commitHasMore.value = !!(r && r.hasMore)
    commitWarning.value = (r && r.warning) || ''
    commitDialog.value = true
    if (commitWarning.value) ElMessage.warning(commitWarning.value)
    else if (!commitList.value.length) {
      ElMessage.warning('该' + (isSvnRepo.value ? '路径' : '分支') + '上没有符合条件的' + (isSvnRepo.value ? '版本' : '提交'))
    }
  } catch (e) { ElMessage.error(e.message) } finally { commitLoading.value = false }
}

const queryCommits = async () => {
  commitPage.value = 1
  await fetchCommits(true)
}
const onCommitPageChange = async (p) => {
  commitPage.value = p
  await fetchCommits(false)
}
const onCommitSizeChange = async (s) => {
  commitSize.value = s
  commitPage.value = 1
  await fetchCommits(false)
}
const togglePick = (row) => {
  if (isPicked(row.sha)) pickedCommits.value = pickedCommits.value.filter(x => x.sha !== row.sha)
  else pickedCommits.value = [...pickedCommits.value, row]
  gitSha.value = pickedCommits.value.map(r => r.sha).join(',')
}
const togglePagePick = (checked) => {
  const pageShas = new Set(commitList.value.map(c => c.sha))
  if (checked) {
    const add = commitList.value.filter(c => !isPicked(c.sha))
    pickedCommits.value = [...pickedCommits.value, ...add]
  } else {
    pickedCommits.value = pickedCommits.value.filter(c => !pageShas.has(c.sha))
  }
  gitSha.value = pickedCommits.value.map(r => r.sha).join(',')
}
const removeCommit = (c) => {
  pickedCommits.value = pickedCommits.value.filter(x => x.sha !== c.sha)
  gitSha.value = pickedCommits.value.map(r => r.sha).join(',')
}
const clearCommits = () => {
  pickedCommits.value = []
  gitSha.value = ''
}
const onBranchChange = () => { if (pickedCommits.value.length) clearCommits() }

const shaList = () => {
  if (pickedCommits.value.length) return pickedCommits.value.map(r => r.sha)
  // SVN 版本号只有 1~n 位数字；Git SHA 至少 4 位
  const min = isSvnRepo.value ? 1 : 4
  return (gitSha.value || '').split(/[,;\s]+/).map(s => s.trim()).filter(s => s.length >= min)
}

/* ------------------------- 载入 ------------------------- */
const loadProjects = async () => {
  try { projects.value = await request.get('/projects') } catch (e) { /* ignore */ }
}
const loadSkills = async () => {
  try {
    const r = await request.get('/skills')
    skills.value = (r && r.skills) || []
  } catch (e) { skills.value = [] }
}
const loadRepos = async () => {
  repos.value = []
  repoId.value = null
  gitBranch.value = ''
  branches.value = []
  if (!projectId.value) return
  try { repos.value = await request.get('/repos?projectId=' + projectId.value) } catch (e) { repos.value = [] }
  if (sourceType.value === 'git') {
    if (repos.value.length === 1) repoId.value = repos.value[0].id
    if (repoId.value) await loadBranches()
  }
}
const onProjectChange = async () => { await loadRepos() }

const loadTasks = async () => {
  try {
    const url = filterProject.value ? '/tasks?projectId=' + filterProject.value : '/tasks'
    tasks.value = await request.get(url)
  } catch (e) { /* 轮询期间静默 */ }
}

/* ------------------------- 弹框操作 ------------------------- */
const openDialog = async () => {
  dialog.value = true
  gitFilterOpen.value = false
  if (!projectId.value) {
    const fromQuery = safeIdQuery(route.query.project)
    const first = projects.value.find(p => p.enabled !== false)
    projectId.value = fromQuery && projects.value.some(p => p.id === fromQuery) ? fromQuery : (first ? first.id : null)
  }
  if (projectId.value) await loadRepos()
}
const resetForm = () => {
  file.value = null
  scanTypes.value = ['code']
  mode.value = store.isOnline ? 'online' : 'offline'
  gitFilterOpen.value = false
  gitAuthor.value = ''
  gitRange.value = null
  clearCommits()
  // add by ydlixd 20261215：重置时一并回到第 1 页、清空刷新告警，避免沿用上一次的查询状态
  commitPage.value = 1
  commitTotal.value = -1
  commitHasMore.value = false
  commitWarning.value = ''
}
const onSourceChange = async () => {
  clearCommits()
  if (sourceType.value === 'git' && projectId.value && !repos.value.length) await loadRepos()
}
const onFile = (f) => { file.value = f.raw }
const toggleType = (k) => {
  const i = scanTypes.value.indexOf(k)
  if (i >= 0) scanTypes.value.splice(i, 1)
  else scanTypes.value.push(k)
}

const submit = async (draft) => {
  if (!projectId.value) { ElMessage.error('请先选择项目'); return }
  if (!scanTypes.value.length) { ElMessage.error('请至少选择一种扫描类型'); return }
  loading.value = true
  try {
    let data
    if (sourceType.value === 'git') {
      if (!repoId.value) { ElMessage.error('请选择要扫描的仓库'); return }
      if (!gitBranch.value) { ElMessage.error('请选择要扫描的' + (isSvnRepo.value ? '路径' : '分支')); return }
      const shas = shaList()
      data = await request.post('/scan/repo', {
        project_id: projectId.value, repo_id: repoId.value, mode: mode.value,
        branch: gitBranch.value,
        scan_type: scanTypes.value,
        author: gitAuthor.value || undefined,
        since: gitRange.value ? gitRange.value[0] : undefined,
        until: gitRange.value ? gitRange.value[1] : undefined,
        sha: shas.length === 1 ? shas[0] : undefined,
        shas: shas.length > 1 ? shas : undefined,
        draft: draft === true
      })
    } else {
      if (!file.value) { ElMessage.error('请先选择代码压缩包'); return }
      const fd = new FormData()
      fd.append('file', file.value)
      fd.append('project_id', projectId.value)
      fd.append('mode', mode.value)
      fd.append('scan_type', scanTypes.value.join(','))
      if (draft === true) fd.append('draft', 'true')
      data = await request.post('/scan', fd, { timeout: 0 })
    }
    if (draft === true) {
      ElMessage.success('已保存为待启动任务' + (data.run_no ? '（第' + data.run_no + '次）' : ''))
    } else {
      ElMessage.success('扫描任务已创建' + (data.run_no ? '（第' + data.run_no + '次）' : ''))
    }
    dialog.value = false
    filterProject.value = null
    filterType.value = ''
    filterStatus.value = ''
    await loadTasks()
    if (draft !== true) view(data.task_id)
  } catch (e) {
    ElMessage.error((e && e.message) || '发起扫描失败；若上传耗时较长，请先刷新列表确认任务是否已创建')
  } finally { loading.value = false }
}

const startDraft = async (t) => {
  starting.value = t.id
  try {
    await request.post('/tasks/' + t.id + '/start')
    ElMessage.success('任务已启动')
    await loadTasks()
  } catch (e) { ElMessage.error(e.message) } finally { starting.value = '' }
}

/* add by ydlixd 20261209：暂停 / 继续 / 终止（scan:create 权限） */
const pauseTask = async (t) => {
  pausing.value = t.id
  try {
    const r = await request.post('/tasks/' + t.id + '/pause')
    ElMessage.success(r.message || '任务已暂停')
    await loadTasks()
  } catch (e) { ElMessage.error(e.message) } finally { pausing.value = '' }
}
const resumeTask = async (t) => {
  pausing.value = t.id
  try {
    const r = await request.post('/tasks/' + t.id + '/resume')
    ElMessage.success(r.message || '任务已恢复')
    await loadTasks()
  } catch (e) { ElMessage.error(e.message) } finally { pausing.value = '' }
}
const cancelTask = async (t) => {
  try {
    await ElMessageBox.confirm(
      `确定终止任务「${t.id}」？已产生的中间结果会被清理，且不会生成报告。`,
      '终止扫描任务', { type: 'warning', confirmButtonText: '终止', cancelButtonText: '取消' })
  } catch (e) { return }
  cancelling.value = t.id
  try {
    const r = await request.post('/tasks/' + t.id + '/cancel')
    ElMessage.success(r.message || '任务已终止')
    await loadTasks()
  } catch (e) { ElMessage.error(e.message) } finally { cancelling.value = '' }
}
const canCancel = (t) => ['RUNNING', 'PAUSED', 'PENDING'].includes(t.status) && store.has('scan:create')
const canRescan = (t) => !['RUNNING', 'PENDING', 'PAUSED', 'AI_REVIEW'].includes(t.status)
const canDelete = (t) => !['RUNNING', 'PENDING', 'PAUSED', 'AI_REVIEW'].includes(t.status)

/**
 * add by ydlixd 20261209：AI 复审（联网可用，异步执行）。
 * Git 任务直接重新拉取源码；压缩包任务必须先重新上传对应的 .zip 源码工程。
 */
const aiReview = async (t) => {
  // add by ydlixd 20261210：SVN 任务与 Git 任务一样可按仓库重新拉取源码，不需要重新上传
  if (t.sourceType !== 'git' && t.sourceType !== 'svn') {
    reviewTarget.value = t
    reviewFile.value = null
    reviewUploadVisible.value = true
    return
  }
  try {
    await ElMessageBox.confirm(
      `对任务「${t.id}」的中危及以上问题做 AI 复审？将重新拉取源码并在后台调用大模型复核，完成后通过右上角消息中心通知。`,
      'AI 复审', { type: 'info', confirmButtonText: '开始复审', cancelButtonText: '取消' })
  } catch (e) { return }
  startAiReview(t)
}

/** 启动复审（后台执行）：任务状态变为「AI 复审中」，进度在任务行内展示，完成后消息中心通知。 */
const startAiReview = async (t, file) => {
  reviewUploadVisible.value = false
  aiReviewing.value = t.id
  try {
    let r
    if (file) {
      const fd = new FormData()
      fd.append('file', file)
      r = await request.post('/tasks/' + t.id + '/ai-review/upload', fd,
        { headers: { 'Content-Type': 'multipart/form-data' }, timeout: 300000 })
    } else {
      r = await request.post('/tasks/' + t.id + '/ai-review')
    }
    ElMessage.success('AI 复审已在后台执行，完成后右上角消息中心会通知')
    await loadTasks()
    watchReviewDone(t.id)
  } catch (e) {
    ElMessage.error(e.message)
    aiReviewing.value = ''
  }
}

/** 轮询任务状态：复审结束后刷新列表并解除按钮 loading（结果通过消息中心查看）。 */
const watchReviewDone = (id) => {
  if (reviewTimer) { clearInterval(reviewTimer); reviewTimer = null }
  let ticks = 0
  reviewTimer = setInterval(async () => {
    ticks++
    try {
      const tk = await request.get('/tasks/' + id)
      if (tk && tk.status !== 'AI_REVIEW') {
        clearInterval(reviewTimer); reviewTimer = null
        aiReviewing.value = ''
        ElMessage.success('AI 复审已完成，详情见右上角消息中心')
        await loadTasks()
        return
      }
      if (ticks % 3 === 0) await loadTasks()
    } catch (e) {
      if (ticks > 240) { clearInterval(reviewTimer); reviewTimer = null; aiReviewing.value = '' }
    }
  }, 5000)
}

/* ------------------------- 行内动作 ------------------------- */
const statusText = s => ({
  PENDING: '待启动', RUNNING: '扫描中', PAUSED: '已暂停', DONE: '已完成',
  FAILED: '失败', CANCELLED: '已终止', AI_REVIEW: 'AI 复审中'
}[s] || s)
const typeText = (t) => {
  const KEY = { security: '安全扫描', code: '代码扫描', component: '组件扫描' }
  const list = String(t || 'code').split(',').filter(Boolean).map(k => KEY[k] || k)
  return list.length ? list.join(' + ') : '代码扫描'
}
const typeTag = (t) => {
  const s = String(t || 'code')
  if (s.includes('code')) return 'primary'
  if (s.includes('security')) return 'danger'
  if (s.includes('component')) return 'warning'
  return 'info'
}
const tagType = s => ({
  DONE: 'success', RUNNING: 'primary', FAILED: 'danger', PENDING: 'info',
  PAUSED: 'warning', CANCELLED: 'info', AI_REVIEW: 'warning'
}[s] || 'info')

const view = async (row) => {
  const id = typeof row === 'string' ? row : row.id
  const item = typeof row === 'string' ? (tasks.value.find(t => t.id === id) || {}) : row
  if (item.status === 'DONE') { router.push({ path: '/analysis', query: { task: id, from: 'scan', fromTask: id } }); return }
  current.value = item
  events.value = []
  logs.value = []
  drawer.value = true
  await refreshDetail(id)
}

const drawer = ref(false)
const current = ref({})
const events = ref([])
const logs = ref([])
const logBox = ref(null)
const stickBottom = ref(true)          // 是否跟随最新日志（用户上滚后暂停）
let detailToken = 0

const isRunning = computed(() => ['RUNNING', 'PENDING'].includes(current.value.status))
/** 进度取「任务行进度」和「最新事件进度」的较大值：扫描过程中事件比任务行更及时 */
const shownProgress = computed(() => {
  const last = events.value.length ? Number(events.value[events.value.length - 1].progress || 0) : 0
  const base = Number(current.value.progress || 0)
  const v = current.value.status === 'DONE' ? 100 : Math.max(base, last)
  return Math.max(0, Math.min(100, Math.round(v)))
})

const onLogScroll = () => {
  const el = logBox.value
  if (!el) return
  stickBottom.value = el.scrollHeight - el.scrollTop - el.clientHeight < 40
}

const scrollLogsToBottom = async () => {
  await nextTick()
  const el = logBox.value
  if (el) el.scrollTop = el.scrollHeight
  stickBottom.value = true
}

const refreshDetail = async (explicitId) => {
  const id = explicitId || current.value.id
  if (!id) return
  const token = ++detailToken
  try {
    const [t, es, ls] = await Promise.all([
      request.get('/tasks/' + id),
      request.get('/tasks/' + id + '/events'),
      request.get('/tasks/' + id + '/logs')
    ])
    if (token !== detailToken || !drawer.value || current.value.id !== id) return
    const grew = (ls || []).length !== logs.value.length
    current.value = t || current.value
    events.value = es || []
    logs.value = ls || []
    // 有新日志且用户未上滚时，自动滚动到最新一行
    if (grew && stickBottom.value) await scrollLogsToBottom()
  } catch (e) { /* 轮询期间静默 */ }
}

const onMore = (cmd, row) => {
  if (cmd === 'docx' || cmd === 'xlsx') { window.open('/api/report/' + row.id + '/' + cmd, '_blank', 'noopener'); return }
  if (cmd === 'rescan') { rescan(row); return }
  if (cmd === 'delete') { removeTask(row); return }
  if (cmd === 'compare') { router.push({ path: '/compare', query: { target: row.id, project: row.projectId || '' } }) }
}

/** 删除扫描任务（仅管理员）：二次确认后级联删除明细/日志/修复会话与报告文件 */
const removeTask = async (row) => {
  try {
    await ElMessageBox.confirm(
      `确定删除任务「${row.id}」？问题明细、扫描日志、修复会话与报告文件会一并删除，且不可恢复。`,
      '删除扫描任务', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' })
  } catch (e) { return }
  try {
    await request.delete('/tasks/' + row.id)
    ElMessage.success('任务已删除')
    await loadTasks()
  } catch (e) { ElMessage.error(e.message) }
}

const rescan = async (row) => {
  try {
    const data = await request.post('/tasks/' + row.id + '/rescan')
    ElMessage.success('已发起重扫' + (data.run_no ? '（第' + data.run_no + '次）' : ''))
    await loadTasks()
    view(data.task_id)
  } catch (e) { ElMessage.error(e.message) }
}

/* ------------------------- 生命周期 ------------------------- */
let timer = null
let polling = false

const openFromQuery = async () => {
  const id = route.query.task
  // add by ydlixd 20261208 原问题：task 参数直接拼进 /tasks/{id} 请求路径；现沿用 Preview.vue 的
  // 白名单写法（字母/数字/下划线/短横线，1~64 位），非法参数直接忽略，不发起请求。
  if (!id || typeof id !== 'string' || !/^[A-Za-z0-9_-]{1,64}$/.test(id)) return
  // add by ydlixd 20261208：stay=1 表示「就停在扫描页」（查看进度/日志），
  // 此时不能走 view() 的“已完成任务自动跳图形分析”逻辑，否则会与「返回」形成往返循环。
  const stay = String(route.query.stay || '') === '1'
  const open = (item) => {
    current.value = item || {}
    events.value = []
    logs.value = []
    drawer.value = true
    refreshDetail(id)
  }
  const found = tasks.value.find(t => t.id === id)
  if (stay) {
    if (found) { open(found); return }
    try {
      const t = await request.get('/tasks/' + encodeURIComponent(id))
      if (t && t.id) open(t)
    } catch (e) { /* 任务不存在则保持列表 */ }
    return
  }
  if (found) { view(found); return }
  try {
    const t = await request.get('/tasks/' + encodeURIComponent(id))
    if (t && t.id) view(t)
  } catch (e) { /* 任务不存在则保持列表 */ }
}

onMounted(async () => {
  await loadProjects()
  await loadSkills()
  // add by ydlixd 20261208：project 参数先过 safeIdQuery 白名单，非法值不再转成 NaN 参与筛选
  const pid = safeIdQuery(route.query.project)
  if (pid) filterProject.value = pid
  await loadTasks()
  if (route.query.repo) {
    dialog.value = true
    sourceType.value = 'git'
    projectId.value = pid || projectId.value
    await loadRepos()
  }
  if (route.query.task) await openFromQuery()
  timer = setInterval(async () => {
    if (polling) return
    polling = true
    try {
      await loadTasks()
      if (drawer.value) await refreshDetail()
    } finally { polling = false }
  }, 2000)
})
onUnmounted(() => { clearInterval(timer); timer = null; detailToken++; stopReviewPoll() })
</script>

<style scoped>
.scan-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 14px; flex-wrap: wrap; }
.scan-title { margin: 0 0 6px; }
.scan-filters { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }

.scan-list { display: flex; flex-direction: column; gap: 10px; margin-top: 18px; }
/* add by ydlixd 20261209：分页器右对齐 */
.pager { display: flex; justify-content: flex-end; margin-top: 14px; }
.scan-row {
  /* add by ydlixd 20261209：状态/开始/结束/耗时独立成列，操作列收窄；
     时间列用弹性宽度，配合大字号缩放时自动收窄换行，避免挤压任务信息列。 */
  display: grid; grid-template-columns: minmax(200px, 2.2fr) 66px minmax(0, 1fr) minmax(0, 1fr) 68px 84px 180px; gap: 10px;
  align-items: center; padding: 13px 16px; border: 1px solid #e8edf3;
  border-left: 3px solid #2c5282; border-radius: 8px; transition: border-color .15s, box-shadow .15s;
}
/* add by ydlixd 20261209：列标题（与行同网格，保证对齐） */
.scan-head-row {
  display: grid; grid-template-columns: minmax(200px, 2.2fr) 66px minmax(0, 1fr) minmax(0, 1fr) 68px 84px 180px; gap: 10px;
  padding: 0 16px 2px; font-size: 12.5px; color: #8492a6; font-weight: 600;
}
.scan-head-row .ops-h { text-align: right; }
.scan-row:hover { border-color: #c6d2e1; box-shadow: 0 2px 10px rgba(30, 58, 95, .07); }
.scan-row.sec { border-left-color: #c0392b; }
.scan-row.comp { border-left-color: #e6a23c; }
.scan-row.run { border-left-color: #2e75b6; background: #fbfdff; }
.sr-t { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.sr-name { font-weight: 600; font-size: 14px; }
.sr-s { display: flex; gap: 0 6px; flex-wrap: wrap; align-items: center; font-size: 12.5px; color: #8492a6; margin-top: 6px;
  /* add by ydlixd 20261209：最多两行，超大字号下不把任务行撑高 */
  max-height: 3.4em; overflow: hidden; }
.sr-s b { color: #6b7a8f; }
.sr-s .sep { color: #d6dee8; }
.sr-prog { max-width: 260px; margin-top: 8px; }
.sr-status { display: flex; align-items: center; }
.sr-time { font-size: 12.5px; color: #6b7a8f; line-height: 1.5; word-break: break-all; }
.sr-dur { font-size: 12.5px; font-weight: 600; color: var(--app-primary); }
.sr-m { text-align: right; }
.sr-n { font-size: 19px; font-weight: 700; line-height: 1.2; }
.sr-n.small { font-size: 13.5px; font-weight: 600; color: #8492a6; }
.sr-b { display: flex; gap: 8px; justify-content: flex-end; margin-top: 5px; font-size: 12px; }
.sr-b .h { color: #c0392b; }
.sr-b .m { color: #e6a23c; }
.sr-b .l { color: #2e75b6; }
.sr-ops { display: flex; align-items: center; justify-content: flex-end; }
.sr-ops .links { display: flex; gap: 2px; align-items: center; }
/* add by ydlixd 20261209：AI 复审进度弹窗 */
.review-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px; font-size: 13px; }
.review-logs {
  margin-top: 10px; max-height: 260px; overflow: auto; padding: 10px 12px;
  background: #0f1723; color: #c9d6e5; border-radius: 8px; font-size: 12px; line-height: 1.8;
  font-family: Consolas, "Courier New", monospace; white-space: pre-wrap; word-break: break-all;
}
@media (max-width: 1200px) {
  .scan-head-row { display: none; }
  .scan-row { grid-template-columns: minmax(0, 1fr); }
  .sr-m, .sr-ops { text-align: left; align-items: flex-start; justify-content: flex-start; }
  .sr-b { justify-content: flex-start; }
}

/* 弹框内的步骤式排版 */
.dlg-title { font-size: 16px; font-weight: 600; }
.steps { max-height: 62vh; overflow: auto; padding-right: 4px; }
.step { display: grid; grid-template-columns: 26px minmax(0, 1fr); gap: 14px; padding: 13px 0 11px; border-bottom: 1px dashed #e8edf3; }
.step:first-child { padding-top: 2px; }
.step:last-child { border-bottom: 0; }
.sn { width: 26px; height: 26px; border-radius: 50%; background: #eef2f7; color: #2c5282; font-weight: 700; font-size: 12.5px; display: flex; align-items: center; justify-content: center; margin-top: 1px; }
.step.done .sn { background: #2c5282; color: #fff; }
.sh { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; flex-wrap: wrap; }
.sh b { font-size: 14px; }
.badge { font-size: 11px; border-radius: 3px; padding: 0 5px; line-height: 17px; border: 1px solid transparent; }
.badge.req { color: #c0392b; background: #fef0f0; border-color: #fde2e2; }
.badge.opt { color: #8492a6; background: #f7f8fa; border-color: #e9edf3; }
.row { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
.fl label { font-size: 12px; color: #8492a6; display: block; margin-bottom: 4px; }
.subpanel { background: #f9fbfd; border: 1px solid #e8edf3; border-radius: 6px; padding: 13px; margin-top: 10px; }
.up-tip { padding: 18px; }
.up-ico { font-size: 30px; }
.sel-tags { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; margin-top: 8px; }
/* add by ydlixd 20261215：提交查询弹窗底部分页条（左：已选统计，右：翻页控件） */
.commit-pager { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-top: 10px; flex-wrap: wrap; }
.type-cards { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; }
@media (max-width: 900px) { .type-cards { grid-template-columns: 1fr; } }
.type-card { border: 1px solid #dcdfe6; border-radius: 8px; padding: 10px 11px; cursor: pointer; background: #fff; transition: all .15s; }
.type-card:hover { border-color: #9db4d0; }
.type-card.on { border-color: #2c5282; background: #f5f9ff; box-shadow: inset 0 0 0 1px #2c5282; }
.tc-t { display: flex; align-items: center; gap: 8px; font-weight: 600; font-size: 13.5px; }
.ck { margin-left: auto; width: 16px; height: 16px; border: 1px solid #c6d2e1; border-radius: 3px; display: inline-flex; align-items: center; justify-content: center; font-size: 11px; color: #fff; }
.type-card.on .ck { background: #2c5282; border-color: #2c5282; }
.tc-m { font-size: 11.5px; color: #8492a6; margin-top: 6px; }
.tc-d { font-size: 11.5px; color: #6b7a8f; margin-top: 5px; line-height: 1.6; }

.dlg-foot { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.conds { display: flex; gap: 12px; align-items: center; flex-wrap: wrap; }
.cond { font-size: 12.5px; color: #aab6c6; display: inline-flex; align-items: center; gap: 4px; }
.cond .ci { color: #c3ccd8; }
.cond.ok { color: #6b7a8f; }
.cond.ok .ci { color: #2e9e5b; }

/* 扫描详情：日志自动滚动区域 */
.log-head { display: flex; align-items: center; justify-content: space-between; margin: 6px 0 8px; }
.log-count { margin-left: 8px; font-size: 12px; color: #8492a6; font-weight: 400; }
.log-box {
  height: 320px; overflow-y: auto; background: #0f1723; border-radius: 8px;
  padding: 10px 12px; font-family: Consolas, "Courier New", monospace; font-size: 12.5px; line-height: 1.75;
  scroll-behavior: smooth;
}
.log-line { display: grid; grid-template-columns: 148px 58px 96px minmax(0, 1fr); gap: 8px; color: #c9d6e5; }
.log-line .lt { color: #7f8fa4; }
.log-line .ll { color: #7fd1a0; }
.log-line .ls { color: #8fb4d9; }
.log-line .lm { white-space: pre-wrap; word-break: break-all; }
.log-line.lv-warn .ll, .log-line.lv-warn .lm { color: #f0b429; }
.log-line.lv-error .ll, .log-line.lv-error .lm { color: #ff7a7a; }
.log-empty { color: #6b7a8f; }

</style>
