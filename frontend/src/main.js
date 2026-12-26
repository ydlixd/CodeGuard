import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
// 深色主题变量：工作台「大屏模式」切换时给 <html> 加 dark 类，Element Plus 组件一起变深色
import 'element-plus/theme-chalk/dark/css-vars.css'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import App from './App.vue'
import router from './router'
import './style.css'
import './assets/proto.css'
import { initTheme } from './utils/theme'

// 主题色与深浅色模式在挂载前恢复，避免登录页/激活页闪一下默认样式
initTheme()

createApp(App).use(createPinia()).use(router).use(ElementPlus, { locale: zhCn }).mount('#app')
