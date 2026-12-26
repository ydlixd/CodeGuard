import { ref } from 'vue'

/** 主题色（与 style.css 中 [data-theme="..."] 一一对应） */
export const THEMES = [
  { key: 'blue', name: '经典蓝', color: '#2c5282' },
  { key: 'azure', name: '科技蓝', color: '#2e75b6' },
  { key: 'teal', name: '青碧绿', color: '#0e8a7d' },
  { key: 'green', name: '松柏绿', color: '#2f8f4e' },
  { key: 'violet', name: '雅致紫', color: '#7356c8' },
  { key: 'crimson', name: '中国红', color: '#c0392b' },
  { key: 'graphite', name: '石墨灰', color: '#4b5563' }
]

const COLOR_KEY = 'cpcm-theme'
const MODE_KEY = 'cpcm-color-mode'

const readColor = () => localStorage.getItem(COLOR_KEY) || 'blue'
const readMode = () => (localStorage.getItem(MODE_KEY) === 'dark' ? 'dark' : 'light')

/** 当前主题色（响应式） */
export const colorTheme = ref(readColor())
/** 当前外观模式：light / dark（响应式） */
export const colorMode = ref(readMode())

/** 是否深色模式 */
export const isDark = () => colorMode.value === 'dark'

/** 应用主题色：写入 html[data-theme] 并持久化 */
export function applyColor(key) {
  const k = THEMES.some(t => t.key === key) ? key : 'blue'
  document.documentElement.dataset.theme = k
  localStorage.setItem(COLOR_KEY, k)
  colorTheme.value = k
  return k
}

/**
 * 应用外观模式：给 html 加/去 dark 类（Element Plus 深浅色变量随之类切换），并持久化。
 * 深色模式下同时保留 data-mode 便于样式细分。
 */
export function applyMode(mode) {
  const m = mode === 'dark' ? 'dark' : 'light'
  document.documentElement.classList.toggle('dark', m === 'dark')
  document.documentElement.dataset.mode = m
  localStorage.setItem(MODE_KEY, m)
  colorMode.value = m
  return m
}

/** 切换深浅色，返回切换后的模式 */
export function toggleMode() {
  return applyMode(colorMode.value === 'dark' ? 'light' : 'dark')
}

/** 应用启动时恢复上次的主题色与外观模式（避免闪一下默认样式） */
export function initTheme() {
  applyColor(readColor())
  applyMode(readMode())
}

/** 供需要跟随全局外观的页面使用（如工作台大屏） */
export function onModeChange(fn) {
  const handler = () => fn(colorMode.value)
  window.addEventListener('cpcm-mode-change', handler)
  return () => window.removeEventListener('cpcm-mode-change', handler)
}
