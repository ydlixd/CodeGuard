import { defineStore } from 'pinia'

export const useUserStore = defineStore('user', {
  state: () => ({
    username: '', realName: '', role: '', permissions: [], activated: false, loaded: false,
    // add by ydlixd 20261209：登录时后端自动检测的联网状态（online/offline），用于右上角标识与扫描默认模式
    netMode: 'offline', netModeReason: '', modelName: ''
  }),
  getters: {
    isAdmin: (s) => s.role === 'ADMIN',
    has: (s) => (perm) => s.role === 'ADMIN' || (s.permissions || []).includes(perm),
    roleName: (s) => ({ ADMIN: '管理员', OPERATOR: '扫描操作员', VIEWER: '只读查看员' }[s.role] || s.role),
    isOnline: (s) => s.netMode === 'online'
  },
  actions: {
    set(info) {
      if (!info) return
      this.username = info.username || ''
      this.realName = info.realName || ''
      this.role = info.role || ''
      this.permissions = Array.isArray(info.permissions) ? info.permissions : []
      this.activated = !!info.activated
      if (info.netMode) this.netMode = info.netMode
      if (info.netModeReason !== undefined) this.netModeReason = info.netModeReason || ''
      if (info.modelName !== undefined) this.modelName = info.modelName || ''
      this.loaded = true
    },
    setNetMode(mode, reason, modelName) {
      if (mode) this.netMode = mode
      if (reason !== undefined) this.netModeReason = reason || ''
      if (modelName !== undefined) this.modelName = modelName || ''
    },
    clear() {
      this.username = ''; this.realName = ''; this.role = ''
      this.permissions = []; this.activated = false; this.loaded = false
      this.netMode = 'offline'; this.netModeReason = ''; this.modelName = ''
    }
  }
})
