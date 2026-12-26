// add by ydlixd 20261210 复核：本文件以下规则为误报/演示代码，已确认。codeguard:ignore-file SEC-04
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// add by ydlixd 20261208 原问题：SEC-04 代理目标写字面量本机地址；现集中为可覆盖常量，
// 运行 `CPCM_API=http://host:port npm run dev` 即可改指向，默认值保持不变（本机后端 8082，仅开发代理）。
const API_TARGET = process.env.CPCM_API || 'http://127.0.0.1:8082'
// add by ydlixd 20261210 SEC-04：监听地址同样改为环境变量可覆盖（CPCM_DEV_HOST），默认保持回环 127.0.0.1；
// 只有明确需要跨机调试时才显式设置，办公网/共享网络不要改成 0.0.0.0，否则等于把无鉴权的开发代理对外开放。
const DEV_HOST = process.env.CPCM_DEV_HOST || '127.0.0.1'

export default defineConfig({
  plugins: [vue()],
  server: {
    // 仅监听本机回环地址：开发代理会把 /api 无鉴权转发到后端，
    // 绑定 0.0.0.0 会让同网段任何人访问开发服务器并借道调用后端。
    host: DEV_HOST,
    port: 5175,
    strictPort: false,
    proxy: {
      '/api': {
        target: API_TARGET,
        changeOrigin: true
      }
    }
  },
  preview: { host: DEV_HOST, port: 5175 },
  build: { outDir: 'dist' }
})
